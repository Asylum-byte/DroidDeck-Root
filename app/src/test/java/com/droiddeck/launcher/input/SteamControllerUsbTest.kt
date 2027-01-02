package com.droiddeck.launcher.input

import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.input.InputManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Handler
import android.view.InputDevice
import com.droiddeck.launcher.session.SessionState
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.InputDeviceBuilder
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, shadows = [SteamControllerUsbTest.Writer::class])
class SteamControllerUsbTest {
    private val keys = ArrayList<Pair<Int, Boolean>>()
    private val router = InputRouter(object : InputOutput {
        override fun key(code: Int, down: Boolean) { keys += code to down }
        override fun button(code: Int, down: Boolean) {}
        override fun pointer(dx: Float, dy: Float) {}
        override fun scroll(steps: Int) {}
        override fun command(command: InputCommand) {}
        override fun requestMotion() {}
    })
    private var usb: SteamControllerUsb? = null
    private var handler: Handler? = null

    @Before fun setUp() {
        Writer.reset()
        keys.clear()
        ReflectionHelpers.getStaticField<MutableMap<String, Any>>(SteamControllerUsb::class.java, "heldDevices").clear()
        SessionState.suspendedListener = null
        SessionState.suspended = false
        router.setProfile(InputProfile.defaults(InputProfile.GAME)
            .withBinding(InputRole.PHYSICAL, InputControl.A, InputAction.Keys(listOf(57))))
    }

    @After fun tearDown() {
        usb?.stop()
        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
        handler?.looper?.let { looper ->
            runCatching { shadowOf(looper).idle() }
            looper.quit()
        }
        SessionState.suspendedListener = null
        SessionState.suspended = false
        SteamControllerUsb.listener = null
    }

    @Test fun recognizesSupportedValveUsbIds() {
        assertTrue(SteamControllerUsb.isSupportedUsbIds(0x28DE, 0x1302))
        assertTrue(SteamControllerUsb.isSupportedUsbIds(0x28DE, 0x1304))
        assertTrue(SteamControllerUsb.isSupportedUsbIds(0x28DE, 0x1305))
        assertFalse(SteamControllerUsb.isSupportedUsbIds(0x28DE, 0x1303))
        assertFalse(SteamControllerUsb.isSupportedUsbIds(0x28DE, 0x1142))
        assertFalse(SteamControllerUsb.isSupportedUsbIds(0x045E, 0x1304))
    }

    @Test fun filtersProteusDongleAndWiredInterfaces() {
        assertFalse(SteamControllerUsb.isControllerInterface(0x1304, 0, UsbConstants.USB_CLASS_HID))
        assertFalse(SteamControllerUsb.isControllerInterface(0x1304, 1, UsbConstants.USB_CLASS_HID))
        for (iface in 2..5) {
            assertTrue(SteamControllerUsb.isControllerInterface(0x1304, iface, UsbConstants.USB_CLASS_HID))
            assertTrue(SteamControllerUsb.isControllerInterface(0x1305, iface, UsbConstants.USB_CLASS_HID))
            assertFalse(SteamControllerUsb.isControllerInterface(0x1304, iface, UsbConstants.USB_CLASS_VENDOR_SPEC))
        }
        assertFalse(SteamControllerUsb.isControllerInterface(0x1304, 6, UsbConstants.USB_CLASS_HID))
        assertTrue(SteamControllerUsb.isControllerInterface(0x1302, 0, UsbConstants.USB_CLASS_HID))
        assertFalse(SteamControllerUsb.isControllerInterface(0x1302, 0, UsbConstants.USB_CLASS_CDC_DATA))
    }

    @Test fun parsesFullBleTimestampBatteryWirelessAndIgnoresLizardPackets() {
        val full = ByteArray(54).apply {
            this[0] = 0x42
            this[1] = 0x07
            this[2] = 0x01
            this[45] = 0x5A
            this[53] = 0x7F
        }
        val parsedFull = SteamControllerUsb.parseInputPacket(full, full.size) as SteamControllerUsb.ParsedPacket.State
        assertEquals(0x45, parsedFull.reportId)
        assertEquals(45, parsedFull.payload.size)
        assertEquals(0x07.toByte(), parsedFull.payload[0])
        assertEquals(0x01.toByte(), parsedFull.payload[1])
        assertEquals(0x5A.toByte(), parsedFull.payload[44])

        val ble = ByteArray(46).apply { this[0] = 0x45; this[1] = 0x09 }
        val parsedBle = SteamControllerUsb.parseInputPacket(ble, ble.size) as SteamControllerUsb.ParsedPacket.State
        assertEquals(0x45, parsedBle.reportId)
        assertEquals(0x09.toByte(), parsedBle.payload[0])

        val ts = ByteArray(46).apply { this[0] = 0x47; this[1] = 0x11 }
        val parsedTs = SteamControllerUsb.parseInputPacket(ts, ts.size) as SteamControllerUsb.ParsedPacket.State
        assertEquals(0x47, parsedTs.reportId)
        assertEquals(0x11.toByte(), parsedTs.payload[0])

        val battery = ByteArray(15).apply {
            this[0] = 0x43
            this[1] = 1
            this[2] = 84
            this[3] = 0x88.toByte()
            this[4] = 0x0F // 3976 mV
        }
        val parsedBattery = SteamControllerUsb.parseInputPacket(battery, battery.size) as SteamControllerUsb.ParsedPacket.Battery
        assertEquals(84, parsedBattery.percent)
        assertEquals(3976, parsedBattery.voltageMv)

        val connect = SteamControllerUsb.parseInputPacket(byteArrayOf(0x79, 2), 2) as SteamControllerUsb.ParsedPacket.Wireless
        assertTrue(connect.connected)
        val disconnect = SteamControllerUsb.parseInputPacket(byteArrayOf(0x46, 1), 2) as SteamControllerUsb.ParsedPacket.Wireless
        assertFalse(disconnect.connected)

        assertNull(SteamControllerUsb.parseInputPacket(byteArrayOf(0x40, 1, 2, 3), 4))
        assertNull(SteamControllerUsb.parseInputPacket(ByteArray(40).apply { this[0] = 0x42 }, 40))
    }

    @Test fun buildsLizardOffAndNormalizesFeatureReports() {
        val lizardOff = SteamControllerUsb.buildLizardOffPacket()
        assertEquals(64, lizardOff.size)
        assertEquals(0x01.toByte(), lizardOff[0])
        assertEquals(0x87.toByte(), lizardOff[1])
        assertEquals(0x03.toByte(), lizardOff[2])
        assertEquals(0x09.toByte(), lizardOff[3])
        assertEquals(0x00.toByte(), lizardOff[4])
        assertEquals(0x00.toByte(), lizardOff[5])

        val fromZero = SteamControllerUsb.buildFeaturePacket(byteArrayOf(0x00, 0x83.toByte(), 0x00))!!
        assertEquals(64, fromZero.size)
        assertEquals(0x01.toByte(), fromZero[0])
        assertEquals(0x83.toByte(), fromZero[1])

        assertNull(SteamControllerUsb.buildFeaturePacket(byteArrayOf(0x02, 0xB4.toByte())))
    }

    @Test fun retriesFeatureReadAcrossEpipeAndStaleCommand() {
        val transport = FakeTransport(productId = 0x1304, slots = listOf(2))
        var attempts = 0
        var now = 1_000L
        transport.featureReplyProvider = { _, reportId ->
            assertEquals(0x01, reportId)
            when (attempts++) {
                0, 1 -> null
                2 -> ByteArray(64).apply { this[0] = 0x01; this[1] = 0x87.toByte(); this[2] = 0x03 }
                else -> ByteArray(64).apply { this[0] = 0x01; this[1] = 0x83.toByte(); this[2] = 0x05; this[3] = 0x01 }
            }
        }
        val reply = SteamControllerUsb.readFeatureWithRetries(
            transport,
            2,
            0x83,
            nowMs = { now },
            sleep = { now += it },
        )
        assertNotNull(reply)
        assertEquals(0x83, reply!![1].toInt() and 0xFF)
        assertEquals(4, attempts)
    }

    @Test fun featureReadRejectsMismatchedCommandAndRespectsGuestBudget() {
        val transport = FakeTransport(productId = 0x1304, slots = listOf(2))
        var now = 5_000L
        val timeouts = mutableListOf<Int>()
        transport.featureReplyProvider = { _, _ ->
            ByteArray(64).apply { this[0] = 0x01; this[1] = 0x87.toByte(); this[2] = 0x03 }
        }
        transport.onGetFeatureTimeout = { timeoutMs ->
            timeouts += timeoutMs
            now += 200L
        }
        val reply = SteamControllerUsb.readFeatureWithRetries(
            transport,
            2,
            0x83,
            budgetMs = 500L,
            nowMs = { now },
            sleep = { now += it },
        )
        assertNull(reply)
        assertEquals(listOf(250, 250, 70), timeouts)

        // An instance that has been replaced starts no read.
        timeouts.clear()
        assertNull(SteamControllerUsb.readFeatureWithRetries(
            transport, 2, 0x83, nowMs = { now }, sleep = { now += it }, stillWanted = { false }))
        assertTrue(timeouts.isEmpty())
    }

    @Test fun featureWriteIsNotRetriedPastTheGuestsWaitOrOnceItIsNoLongerWanted() {
        val transport = FakeTransport(productId = 0x1304, slots = listOf(2))
        val packet = SteamControllerUsb.buildLizardOffPacket()
        var now = 1_000L
        val timeouts = mutableListOf<Int>()
        // A transfer that fails at once is tried five times.
        transport.onSendFeature = { timeouts += it; -1 }
        assertFalse(SteamControllerUsb.sendFeatureWithRetries(transport, 2, packet, nowMs = { now }, sleep = { now += it }))
        assertEquals(listOf(250, 250, 250, 250, 250), timeouts)

        // One that runs into its timeout has used up the guest's 500 ms after two.
        timeouts.clear()
        transport.onSendFeature = { timeouts += it; now += it; -1 }
        assertFalse(SteamControllerUsb.sendFeatureWithRetries(transport, 2, packet, nowMs = { now }, sleep = { now += it }))
        assertEquals(listOf(250, 235), timeouts)

        // An instance that is replaced during an attempt stops after it, and one that has been replaced starts none.
        timeouts.clear()
        var wanted = true
        transport.onSendFeature = { timeouts += it; wanted = false; -1 }
        assertFalse(SteamControllerUsb.sendFeatureWithRetries(
            transport, 2, packet, nowMs = { now }, sleep = { now += it }, stillWanted = { wanted }))
        assertEquals(1, timeouts.size)
        assertFalse(SteamControllerUsb.sendFeatureWithRetries(
            transport, 2, packet, nowMs = { now }, sleep = { now += it }, stillWanted = { wanted }))
        assertEquals(1, timeouts.size)
    }

    @Test fun startCreatesNoWorkerThreadWhenNoUsbDeviceAttached() {
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        controller.start()
        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
        assertNull(ReflectionHelpers.getField<Any?>(controller, "thread"))
        assertNull(ReflectionHelpers.getField<Any?>(controller, "handler"))
    }

    @Test fun puckSessionConnectsActiveSlotBridgesInputFeaturesHapticsAndSwitchesOnReconnect() {
        val transport = FakeTransport(productId = 0x1304, slots = listOf(2, 3, 4, 5))
        transport.dongleConnectedSlots.add(3)
        transport.featureReplyProvider = { slotId, reportId ->
            if (reportId == 0x02) {
                ByteArray(64).apply {
                    this[0] = 0x02
                    this[1] = 0xB4.toByte()
                    this[2] = 0x01
                    this[3] = if (slotId in transport.dongleConnectedSlots) 2 else 1
                }
            } else {
                ByteArray(64).apply {
                    this[0] = 0x01
                    this[1] = 0x83.toByte()
                    this[2] = 0x05
                    this[3] = 0x01
                }
            }
        }

        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        open(controller, transport)

        assertTrue(SteamControllerUsb.connected)
        assertTrue(Writer.connections.last())
        assertTrue(transport.sentFeatures.any { (slot, pkt) ->
            slot == 3 && pkt[0] == 0x01.toByte() && pkt[1] == 0x87.toByte() && pkt[3] == 0x09.toByte()
        })

        // Deliver a 54-byte 0x42 input packet on slot 3 with A pressed, and one on inactive slot 2.
        val inactive = ByteArray(54).apply { this[0] = 0x42; this[2] = 0x02 }
        val active = ByteArray(54).apply { this[0] = 0x42; this[1] = 0x12; this[2] = 0x01 }
        packet(controller, 2, inactive)
        assertTrue(keys.isEmpty())
        packet(controller, 3, active)
        assertEquals(listOf(57 to true), keys)
        assertEquals(0x45, Writer.reportIds.last())
        assertEquals(45, Writer.reports.last().size)
        assertEquals(0x12.toByte(), Writer.reports.last()[0])

        // Bridge SET_FEATURE + GET_FEATURE and haptic output report from Steam to slot 3.
        val outputs = ArrayDeque<ByteArray>().apply {
            add(outputEnvelope(seq = 2L, feature = true, payload = byteArrayOf(0x01, 0x83.toByte(), 0x00)))
            add(outputEnvelope(seq = 4L, feature = false, payload = byteArrayOf(0x80.toByte(), 0, 0, 0, 1, 2, 0, 3, 4, 0)))
        }
        Writer.tritonOutputProvider = { lastSeq ->
            val next = outputs.firstOrNull()
            if (next != null && ByteBuffer.wrap(next, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long > lastSeq) outputs.removeFirst() else null
        }
        Writer.featureRequest = 7L
        shadowOf(handler!!.looper).idleFor(Duration.ofMillis(10))

        assertTrue(transport.sentFeatures.any { (slot, pkt) -> slot == 3 && pkt[1] == 0x83.toByte() })
        assertEquals(1, transport.sentOutputs.size)
        assertEquals(3, transport.sentOutputs[0].first)
        assertEquals(0x80.toByte(), transport.sentOutputs[0].second[0])
        assertEquals(10, transport.sentOutputs[0].second.size)
        assertEquals(1, Writer.featureReplies.size)
        assertEquals(7L, Writer.featureReplies[0].first)
        assertEquals(0x83.toByte(), Writer.featureReplies[0].second!![1])

        // Wireless disconnect on slot 3 releases keys and drops connection; slot 4 connect brings it back.
        packet(controller, 3, byteArrayOf(0x79, 1))
        shadowOf(handler!!.looper).idle()
        assertFalse(SteamControllerUsb.connected)
        assertFalse(Writer.connections.last())
        assertEquals(listOf(57 to true, 57 to false), keys)

        packet(controller, 4, byteArrayOf(0x79, 2))
        shadowOf(handler!!.looper).idle()
        assertTrue(SteamControllerUsb.connected)
        assertTrue(Writer.connections.last())
        assertTrue(transport.sentFeatures.any { (slot, pkt) ->
            slot == 4 && pkt[0] == 0x01.toByte() && pkt[1] == 0x87.toByte() && pkt[3] == 0x09.toByte()
        })
    }

    @Test fun outputIsPolledOnlyWhileAControllerIsConnected() {
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        open(controller, FakeTransport(productId = 0x1304, slots = listOf(2, 3, 4, 5)))
        shadowOf(handler!!.looper).idleFor(Duration.ofSeconds(10))
        assertFalse(SteamControllerUsb.connected)
        assertEquals(0, Writer.outputPolls.get())

        packet(controller, 3, byteArrayOf(0x79, 2))
        shadowOf(handler!!.looper).idleFor(Duration.ofMillis(40))
        assertTrue(SteamControllerUsb.connected)
        assertTrue(Writer.outputPolls.get() >= 10)

        packet(controller, 3, byteArrayOf(0x79, 1))
        shadowOf(handler!!.looper).idle()
        val polls = Writer.outputPolls.get()
        shadowOf(handler!!.looper).idleFor(Duration.ofSeconds(10))
        assertEquals(polls, Writer.outputPolls.get())
    }

    @Test fun guestCannotReachTheDongleFeatureReport() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        open(controller, transport)
        val outputs = ArrayDeque<ByteArray>()
        outputs.add(outputEnvelope(seq = 2L, feature = true, payload = byteArrayOf(0x02, 0xB4.toByte(), 0x00)))
        outputs.add(outputEnvelope(seq = 4L, feature = true, payload = byteArrayOf(0x01, 0x83.toByte(), 0x00)))
        Writer.tritonOutputProvider = { outputs.removeFirstOrNull() }
        shadowOf(handler!!.looper).idleFor(Duration.ofMillis(10))
        assertFalse(transport.sentFeatures.any { (_, pkt) -> pkt[0] == 0x02.toByte() })
        assertTrue(transport.sentFeatures.any { (_, pkt) -> pkt[1] == 0x83.toByte() })
    }

    @Test fun onlyHapticOutputReportsReachTheController() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        open(controller, transport)
        val outputs = ArrayDeque<ByteArray>()
        outputs.add(outputEnvelope(seq = 2L, feature = false, payload = byteArrayOf(0x7f, 1, 2)))
        outputs.add(outputEnvelope(seq = 4L, feature = false, payload = byteArrayOf(0x86.toByte(), 1, 2)))
        outputs.add(outputEnvelope(seq = 6L, feature = false, payload = byteArrayOf(0x01, 0x87.toByte(), 3)))
        outputs.add(outputEnvelope(seq = 8L, feature = false, payload = byteArrayOf(0x80.toByte(), 0, 0, 0, 1, 2, 0, 3, 4, 0)))
        outputs.add(outputEnvelope(seq = 10L, feature = false, payload = byteArrayOf(0x85.toByte(), 1, 2, 3)))
        Writer.tritonOutputProvider = { outputs.removeFirstOrNull() }
        shadowOf(handler!!.looper).idleFor(Duration.ofMillis(10))
        assertTrue(outputs.isEmpty())
        assertEquals(listOf(0x80.toByte(), 0x85.toByte()), transport.sentOutputs.map { it.second[0] })
    }

    @Test fun takingOverFromBluetoothClearsItsLastStateBeforeTheSlotShowsConnected() {
        val bluetooth = Any()
        assertTrue(TritonSlot.acquire(bluetooth, TritonSlot.Transport.BLE))
        try {
            FakeInputWriter.writeTritonState(0, 0x45, ByteArray(45).apply { this[1] = 1 })
            val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
            usb = controller
            open(controller, FakeTransport(productId = 0x1302, slots = listOf(0)))
            assertTrue(TritonSlot.isOwnedBy(controller))
            assertTrue(Writer.connections.last())
            assertTrue(Writer.stateWhenConnected!!.all { it == 0.toByte() })
        } finally {
            TritonSlot.release(bluetooth)
        }
    }

    @Test fun usbMouseIsKeptOffTheDeviceOnlyWhileThisDriverMayStillTakeIt() {
        var route = true
        val device = attach(SteamControllerUsb.PID_PROTEUS_DONGLE)
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { route }) { _, _ ->
            FakeTransport(productId = 0x1304, slots = listOf(2, 3, 4, 5)).apply { busy = { true } }
        }
        usb = controller
        assertFalse(SteamControllerUsb.reserves(device))
        controller.start()
        handler = ReflectionHelpers.callInstanceMethod(controller, "ensureWorker")
        shadowOf(handler!!.looper).pause()
        assertTrue(SteamControllerUsb.reserves(device))
        route = false
        assertFalse(SteamControllerUsb.reserves(device))
        route = true

        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
        shadowOf(handler!!.looper).idle()
        assertFalse(SteamControllerUsb.connected)
        assertFalse(SteamControllerUsb.reserves(device))
    }

    @Test fun wiredControllerFollowsTheInterfaceThatReportsItsState() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0, 1))
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        open(controller, transport)
        val pressed = ByteArray(54).apply { this[0] = 0x42; this[2] = 0x01 }
        packet(controller, 1, pressed)
        shadowOf(handler!!.looper).idle()
        packet(controller, 1, pressed)
        assertEquals(listOf(57 to true), keys)
        assertTrue(transport.sentFeatures.any { (slot, pkt) -> slot == 1 && pkt[1] == 0x87.toByte() })
    }

    @Test fun routeThatReturnsBeforeTheQueuedCloseReopensTheController() {
        var route = true
        val opened = ArrayList<FakeTransport>()
        attach(SteamControllerUsb.PID_TRITON_WIRED)
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { route }) { _, _ ->
            FakeTransport(productId = 0x1302, slots = listOf(0)).also { opened += it }
        }
        usb = controller
        val main = shadowOf(RuntimeEnvironment.getApplication().mainLooper)
        controller.start()
        handler = ReflectionHelpers.callInstanceMethod(controller, "ensureWorker")
        shadowOf(handler!!.looper).pause()
        main.idle()
        shadowOf(handler!!.looper).idle()
        assertTrue(SteamControllerUsb.connected)

        route = false
        controller.onRouteChanged()
        main.idle()
        route = true
        controller.onRouteChanged()
        main.idle()
        shadowOf(handler!!.looper).idle()
        assertEquals(2, opened.size)
        assertTrue(opened[0].closed)
        assertTrue(SteamControllerUsb.connected)
    }

    @Test fun controllerThatConnectsAfterTheRouteEndedIsLeftAlone() {
        var route = true
        val transport = FakeTransport(productId = 0x1304, slots = listOf(2, 3, 4, 5))
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { route })
        usb = controller
        open(controller, transport)
        transport.sentFeatures.clear()
        packet(controller, 3, byteArrayOf(0x79, 2))
        route = false
        shadowOf(handler!!.looper).idle()
        assertFalse(SteamControllerUsb.connected)
        assertTrue(transport.sentFeatures.isEmpty())
    }

    @Test fun relaunchedControllerTakesTheSlotFromThePreviousOne() {
        val previous = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        open(previous, FakeTransport(productId = 0x1302, slots = listOf(0)))
        val previousHandler = handler!!
        assertTrue(TritonSlot.isOwnedBy(previous))

        val next = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = next
        next.start()
        previous.stop()
        shadowOf(previousHandler.looper).idle()
        previousHandler.looper.quit()
        open(next, FakeTransport(productId = 0x1302, slots = listOf(0)))
        assertTrue(TritonSlot.isOwnedBy(next))
        assertTrue(SteamControllerUsb.connected)
        packet(next, 0, ByteArray(54).apply { this[0] = 0x42; this[2] = 0x01 })
        assertEquals(listOf(57 to true), keys)
    }

    @Test fun relaunchedControllerWaitsUntilThePreviousOneHasLetGoOfTheDevice() {
        attach(SteamControllerUsb.PID_TRITON_WIRED)
        val opened = ArrayList<FakeTransport>()
        val factory = { _: UsbManager, _: UsbDevice ->
            FakeTransport(productId = 0x1302, slots = listOf(0)).also { transport ->
                val earlier = opened.toList()
                transport.busy = { earlier.any { it.claimed && !it.closed } }
                opened += transport
            }
        }
        val main = shadowOf(RuntimeEnvironment.getApplication().mainLooper)
        val previous = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true }, transportFactory = factory)
        previous.start()
        val previousHandler = ReflectionHelpers.callInstanceMethod<Handler>(previous, "ensureWorker")
        shadowOf(previousHandler.looper).pause()
        main.idle()
        shadowOf(previousHandler.looper).idle()
        assertTrue(TritonSlot.isOwnedBy(previous))

        val next = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true }, transportFactory = factory)
        usb = next
        try {
            next.start()
            handler = ReflectionHelpers.callInstanceMethod(next, "ensureWorker")
            shadowOf(handler!!.looper).pause()
            main.idle()
            shadowOf(handler!!.looper).idle()
            assertFalse(SteamControllerUsb.connected)
            assertFalse(opened[0].closed)

            shadowOf(previousHandler.looper).idle()
            assertTrue(opened[0].closed)
            main.idle()
            shadowOf(handler!!.looper).idle()
            assertTrue(TritonSlot.isOwnedBy(next))
            assertTrue(SteamControllerUsb.connected)
            assertTrue(opened.last().claimed)
            assertTrue(opened.none { it.claimRefused })
        } finally {
            previous.stop()
            quit(previousHandler)
        }
    }

    @Test fun replacedControllerReleasesItsKeysBeforeItFreesTheDevice() {
        val held = ReflectionHelpers.getStaticField<Map<String, Any>>(SteamControllerUsb::class.java, "heldDevices")
        val heldAtRelease = ArrayList<Boolean>()
        val previousRouter = InputRouter(object : InputOutput {
            override fun key(code: Int, down: Boolean) { if (!down) heldAtRelease += held.isNotEmpty() }
            override fun button(code: Int, down: Boolean) {}
            override fun pointer(dx: Float, dy: Float) {}
            override fun scroll(steps: Int) {}
            override fun command(command: InputCommand) {}
            override fun requestMotion() {}
        })
        previousRouter.setProfile(InputProfile.defaults(InputProfile.GAME)
            .withBinding(InputRole.PHYSICAL, InputControl.A, InputAction.Keys(listOf(57))))
        val previous = SteamControllerUsb(RuntimeEnvironment.getApplication(), previousRouter, routeActive = { true })
        open(previous, FakeTransport(productId = 0x1302, slots = listOf(0)))
        val previousHandler = handler!!
        packet(previous, 0, ByteArray(54).apply { this[0] = 0x42; this[2] = 0x01 })
        val next = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = next
        try {
            next.start()
            shadowOf(previousHandler.looper).idle()
            assertEquals(listOf(true), heldAtRelease)
            assertTrue(held.isEmpty())
        } finally {
            previous.stop()
            quit(previousHandler)
        }
    }

    @Test fun replacedControllerTakesNoMoreGuestOutput() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        val previous = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        open(previous, transport)
        val previousHandler = handler!!
        val next = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = next
        var taken = 0
        Writer.tritonOutputProvider = {
            taken++
            // The session is replaced while the old instance is in the middle of a burst.
            if (taken == 1) next.start()
            outputEnvelope(seq = 2L * taken, feature = false, payload = byteArrayOf(0x80.toByte(), 0, 0, 0, 1, 2, 0, 3, 4, 0))
        }
        try {
            shadowOf(previousHandler.looper).idleFor(Duration.ofMillis(20))
            assertEquals(1, taken)
            assertEquals(1, transport.sentOutputs.size)
        } finally {
            previous.stop()
            quit(previousHandler)
        }
    }

    @Test fun replacedControllerStopsRetryingAFeatureWrite() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        val previous = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        open(previous, transport)
        val previousHandler = handler!!
        val next = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = next
        var attempts = 0
        // The session is replaced while the old instance's first attempt fails.
        transport.onSendFeature = { if (attempts++ == 0) next.start(); -1 }
        var taken = false
        Writer.tritonOutputProvider = {
            if (taken) null else {
                taken = true
                outputEnvelope(seq = 2L, feature = true, payload = byteArrayOf(0x01, 0x83.toByte(), 0x00))
            }
        }
        try {
            shadowOf(previousHandler.looper).idleFor(Duration.ofMillis(20))
            assertEquals(1, attempts)
        } finally {
            previous.stop()
            quit(previousHandler)
        }
    }

    @Test fun relaunchedControllerLooksAgainWhenAReadErrorHasFreedThePreviousOnesDevice() {
        attach(SteamControllerUsb.PID_PROTEUS_DONGLE)
        val opened = ArrayList<FakeTransport>()
        val factory = { _: UsbManager, device: UsbDevice -> transportFor(device).also { opened += it } }
        val previous = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true }, transportFactory = factory)
        val next = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true }, transportFactory = factory)
        startAndScan(previous)
        val previousHandler = handler!!
        usb = next
        try {
            // The dongle has no controller yet, and its read fails: the cleanup is queued on the old worker.
            assertFalse(SteamControllerUsb.connected)
            val reader = ReflectionHelpers.getField<Thread>(session(previous), "reader")
            opened.single().cancelInput()
            reader.join(5_000)
            assertFalse(reader.isAlive)

            // The session is relaunched before that cleanup runs, and finds the dongle still held.
            startAndScan(next)
            assertEquals(1, opened.size)

            // The cleanup frees the dongle, so the close that the relaunch asked for finds nothing left to close.
            shadowOf(previousHandler.looper).idle()
            shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
            shadowOf(handler!!.looper).idle()
            assertEquals(2, opened.size)
            assertTrue(opened[0].closed)
            assertTrue(opened[1].claimed)
        } finally {
            previous.stop()
            quit(previousHandler)
        }
    }

    @Test fun replacedControllerStartsNoFeatureRead() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        val previous = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        open(previous, transport)
        val previousHandler = handler!!
        val next = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = next
        var writes = 0
        var reads = 0
        // The session is replaced during the write that comes before the read the guest waits for.
        transport.onSendFeature = { if (writes++ == 0) next.start(); 64 }
        transport.onGetFeatureTimeout = { reads++ }
        transport.featureReplyProvider = { _, _ -> ByteArray(64).apply { this[0] = 0x01; this[1] = 0x83.toByte() } }
        var taken = false
        Writer.tritonOutputProvider = {
            if (taken) null else {
                taken = true
                outputEnvelope(seq = 2L, feature = true, payload = byteArrayOf(0x01, 0x83.toByte(), 0x00))
            }
        }
        Writer.featureRequest = 7L
        try {
            shadowOf(previousHandler.looper).idleFor(Duration.ofMillis(20))
            assertEquals(1, writes)
            assertEquals(0, reads)
            assertTrue(Writer.featureReplies.isEmpty())
        } finally {
            previous.stop()
            quit(previousHandler)
        }
    }

    @Test fun relaunchedControllerClaimsNothingUntilThePreviousOneHasReleasedItsKeys() {
        attach(SteamControllerUsb.PID_TRITON_WIRED)
        val opened = ArrayList<FakeTransport>()
        val factory = { _: UsbManager, device: UsbDevice -> transportFor(device).also { opened += it } }
        val previous = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true }, transportFactory = factory)
        val next = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true }, transportFactory = factory)
        startAndScan(previous)
        val previousHandler = handler!!
        usb = next
        try {
            assertTrue(TritonSlot.isOwnedBy(previous))
            packet(previous, 0, ByteArray(54).apply { this[0] = 0x42; this[2] = 0x01 })
            assertEquals(listOf(57 to true), keys)

            // A second controller is attached by the time the session is relaunched.
            attach(SteamControllerUsb.PID_PROTEUS_DONGLE, name = "/dev/bus/usb/001/003")
            startAndScan(next)
            assertEquals(1, opened.size)

            shadowOf(previousHandler.looper).idle()
            assertEquals(listOf(57 to true, 57 to false), keys)
            shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
            shadowOf(handler!!.looper).idle()
            assertEquals(listOf(0x1302, 0x1302), opened.map { it.productId })
            assertTrue(TritonSlot.isOwnedBy(next))
        } finally {
            previous.stop()
            quit(previousHandler)
        }
    }

    @Test fun aSlowFeatureWriteLeavesTheReadOnlyTheRestOfTheGuestsWait() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        open(controller, transport)
        val readTimeouts = mutableListOf<Int>()
        transport.onSendFeature = { ShadowSystemClock.advanceBy(Duration.ofMillis(300)); 64 }
        transport.onGetFeatureTimeout = { readTimeouts += it }
        transport.featureReplyProvider = { _, _ -> ByteArray(64).apply { this[0] = 0x01; this[1] = 0x83.toByte() } }
        var taken = false
        Writer.tritonOutputProvider = {
            if (taken) null else {
                taken = true
                outputEnvelope(seq = 2L, feature = true, payload = byteArrayOf(0x01, 0x83.toByte(), 0x00))
            }
        }
        Writer.featureRequest = 7L
        shadowOf(handler!!.looper).idleFor(Duration.ofMillis(10))
        assertEquals(listOf(200), readTimeouts)
        assertEquals(0x83.toByte(), Writer.featureReplies.single().second!![1])
    }

    @Test fun featureWritesAndTheReadOfOnePassShareTheGuestsWait() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        open(controller, transport)
        val writeTimeouts = mutableListOf<Int>()
        var reads = 0
        // Every write runs into its timeout.
        transport.onSendFeature = { writeTimeouts += it; ShadowSystemClock.advanceBy(Duration.ofMillis(it.toLong())); -1 }
        transport.onGetFeatureTimeout = { reads++ }
        var taken = 0
        Writer.tritonOutputProvider = {
            if (taken == 2) null else outputEnvelope(seq = 2L * ++taken, feature = true, payload = byteArrayOf(0x01, 0x83.toByte(), 0x00))
        }
        Writer.featureRequest = 7L
        val worker = shadowOf(handler!!.looper)
        worker.idle()
        // The first write has used up the 500 ms. The second one stays in the ring, and the read is not started.
        assertEquals(listOf(250, 250), writeTimeouts)
        assertEquals(1, taken)
        assertEquals(0, reads)
        assertEquals(7L, Writer.featureReplies.single().first)
        assertNull(Writer.featureReplies.single().second)

        // The next pass, with nothing waited for, sends the second write.
        worker.idleFor(Duration.ofMillis(4))
        assertEquals(2, taken)
        assertEquals(listOf(250, 250, 250, 250), writeTimeouts)
        assertEquals(0, reads)
    }

    @Test fun aRequestThatWaitedForTheWorkerStillGetsItsRead() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        open(controller, transport)
        val readTimeouts = mutableListOf<Int>()
        transport.onGetFeatureTimeout = { readTimeouts += it }
        transport.featureReplyProvider = { _, _ -> ByteArray(64).apply { this[0] = 0x01; this[1] = 0x83.toByte() } }
        val worker = shadowOf(handler!!.looper)
        worker.idle()
        assertTrue(readTimeouts.isEmpty())

        // The worker gets to its next pass 600 ms later. When the guest asked in that time is not known, so the
        // request is not taken for one that has run out.
        var taken = false
        Writer.tritonOutputProvider = {
            if (taken) null else {
                taken = true
                outputEnvelope(seq = 2L, feature = true, payload = byteArrayOf(0x01, 0x83.toByte(), 0x00))
            }
        }
        Writer.featureRequest = 7L
        ShadowSystemClock.advanceBy(Duration.ofMillis(600))
        worker.idle()
        assertEquals(listOf(250), readTimeouts)
        assertEquals(7L, Writer.featureReplies.single().first)
        assertEquals(0x83.toByte(), Writer.featureReplies.single().second!![1])
    }

    @Test fun aRequestMadeLateInASlowFeatureWriteStillGetsItsRead() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        open(controller, transport)
        val readTimeouts = mutableListOf<Int>()
        transport.onGetFeatureTimeout = { readTimeouts += it }
        transport.featureReplyProvider = { _, _ -> ByteArray(64).apply { this[0] = 0x01; this[1] = 0x83.toByte() } }
        val worker = shadowOf(handler!!.looper)
        worker.idle()
        assertTrue(readTimeouts.isEmpty())

        // No request when the pass starts. The guest asks 490 ms into a write that takes 500 ms.
        var taken = false
        Writer.tritonOutputProvider = {
            if (taken) null else {
                taken = true
                outputEnvelope(seq = 2L, feature = true, payload = byteArrayOf(0x01, 0x83.toByte(), 0x00))
            }
        }
        transport.onSendFeature = {
            ShadowSystemClock.advanceBy(Duration.ofMillis(490))
            Writer.featureRequest = 7L
            ShadowSystemClock.advanceBy(Duration.ofMillis(10))
            64
        }
        worker.idleFor(Duration.ofMillis(4))
        assertTrue(taken)
        assertEquals(listOf(250), readTimeouts)
        assertEquals(7L, Writer.featureReplies.single().first)
        assertEquals(0x83.toByte(), Writer.featureReplies.single().second!![1])
    }

    @Test fun aRequestThatReplacesAnotherDuringTheWritesGetsTheAnswer() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        open(controller, transport)
        val readTimeouts = mutableListOf<Int>()
        transport.onGetFeatureTimeout = { readTimeouts += it }
        transport.featureReplyProvider = { _, _ -> ByteArray(64).apply { this[0] = 0x01; this[1] = 0x87.toByte() } }
        val worker = shadowOf(handler!!.looper)
        worker.idle()

        // Request 7 is there when the pass starts. During the first write the guest gives up on it and makes
        // request 8, whose command goes out in the same drain.
        val outputs = ArrayDeque<ByteArray>()
        outputs += outputEnvelope(seq = 2L, feature = true, payload = byteArrayOf(0x01, 0x83.toByte(), 0x00))
        Writer.tritonOutputProvider = { outputs.removeFirstOrNull() }
        Writer.featureRequest = 7L
        var writes = 0
        transport.onSendFeature = {
            if (++writes == 1) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(100))
                Writer.featureRequest = 8L
                outputs += outputEnvelope(seq = 4L, feature = true, payload = byteArrayOf(0x01, 0x87.toByte(), 0x00))
            }
            64
        }
        worker.idleFor(Duration.ofMillis(4))
        assertEquals(2, writes)
        assertEquals(listOf(250), readTimeouts)
        // The answer to command 0x87 is request 8's, and request 7 gets none.
        assertEquals(8L, Writer.featureReplies.single().first)
        assertEquals(0x87.toByte(), Writer.featureReplies.single().second!![1])
    }

    @Test fun aRequestThatTurnsUpAfterTheLastDrainIsAnsweredOnceItsCommandIsOut() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        open(controller, transport)
        val readTimeouts = mutableListOf<Int>()
        transport.onGetFeatureTimeout = { readTimeouts += it }
        // The controller answers for the command it was sent last.
        transport.featureReplyProvider = { _, _ ->
            ByteArray(64).apply { this[0] = 0x01; this[1] = transport.sentFeatures.last().second[1] }
        }
        val worker = shadowOf(handler!!.looper)
        worker.idle()

        // Request 7 with command 0x83 is there when the pass starts. Right after the pass has found the ring empty
        // for the last time, the guest gives up on 7, puts command 0x87 into the ring and makes request 8.
        Writer.featureRequest = 7L
        var looks = 0
        val later = ArrayDeque<ByteArray>()
        Writer.tritonOutputProvider = {
            when (++looks) {
                1 -> outputEnvelope(seq = 2L, feature = true, payload = byteArrayOf(0x01, 0x83.toByte(), 0x00))
                2 -> null
                3 -> {
                    later += outputEnvelope(seq = 4L, feature = true, payload = byteArrayOf(0x01, 0x87.toByte(), 0x00))
                    Writer.featureRequest = 8L
                    null
                }
                else -> later.removeFirstOrNull()
            }
        }
        worker.idleFor(Duration.ofMillis(4))
        // Command 0x87 is not out yet, so nothing is read and no answer to 0x83 is written as reply 8.
        assertEquals(3, looks)
        assertTrue(readTimeouts.isEmpty())
        assertTrue(Writer.featureReplies.isEmpty())

        // The next pass sends the command first. Request 8 keeps the 500 ms from when it was first seen.
        ShadowSystemClock.advanceBy(Duration.ofMillis(300))
        worker.idle()
        assertEquals(listOf(200), readTimeouts)
        assertEquals(8L, Writer.featureReplies.single().first)
        assertEquals(0x87.toByte(), Writer.featureReplies.single().second!![1])
    }

    @Test fun aPermissionResultIsCheckedWithAndroidAndNotTakenFromTheBroadcast() {
        val app = RuntimeEnvironment.getApplication()
        val authorized = attach(SteamControllerUsb.PID_TRITON_WIRED)
        val refused = attach(SteamControllerUsb.PID_PROTEUS_DONGLE, name = "/dev/bus/usb/001/003", permission = false)
        var route = false
        val controller = SteamControllerUsb(app, router, routeActive = { route }) { _, device -> transportFor(device) }
        usb = controller
        startAndScan(controller)
        assertFalse(SteamControllerUsb.connected)

        fun result(device: UsbDevice, granted: Boolean) {
            app.sendBroadcast(Intent(app.packageName + ".STEAM_CONTROLLER_USB_PERMISSION")
                .putExtra(UsbManager.EXTRA_DEVICE, device)
                .putExtra(UsbManager.EXTRA_PERMISSION_GRANTED, granted))
            shadowOf(app.mainLooper).idle()
            shadowOf(handler!!.looper).idle()
        }
        fun givenUp() = ReflectionHelpers.getField<Set<String>>(controller, "failedDevices").toSet()
        val asked = ReflectionHelpers.getField<MutableSet<String>>(controller, "askedDevices")

        // Below API 33 any app can send a result. One for a controller that this driver did not ask about is ignored.
        result(authorized, granted = false)
        result(refused, granted = false)
        assertTrue(givenUp().isEmpty())

        // For one it asked about, what Android says counts, and here the broadcast says the opposite.
        asked += listOf(authorized.deviceName, refused.deviceName)
        result(authorized, granted = false)
        result(refused, granted = true)
        assertEquals(setOf(refused.deviceName), givenUp())
        assertEquals(setOf(refused.deviceName), asked.toSet())

        route = true
        controller.onRouteChanged()
        shadowOf(app.mainLooper).idle()
        shadowOf(handler!!.looper).idle()
        assertTrue(SteamControllerUsb.connected)
    }

    @Test fun readsThatKeepFailingAreNotRetriedForever() {
        attach(SteamControllerUsb.PID_TRITON_WIRED)
        val opened = ArrayList<FakeTransport>()
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true }) { _, device ->
            transportFor(device).also { it.failReads = true; opened += it }
        }
        usb = controller
        startAndScan(controller)
        val worker = shadowOf(handler!!.looper)
        repeat(6) {
            ReflectionHelpers.getField<Any?>(controller, "activeSession")?.let { session ->
                ReflectionHelpers.getField<Thread>(session, "reader").join(5_000)
            }
            worker.idleFor(Duration.ofSeconds(2))
        }
        assertEquals(4, opened.size)
        assertTrue(opened.all { it.closed })
        worker.idleFor(Duration.ofMinutes(1))
        assertEquals(4, opened.size)
        assertFalse(SteamControllerUsb.connected)
    }

    @Test fun controllerOnACableTakesOverFromADongleWithNoControllerOnIt() {
        attach(SteamControllerUsb.PID_PROTEUS_DONGLE)
        val opened = ArrayList<FakeTransport>()
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true }) { _, device ->
            transportFor(device).also { opened += it }
        }
        usb = controller
        startAndScan(controller)
        assertEquals(listOf(0x1304), opened.map { it.productId })
        assertTrue(opened[0].claimed)
        assertFalse(SteamControllerUsb.connected)

        attach(SteamControllerUsb.PID_TRITON_WIRED, name = "/dev/bus/usb/001/003")
        controller.onRouteChanged()
        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
        shadowOf(handler!!.looper).idle()
        assertEquals(listOf(0x1304, 0x1302), opened.map { it.productId })
        assertTrue(opened[0].closed)
        assertTrue(SteamControllerUsb.connected)
    }

    @Test fun everyDongleIsHeldUntilOneOfThemHasAController() {
        attach(SteamControllerUsb.PID_PROTEUS_DONGLE)
        attach(SteamControllerUsb.PID_PROTEUS_DONGLE, name = "/dev/bus/usb/001/003")
        val opened = ArrayList<FakeTransport>()
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true }) { _, device ->
            transportFor(device).also { opened += it }
        }
        usb = controller
        startAndScan(controller)
        val worker = shadowOf(handler!!.looper)
        assertEquals(2, opened.size)
        assertTrue(opened.all { it.claimed && !it.closed })
        assertFalse(SteamControllerUsb.connected)

        // The controller connects to the dongle that was found second. Android gets the other one back.
        opened[1].deliver(3, byteArrayOf(0x79, 2))
        assertTrue(waitUntil { worker.idle(); SteamControllerUsb.connected })
        assertTrue(opened[0].closed)
        assertFalse(opened[1].closed)

        // It goes away again, and the dongle that was given back is held once more.
        opened[1].deliver(3, byteArrayOf(0x79, 1))
        assertTrue(waitUntil { worker.idle(); opened.size == 3 })
        assertFalse(SteamControllerUsb.connected)
        assertEquals(opened[0].deviceName, opened[2].deviceName)
        assertTrue(opened[2].claimed)
        assertFalse(opened[1].closed)
    }

    @Test fun usbMouseIsKeptOffOnlyWhatThisDriverHoldsOrIsAboutToClaim() {
        val cable = attach(SteamControllerUsb.PID_TRITON_WIRED)
        val notPermitted = attach(SteamControllerUsb.PID_PROTEUS_DONGLE, name = "/dev/bus/usb/001/003", permission = false)
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true }) { _, device ->
            transportFor(device)
        }
        usb = controller
        controller.start()
        handler = ReflectionHelpers.callInstanceMethod(controller, "ensureWorker")
        shadowOf(handler!!.looper).pause()
        assertTrue(SteamControllerUsb.reserves(cable))
        assertFalse(SteamControllerUsb.reserves(notPermitted))

        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
        shadowOf(handler!!.looper).idle()
        assertTrue(SteamControllerUsb.connected)
        assertTrue(SteamControllerUsb.reserves(cable))

        // A dongle that turns up while the controller on the cable is served stays with Android.
        val later = attach(SteamControllerUsb.PID_PROTEUS_DONGLE, name = "/dev/bus/usb/001/004")
        assertFalse(SteamControllerUsb.reserves(later))
    }

    @Test fun usbMouseMayTakeAnInterfaceThatTheClaimDidNotGet() {
        val app = RuntimeEnvironment.getApplication()
        androidMouse(SteamControllerUsb.PID_PROTEUS_DONGLE)
        val device = attach(SteamControllerUsb.PID_PROTEUS_DONGLE)
        ReflectionHelpers.setField(device, "mInterfaces", arrayOf(bootMouse(id = 3)))
        val mouse = usbMouse()
        fun found(): Any? = ReflectionHelpers.callInstanceMethod(mouse, "findMouse")
        val heard = ArrayList<Boolean>()
        SteamControllerUsb.listener = { heard += found() != null }
        var route = false
        val controller = SteamControllerUsb(app, router, routeActive = { route }) { _, usbDevice ->
            transportFor(usbDevice).also { it.claimable = listOf(2) }
        }
        usb = controller
        controller.start()
        handler = ReflectionHelpers.callInstanceMethod(controller, "ensureWorker")
        shadowOf(handler!!.looper).pause()

        // Before the claim, every controller interface of the dongle is left to the driver.
        route = true
        assertNull(found())
        controller.onRouteChanged()
        shadowOf(app.mainLooper).idle()
        shadowOf(handler!!.looper).idle()

        // The claim got interface 2 only. Android still has interface 3, and the session is told that it is free.
        assertTrue(SteamControllerUsb.reserves(device))
        assertNotNull(found())
        assertEquals(true, heard.lastOrNull())
    }

    @Test fun theSessionHearsOfADeviceThatCouldNotBeClaimedOnceTheUsbMouseMayTakeIt() {
        val app = RuntimeEnvironment.getApplication()
        androidMouse(SteamControllerUsb.PID_TRITON_WIRED)
        val device = attach(SteamControllerUsb.PID_TRITON_WIRED)
        ReflectionHelpers.setField(device, "mInterfaces", arrayOf(bootMouse(id = 0)))
        val mouse = usbMouse()
        fun found(): Any? = ReflectionHelpers.callInstanceMethod(mouse, "findMouse")
        val heard = ArrayList<Boolean>()
        SteamControllerUsb.listener = { heard += found() != null }
        val controller = SteamControllerUsb(app, router, routeActive = { true }) { _, usbDevice ->
            transportFor(usbDevice).also { it.busy = { true } }
        }
        usb = controller
        startAndScan(controller)
        assertFalse(SteamControllerUsb.reserves(device))
        assertNotNull(found())
        assertEquals(true, heard.lastOrNull())
    }

    @Test fun usbMouseFindsTheControllersMouseOnlyWhileThisDriverLeavesTheDeviceAlone() {
        val app = RuntimeEnvironment.getApplication()
        // In lizard mode the controller is a mouse to Android, on a boot mouse interface that UsbMouse would read.
        shadowOf(app.getSystemService(InputManager::class.java)).addInputDevice(
            InputDeviceBuilder.newBuilder().setId(31).setName("Steam Controller").setDescriptor("steam-controller-mouse")
                .setExternal(true).setSources(InputDevice.SOURCE_MOUSE).setVendorId(SteamControllerUsb.VALVE_VENDOR_ID)
                .setProductId(SteamControllerUsb.PID_TRITON_WIRED).build())
        val bootMouse = Shadow.newInstanceOf(UsbInterface::class.java).also {
            ReflectionHelpers.setField(it, "mClass", UsbConstants.USB_CLASS_HID)
            ReflectionHelpers.setField(it, "mSubclass", 1)
            ReflectionHelpers.setField(it, "mProtocol", 2)
        }
        val device = attach(SteamControllerUsb.PID_TRITON_WIRED)
        ReflectionHelpers.setField(device, "mInterfaces", arrayOf(bootMouse))
        val mouse = UsbMouse(app, object : UsbMouse.Listener {
            override fun onMove(dx: Int, dy: Int) {}
            override fun onButton(index: Int, down: Boolean) {}
            override fun onWheel(steps: Int) {}
            override fun onChanged() {}
            override fun onLost() {}
        })
        fun found(): Any? = ReflectionHelpers.callInstanceMethod(mouse, "findMouse")
        var route = false
        val controller = SteamControllerUsb(app, router, routeActive = { route }) { _, usbDevice -> transportFor(usbDevice) }
        usb = controller
        assertNotNull(found())

        // A session without the native route leaves the controller to Android, and so to UsbMouse.
        controller.start()
        handler = ReflectionHelpers.callInstanceMethod(controller, "ensureWorker")
        shadowOf(handler!!.looper).pause()
        assertNotNull(found())

        // With the route, the driver is about to claim the device, and then serves its controller.
        route = true
        assertNull(found())
        controller.onRouteChanged()
        shadowOf(app.mainLooper).idle()
        shadowOf(handler!!.looper).idle()
        assertTrue(SteamControllerUsb.connected)
        assertNull(found())

        // When the route ends, the driver gives the device back.
        route = false
        controller.onRouteChanged()
        shadowOf(app.mainLooper).idle()
        shadowOf(handler!!.looper).idle()
        assertFalse(SteamControllerUsb.connected)
        assertNotNull(found())
    }

    @Test fun anAuthorizedControllerIsTriedWhenAnotherOneHasNoPermission() {
        attach(SteamControllerUsb.PID_TRITON_WIRED, permission = false)
        attach(SteamControllerUsb.PID_PROTEUS_DONGLE, name = "/dev/bus/usb/001/003")
        val opened = ArrayList<FakeTransport>()
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true }) { _, device ->
            transportFor(device).also { opened += it }
        }
        usb = controller
        startAndScan(controller)
        assertEquals(listOf(0x1304), opened.map { it.productId })
        assertTrue(opened[0].claimed)
    }

    @Test fun stopEndsAReaderThatWaitsForInput() {
        val transport = FakeTransport(productId = 0x1304, slots = listOf(2, 3, 4, 5))
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        open(controller, transport)
        val reader = ReflectionHelpers.getField<Thread>(session(controller), "reader")
        assertTrue(waitUntil { transport.waits.get() == 1 })
        controller.stop()
        shadowOf(handler!!.looper).idle()
        assertTrue(transport.closed)
        assertFalse(reader.isAlive)
        assertEquals(1, transport.waits.get())
    }

    @Test fun nothingRunsOnATimerWhileTheSessionIsSuspended() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        SessionState.suspendedListener = controller::onSuspendChanged
        open(controller, transport)
        val worker = shadowOf(handler!!.looper)
        worker.idleFor(Duration.ofMillis(20))
        assertTrue(Writer.outputPolls.get() > 0)
        val reader = ReflectionHelpers.getField<Thread>(session(controller), "reader")
        assertTrue(waitUntil { transport.waits.get() == 1 })

        SessionState.suspended = true
        transport.deliver(0, ByteArray(54).apply { this[0] = 0x42 })
        // Out of the read and not in another one: it waits for the resume, with no timeout.
        assertTrue(waitUntil { transport.pending == 0 && reader.state == Thread.State.WAITING })
        assertEquals(1, transport.waits.get())
        worker.idleFor(Duration.ofMillis(20))
        val polls = Writer.outputPolls.get()
        worker.idleFor(Duration.ofSeconds(30))
        assertEquals(polls, Writer.outputPolls.get())
        assertEquals(Thread.State.WAITING, reader.state)
        assertEquals(1, transport.waits.get())

        SessionState.suspended = false
        assertTrue(waitUntil { transport.waits.get() == 2 })
        worker.idleFor(Duration.ofMillis(20))
        assertTrue(Writer.outputPolls.get() > polls)
    }

    @Test fun suspendPausesReadsAndResumeNoticesAControllerThatWentAway() {
        val transport = FakeTransport(productId = 0x1304, slots = listOf(2, 3, 4, 5))
        transport.dongleConnectedSlots.add(3)
        transport.featureReplyProvider = { slotId, _ ->
            ByteArray(64).apply {
                this[0] = 0x02
                this[1] = 0xB4.toByte()
                this[2] = 0x01
                this[3] = if (slotId in transport.dongleConnectedSlots) 2 else 1
            }
        }
        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        SessionState.suspendedListener = controller::onSuspendChanged
        open(controller, transport)
        assertTrue(SteamControllerUsb.connected)
        assertTrue(waitUntil { transport.waits.get() == 1 })

        SessionState.suspended = true
        repeat(3) { transport.deliver(3, ByteArray(54).apply { this[0] = 0x42 }) }
        assertTrue(waitUntil { transport.pending == 2 })
        Thread.sleep(200)
        assertEquals(2, transport.pending)
        assertEquals(1, transport.waits.get())

        transport.dongleConnectedSlots.clear()
        SessionState.suspended = false
        assertTrue(waitUntil { transport.pending == 0 })
        shadowOf(handler!!.looper).idle()
        assertFalse(SteamControllerUsb.connected)
    }

    @Test fun tritonSlotPrefersUsbOverBleAndDoesNotClobberOnBleRelease() {
        val bleOwner = Any()
        val usbOwner = Any()
        assertTrue(TritonSlot.acquire(bleOwner, TritonSlot.Transport.BLE))
        assertTrue(TritonSlot.isOwnedBy(bleOwner))
        assertTrue(TritonSlot.acquire(usbOwner, TritonSlot.Transport.USB))
        assertTrue(TritonSlot.isOwnedBy(usbOwner))
        assertFalse(TritonSlot.isOwnedBy(bleOwner))
        assertFalse(TritonSlot.release(bleOwner))
        assertTrue(TritonSlot.connected)
        assertFalse(TritonSlot.acquire(bleOwner, TritonSlot.Transport.BLE))
        assertTrue(TritonSlot.release(usbOwner))
        assertFalse(TritonSlot.connected)
        assertTrue(TritonSlot.acquire(bleOwner, TritonSlot.Transport.BLE))
        assertTrue(TritonSlot.release(bleOwner))
    }

    @Test fun takingOverFromBluetoothFailsDanglingFeatureRequestInsteadOfReadingUsbReply() {
        val bleOwner = Any()
        assertTrue(TritonSlot.acquire(bleOwner, TritonSlot.Transport.BLE))
        TritonSlot.recordFeatureSet(bleOwner)
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        var reads = 0
        transport.onGetFeatureTimeout = { reads++ }
        transport.featureReplyProvider = { _, _ -> ByteArray(64).apply { this[0] = 0x01; this[1] = 0x87.toByte() } }
        Writer.featureRequest = 7L

        val controller = SteamControllerUsb(RuntimeEnvironment.getApplication(), router, routeActive = { true })
        usb = controller
        try {
            open(controller, transport)
            val worker = shadowOf(handler!!.looper)
            worker.idle()
            assertEquals(0, reads)
            assertEquals(listOf(7L to null), Writer.featureReplies.map { it.first to it.second })

            var sent = false
            Writer.tritonOutputProvider = {
                if (sent) null else {
                    sent = true
                    outputEnvelope(seq = 2L, feature = true, payload = byteArrayOf(0x01, 0x83.toByte(), 0x00))
                }
            }
            transport.featureReplyProvider = { _, _ -> ByteArray(64).apply { this[0] = 0x01; this[1] = 0x83.toByte() } }
            Writer.featureRequest = 8L
            worker.idleFor(Duration.ofMillis(10))
            assertEquals(1, reads)
            assertEquals(8L, Writer.featureReplies.last().first)
            assertEquals(0x83.toByte(), Writer.featureReplies.last().second!![1])
        } finally {
            TritonSlot.release(bleOwner)
        }
    }

    @Test fun featureReadRejectsZeroExpectedCommandWithoutTransfer() {
        val transport = FakeTransport(productId = 0x1302, slots = listOf(0))
        var reads = 0
        transport.onGetFeatureTimeout = { reads++ }
        transport.featureReplyProvider = { _, _ -> ByteArray(64).apply { this[0] = 0x01; this[1] = 0x87.toByte() } }
        assertNull(SteamControllerUsb.readFeatureWithRetries(transport, 0, expectedCmd = 0))
        assertEquals(0, reads)
    }

    @Test fun tritonSlotSerializesReleaseAndConcurrentAcquirePublication() {
        val usbOwner = Any()
        val bleOwner = Any()
        val events = CopyOnWriteArrayList<Boolean>()
        val inRelease = java.util.concurrent.CountDownLatch(1)
        val bleStarted = java.util.concurrent.CountDownLatch(1)
        assertTrue(TritonSlot.acquire(usbOwner, TritonSlot.Transport.USB))
        val bleThread = Thread {
            inRelease.await(5, TimeUnit.SECONDS)
            bleStarted.countDown()
            assertTrue(TritonSlot.acquire(bleOwner, TritonSlot.Transport.BLE) { events += true })
        }
        bleThread.start()
        try {
            assertTrue(TritonSlot.release(usbOwner) {
                inRelease.countDown()
                bleStarted.await(5, TimeUnit.SECONDS)
                Thread.sleep(30)
                events += false
            })
            bleThread.join(5_000)
            assertFalse(bleThread.isAlive)
            assertEquals(listOf(false, true), events)
            assertTrue(TritonSlot.isOwnedBy(bleOwner))
        } finally {
            TritonSlot.release(usbOwner)
            TritonSlot.release(bleOwner)
        }
    }

    @Test fun malformedDeviceExtraIsIgnoredWithoutCrashing() {
        val app = RuntimeEnvironment.getApplication()
        val intent = Intent(app.packageName + ".STEAM_CONTROLLER_USB_PERMISSION")
            .putExtra(UsbManager.EXTRA_DEVICE, android.os.Bundle())
        assertNull(SteamControllerUsb.usbDeviceExtra(intent))

        val controller = SteamControllerUsb(app, router, routeActive = { true })
        usb = controller
        startAndScan(controller)
        app.sendBroadcast(intent)
        shadowOf(app.mainLooper).idle()
        assertFalse(SteamControllerUsb.connected)
    }

    @Test @Config(sdk = [31]) fun legacyMalformedDeviceExtraIsIgnoredWithoutCrashing() {
        val intent = Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            .putExtra(UsbManager.EXTRA_DEVICE, android.os.Bundle())
        assertNull(SteamControllerUsb.usbDeviceExtra(intent))
    }

    private fun attach(productId: Int, name: String = "/dev/bus/usb/001/002", permission: Boolean = true): UsbDevice {
        val manager = RuntimeEnvironment.getApplication().getSystemService(Context.USB_SERVICE) as UsbManager
        val device = Shadow.newInstanceOf(UsbDevice::class.java).also {
            ReflectionHelpers.setField(it, "mName", name)
            ReflectionHelpers.setField(it, "mVendorId", SteamControllerUsb.VALVE_VENDOR_ID)
            ReflectionHelpers.setField(it, "mProductId", productId)
        }
        shadowOf(manager).addOrUpdateUsbDevice(device, permission)
        return device
    }

    /** In lizard mode the controller is a mouse to Android, on a boot mouse interface that UsbMouse would read. */
    private fun androidMouse(productId: Int) {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(InputManager::class.java)).addInputDevice(
            InputDeviceBuilder.newBuilder().setId(32).setName("Steam Controller").setDescriptor("steam-controller-mouse")
                .setExternal(true).setSources(InputDevice.SOURCE_MOUSE).setVendorId(SteamControllerUsb.VALVE_VENDOR_ID)
                .setProductId(productId).build())
    }

    private fun bootMouse(id: Int): UsbInterface = Shadow.newInstanceOf(UsbInterface::class.java).also {
        ReflectionHelpers.setField(it, "mId", id)
        ReflectionHelpers.setField(it, "mClass", UsbConstants.USB_CLASS_HID)
        ReflectionHelpers.setField(it, "mSubclass", 1)
        ReflectionHelpers.setField(it, "mProtocol", 2)
    }

    private fun usbMouse() = UsbMouse(RuntimeEnvironment.getApplication(), object : UsbMouse.Listener {
        override fun onMove(dx: Int, dy: Int) {}
        override fun onButton(index: Int, down: Boolean) {}
        override fun onWheel(steps: Int) {}
        override fun onChanged() {}
        override fun onLost() {}
    })

    private fun transportFor(device: UsbDevice) = FakeTransport(
        productId = device.productId,
        slots = if (SteamControllerUsb.isProteusDongle(device.productId)) listOf(2, 3, 4, 5) else listOf(0),
        deviceName = device.deviceName,
    )

    /** Starts [controller] with a worker the test steps by hand, and runs the scan its start asks for. */
    private fun startAndScan(controller: SteamControllerUsb) {
        controller.start()
        handler = ReflectionHelpers.callInstanceMethod(controller, "ensureWorker")
        shadowOf(handler!!.looper).pause()
        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
        shadowOf(handler!!.looper).idle()
    }

    private fun quit(worker: Handler) {
        runCatching { shadowOf(worker.looper).idle() }
        worker.looper.quit()
    }

    private fun open(controller: SteamControllerUsb, transport: FakeTransport) {
        controller.start()
        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
        handler = ReflectionHelpers.callInstanceMethod(controller, "ensureWorker")
        shadowOf(handler!!.looper).pause()
        controller.openTransport(transport)
    }

    /** The device that serves the controller, or else the first one that is held without one. */
    private fun session(controller: SteamControllerUsb): Any =
        ReflectionHelpers.getField<Any?>(controller, "activeSession")
            ?: ReflectionHelpers.getField<List<Any>>(controller, "waiting").first()

    private fun packet(controller: SteamControllerUsb, slotId: Int, data: ByteArray) = ReflectionHelpers.callInstanceMethod<Unit>(
        controller,
        "onPacket",
        ReflectionHelpers.ClassParameter.from(
            Class.forName("com.droiddeck.launcher.input.SteamControllerUsb\$DeviceSession"),
            session(controller),
        ),
        ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, slotId),
        ReflectionHelpers.ClassParameter.from(ByteArray::class.java, data),
        ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, data.size),
    )

    private fun waitUntil(condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            if (System.nanoTime() > deadline) return false
            Thread.sleep(5)
        }
        return true
    }

    private fun outputEnvelope(seq: Long, feature: Boolean, payload: ByteArray): ByteArray =
        ByteArray(9 + payload.size).also { out ->
            ByteBuffer.wrap(out, 0, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(seq)
            out[8] = if (feature) 1 else 0
            System.arraycopy(payload, 0, out, 9, payload.size)
        }

    private class FakeTransport(
        override val productId: Int,
        private val slots: List<Int>,
        override val deviceName: String = "/dev/bus/usb/001/002",
    ) : SteamControllerUsb.UsbTransport {
        override val vendorId: Int = SteamControllerUsb.VALVE_VENDOR_ID
        override val isDongle: Boolean = SteamControllerUsb.isProteusDongle(productId)
        override val slotIds: List<Int> = slots

        val dongleConnectedSlots = mutableSetOf<Int>()
        val sentFeatures = CopyOnWriteArrayList<Pair<Int, ByteArray>>()
        val sentOutputs = CopyOnWriteArrayList<Pair<Int, ByteArray>>()
        var featureReplyProvider: ((Int, Int) -> ByteArray?)? = null
        var onGetFeatureTimeout: ((Int) -> Unit)? = null
        /** Stands in for the transfer of a feature write: it gets the timeout and gives the result. */
        var onSendFeature: ((Int) -> Int)? = null
        private val reports = LinkedBlockingQueue<Pair<Int, ByteArray>>()
        val waits = AtomicInteger()
        val pending: Int get() = reports.size
        @Volatile private var cancelled = false
        @Volatile var closed = false
        /** Android refuses a claim while another connection has the interface. */
        var busy: () -> Boolean = { false }
        @Volatile var claimed = false
        @Volatile var claimRefused = false
        @Volatile var failReads = false

        fun deliver(slotId: Int, report: ByteArray) { reports.put(slotId to report) }

        /** The interfaces a claim gets, when it does not get them all. */
        var claimable: List<Int>? = null

        override fun claimAll(): List<Int> {
            if (busy()) {
                claimRefused = true
                return emptyList()
            }
            claimed = true
            return claimable ?: slots
        }

        override fun awaitInput(report: SteamControllerUsb.InputReport): Boolean {
            waits.incrementAndGet()
            if (failReads) return false
            val (slotId, data) = reports.take()
            if (cancelled) return false
            report.slotId = slotId
            report.length = data.size
            data.copyInto(report.data)
            return true
        }

        override fun cancelInput() {
            cancelled = true
            reports.put(-1 to ByteArray(0))
        }

        override fun writeOutput(slotId: Int, report: ByteArray, timeoutMs: Int): Int {
            sentOutputs.add(slotId to report.copyOf())
            return report.size
        }

        override fun sendFeature(slotId: Int, report: ByteArray, timeoutMs: Int): Int {
            sentFeatures.add(slotId to report.copyOf())
            return onSendFeature?.invoke(timeoutMs) ?: report.size
        }

        override fun getFeature(slotId: Int, reportId: Int, buffer: ByteArray, timeoutMs: Int): Int {
            onGetFeatureTimeout?.invoke(timeoutMs)
            val reply = featureReplyProvider?.invoke(slotId, reportId) ?: return -1
            val len = minOf(reply.size, buffer.size)
            System.arraycopy(reply, 0, buffer, 0, len)
            return len
        }

        override fun close() {
            closed = true
        }
    }

    @Implements(FakeInputWriter::class)
    class Writer {
        companion object {
            val reports = CopyOnWriteArrayList<ByteArray>()
            val reportIds = CopyOnWriteArrayList<Int>()
            val connections = CopyOnWriteArrayList<Boolean>()
            val featureReplies = CopyOnWriteArrayList<Pair<Long, ByteArray?>>()
            var featureRequest = 0L
            var tritonOutputProvider: ((Long) -> ByteArray?)? = null
            val outputPolls = AtomicInteger()
            @Volatile var stateWhenConnected: ByteArray? = null

            fun reset() {
                reports.clear()
                reportIds.clear()
                connections.clear()
                featureReplies.clear()
                featureRequest = 0L
                tritonOutputProvider = null
                outputPolls.set(0)
                stateWhenConnected = null
            }

            @JvmStatic @Implementation fun writeTritonState(slot: Int, reportId: Int, report: ByteArray) {
                reportIds += reportId
                reports += report.copyOf()
            }
            @JvmStatic @Implementation fun setTritonConnected(slot: Int, connected: Boolean) {
                connections += connected
                if (connected) stateWhenConnected = reports.lastOrNull()
            }
            @JvmStatic @Implementation fun writeTritonFeatureReply(slot: Int, request: Long, report: ByteArray?) {
                featureReplies += request to report?.copyOf()
            }
            @JvmStatic @Implementation fun readTritonFeatureRequest(slot: Int): Long = featureRequest
            @JvmStatic @Implementation fun readTritonOutput(slot: Int, lastSequence: Long): ByteArray? {
                outputPolls.incrementAndGet()
                return tritonOutputProvider?.invoke(lastSequence)
            }
        }
    }
}
