package com.droiddeck.launcher.input

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Handler
import com.droiddeck.launcher.input.steamcontroller.Sc2015ReportParser
import com.droiddeck.launcher.input.steamcontroller.Sc2015State
import com.droiddeck.launcher.input.steamcontroller.SteamControllerModel
import com.droiddeck.launcher.input.steamcontroller.SteamControllerUuids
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
import org.robolectric.util.ReflectionHelpers
import org.robolectric.shadows.ShadowBluetoothGatt
import java.io.File
import java.time.Duration
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, shadows = [SteamControllerBleTest.Writer::class])
class SteamControllerBleTest {
    private val keys = ArrayList<Pair<Int, Boolean>>()
    private val router = InputRouter(object : InputOutput {
        override fun key(code: Int, down: Boolean) { keys += code to down }
        override fun button(code: Int, down: Boolean) {}
        override fun pointer(dx: Float, dy: Float) {}
        override fun scroll(steps: Int) {}
        override fun command(command: InputCommand) {}
        override fun requestMotion() {}
    })
    private lateinit var controller: SteamControllerBle
    private lateinit var handler: Handler

    @Before fun setUp() {
        Writer.reports.clear()
        Writer.connections.clear()
        Writer.features = 0
        Writer.featureReplies.clear()
        Writer.featureRequest = 0L
        Writer.tritonOutput = null
        Writer.tritonOutputProvider = null
        Writer.featureRequestProvider = null
        router.setProfile(InputProfile.defaults(InputProfile.GAME)
            .withBinding(InputRole.PHYSICAL, InputControl.A, InputAction.Keys(listOf(57))))
        controller = SteamControllerBle(RuntimeEnvironment.getApplication(), router)
        handler = ReflectionHelpers.getField(controller, "handler")
        shadowOf(handler.looper).pause()
        controller.start()
    }

    /** Runs what stop() posted unless stop() already quit the looper, then quits it. */
    private fun drain(looper: android.os.Looper) {
        runCatching { shadowOf(looper).idle() }
        looper.quit()
    }

    @After fun close() {
        controller.stop()
        // The stop posts a disconnect; run it now, while Robolectric's environment still exists.
        drain(handler.looper)
    }

    @Test fun tritonRumbleUsesTwoLittleEndianMotorSpeeds() {
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0, 0, 0, 0x34, 0x12, 0, 0xcd.toByte(), 0xab.toByte(), 0),
            SteamControllerBle.rumblePacket(0x1234, 0xabcd))
    }

    @Test fun fallbackRespectsNativeSubmissionAndEffectExpiry() {
        assertFalse(SteamControllerBle.fallbackRumbleAllowed(168, 300, 140, 160))
        assertTrue(SteamControllerBle.fallbackRumbleAllowed(210, 300, 140, 160))
        assertFalse(SteamControllerBle.fallbackRumbleAllowed(300, 300, 140, 160))
        assertFalse(SteamControllerBle.fallbackRumbleAllowed(210, 0, 140, 160))
        assertFalse(SteamControllerBle.OutputKind.FALLBACK_RUMBLE.retry)
        assertTrue(SteamControllerBle.OutputKind.NATIVE_RUMBLE.retry)
        assertTrue(SteamControllerBle.OutputKind.OTHER.retry)
    }

    @Test fun nativeHapticFeatureCommandsHoldBackFallbackRumble() {
        for (command in listOf(0x8f, 0xea, 0xeb))
            assertEquals(SteamControllerBle.OutputKind.NATIVE_RUMBLE,
                SteamControllerBle.nativeOutputKind(true, byteArrayOf(1, command.toByte())))
        for (id in 0x80..0x85)
            assertEquals(SteamControllerBle.OutputKind.NATIVE_RUMBLE,
                SteamControllerBle.nativeOutputKind(false, byteArrayOf(id.toByte(), 0)))
        assertEquals(SteamControllerBle.OutputKind.OTHER,
            SteamControllerBle.nativeOutputKind(false, byteArrayOf(0x86.toByte(), 0)))
        assertEquals(SteamControllerBle.OutputKind.OTHER,
            SteamControllerBle.nativeOutputKind(true, byteArrayOf(1, 0x87.toByte())))
        assertEquals(SteamControllerBle.OutputKind.OTHER, SteamControllerBle.nativeOutputKind(true, byteArrayOf(1)))
    }

    @Test fun stopReleasesAndDetachesInputBeforeQueuedCallbacksCanPublish() {
        state(ByteArray(45).apply { this[1] = 1 })
        assertEquals(listOf(57 to true), keys)
        handler.post { state(ByteArray(45).apply { this[1] = 1 }) }
        controller.stop()
        assertEquals(listOf(57 to true, 57 to false), keys)
        assertNull(ReflectionHelpers.getField<Any?>(controller, "routedInput"))
        assertTrue(Writer.reports.last().all { it == 0.toByte() })
        val reports = Writer.reports.size
        val connections = Writer.connections.toList()
        shadowOf(handler.looper).idle()
        state(ByteArray(45))
        state(ByteArray(45).apply { this[1] = 1 })
        ReflectionHelpers.callInstanceMethod<Unit>(controller, "release")
        ReflectionHelpers.setField(controller, "featureRead", 7L)
        ReflectionHelpers.callInstanceMethod<Unit>(controller, "onFeatureRead", ReflectionHelpers.ClassParameter.from(ByteArray::class.java, ByteArray(2)))
        controller.stop()
        assertEquals(reports, Writer.reports.size)
        assertEquals(connections, Writer.connections)
        assertEquals(0, Writer.features)
        assertEquals(listOf(57 to true, 57 to false), keys)
    }

    @Test fun deniedBluetoothSkipsServiceLookupsAndRecoversAfterGrant() {
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            var allowed = false
            var lookups = 0
            override fun checkSelfPermission(permission: String): Int =
                if (permission != android.Manifest.permission.BLUETOOTH_CONNECT) super.checkSelfPermission(permission)
                else if (allowed) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED

            override fun getSystemService(name: String): Any? {
                if (name != Context.BLUETOOTH_SERVICE) return super.getSystemService(name)
                lookups++
                return null
            }
        }
        val retrying = SteamControllerBle(context)
        val looper = ReflectionHelpers.getField<Handler>(retrying, "handler").looper
        val clock = shadowOf(looper)
        clock.pause()
        try {
            assertFalse(SteamControllerBle.hasPairedController(context))
            retrying.start()
            clock.idle()
            clock.idleFor(Duration.ofSeconds(10))
            assertEquals(0, context.lookups)
            context.allowed = true
            clock.idleFor(Duration.ofSeconds(5))
            assertEquals(1, context.lookups)
            assertFalse(SteamControllerBle.hasPairedController(context))
            assertEquals(2, context.lookups)
        } finally {
            retrying.stop()
            drain(looper)
        }
    }

    @Test fun rejectedServiceDiscoveryClosesTheDeadLinkAndRetries() {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:66")
        val gatt = ShadowBluetoothGatt.newInstance(device)
        ReflectionHelpers.setField(controller, "gatt", gatt)
        ReflectionHelpers.setField(controller, "running", true)
        val callback = ReflectionHelpers.getField<BluetoothGattCallback>(controller, "callback")
        callback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        assertNull(ReflectionHelpers.getField<BluetoothGatt?>(controller, "gatt"))
        assertTrue(handler.hasCallbacks(ReflectionHelpers.getField<Runnable>(controller, "connectTask")))
        subscribe(controller)
        callback.onConnectionStateChange(gatt, BluetoothGatt.GATT_FAILURE, BluetoothProfile.STATE_DISCONNECTED)
        assertTrue(SteamControllerBle.connected)
    }

    @Test fun incompleteValveServiceDoesNotEndReconnectionForTheSession() {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:66")
        val gatt = ShadowBluetoothGatt.newInstance(device)
        val service = BluetoothGattService(SteamControllerUuids.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        shadowOf(gatt).addDiscoverableService(service)
        shadowOf(gatt).setGattCallback(object : BluetoothGattCallback() {})
        gatt.discoverServices()
        ReflectionHelpers.setField(controller, "gatt", gatt)
        ReflectionHelpers.setField(controller, "running", true)
        ReflectionHelpers.callInstanceMethod<Unit>(controller, "subscribe",
            ReflectionHelpers.ClassParameter.from(BluetoothGatt::class.java, gatt))
        assertNull(ReflectionHelpers.getField<BluetoothGatt?>(controller, "gatt"))
        assertTrue(handler.hasCallbacks(ReflectionHelpers.getField<Runnable>(controller, "connectTask")))
    }

    @Test fun failedSubscriptionClosesOnlyTheCurrentLinkAndRetries() {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:66")
        val gatt = ShadowBluetoothGatt.newInstance(device)
        val input = BluetoothGattCharacteristic(SteamControllerUuids.INPUT_0X45, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        val descriptor = BluetoothGattDescriptor(SteamControllerUuids.CCCD, 0)
        input.addDescriptor(descriptor)
        ReflectionHelpers.setField(controller, "gatt", gatt)
        ReflectionHelpers.setField(controller, "running", true)
        ReflectionHelpers.setField(controller, "input", input.uuid)
        val callback = ReflectionHelpers.getField<BluetoothGattCallback>(controller, "callback")
        callback.onDescriptorWrite(gatt, descriptor, BluetoothGatt.GATT_FAILURE)
        assertNull(ReflectionHelpers.getField<BluetoothGatt?>(controller, "gatt"))
        assertTrue(handler.hasCallbacks(ReflectionHelpers.getField<Runnable>(controller, "connectTask")))
        subscribe(controller)
        callback.onDescriptorWrite(gatt, descriptor, BluetoothGatt.GATT_FAILURE)
        assertTrue(SteamControllerBle.connected)
    }

    @Test fun refusedLocalNotificationsTriggerReconnection() {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:66")
        val gatt = ShadowBluetoothGatt.newInstance(device)
        val service = BluetoothGattService(SteamControllerUuids.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val input = BluetoothGattCharacteristic(SteamControllerUuids.INPUT_2015, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        input.addDescriptor(BluetoothGattDescriptor(SteamControllerUuids.CCCD, 0))
        service.addCharacteristic(input)
        shadowOf(gatt).addDiscoverableService(service)
        shadowOf(gatt).setGattCallback(object : BluetoothGattCallback() {})
        gatt.discoverServices()
        ReflectionHelpers.setField(controller, "gatt", gatt)
        ReflectionHelpers.setField(controller, "running", true)
        ReflectionHelpers.getField<BluetoothGattCallback>(controller, "callback").onMtuChanged(gatt, 517, BluetoothGatt.GATT_SUCCESS)
        assertNull(ReflectionHelpers.getField<BluetoothGatt?>(controller, "gatt"))
        assertTrue(handler.hasCallbacks(ReflectionHelpers.getField<Runnable>(controller, "connectTask")))
    }

    @Test fun repeatedSubscriptionAcknowledgementsKeepOneOutputPollLoop() {
        var polls = 0
        Writer.tritonOutputProvider = { polls++; null }
        ReflectionHelpers.setField(controller, "running", true)
        subscribe(controller)
        val gatt = ReflectionHelpers.getField<BluetoothGatt>(controller, "gatt")
        val input = ReflectionHelpers.getField<UUID>(controller, "input")
        val characteristic = BluetoothGattCharacteristic(input, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        val descriptor = BluetoothGattDescriptor(SteamControllerUuids.CCCD, 0)
        characteristic.addDescriptor(descriptor)
        val callback = ReflectionHelpers.getField<BluetoothGattCallback>(controller, "callback")
        callback.onDescriptorWrite(gatt, descriptor, BluetoothGatt.GATT_SUCCESS)
        shadowOf(handler.looper).idleFor(Duration.ofMillis(8))
        assertEquals(3, polls)
        callback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)
        shadowOf(handler.looper).idleFor(Duration.ofMillis(8))
        assertEquals(3, polls)
    }

    @Test fun refusedWriteWaitsForOneRetryWhileNewOutputArrives() {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:66")
        val gatt = ShadowBluetoothGatt.newInstance(device)
        val service = BluetoothGattService(SteamControllerUuids.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val input = BluetoothGattCharacteristic(SteamControllerUuids.INPUT_0X45, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        val cccd = BluetoothGattDescriptor(SteamControllerUuids.CCCD, 0)
        input.addDescriptor(cccd)
        val report = BluetoothGattCharacteristic(SteamControllerUuids.REPORT, BluetoothGattCharacteristic.PROPERTY_READ, 0)
        service.addCharacteristic(input)
        service.addCharacteristic(report)
        shadowOf(gatt).addDiscoverableService(service)
        shadowOf(gatt).setGattCallback(object : BluetoothGattCallback() {})
        gatt.discoverServices()
        ReflectionHelpers.setField(controller, "gatt", gatt)
        ReflectionHelpers.setField(controller, "input", SteamControllerUuids.INPUT_0X45)
        ReflectionHelpers.setField(controller, "running", true)
        val callback = ReflectionHelpers.getField<BluetoothGattCallback>(controller, "callback")
        callback.onDescriptorWrite(gatt, cccd, BluetoothGatt.GATT_SUCCESS)
        val rejected = report.value.copyOf()
        report.value = byteArrayOf(1)
        Writer.tritonOutputProvider = { last ->
            if (last == 0L) ByteArray(12).apply { this[0] = 2; this[8] = 1; this[10] = 3 } else null
        }
        shadowOf(handler.looper).idleFor(Duration.ofMillis(8))
        assertArrayEquals(byteArrayOf(1), report.value)
        shadowOf(handler.looper).idleFor(Duration.ofMillis(2))
        assertArrayEquals(rejected, report.value)
        callback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)
        report.value = byteArrayOf(2)
        shadowOf(handler.looper).idleFor(Duration.ofMillis(20))
        assertArrayEquals(byteArrayOf(2), report.value)
    }

    @Test fun stoppingBeforeQueuedStartPreservesAnotherSourcesHeldKey() {
        val other = router.channel(InputRole.PRIMARY, InputControl.B, InputAction.Keys(listOf(57)))
        other.update(1f)
        state(ByteArray(45).apply { this[1] = 1 })
        controller.start()
        controller.stop()
        shadowOf(handler.looper).idle()
        assertFalse(ReflectionHelpers.getField<Boolean>(controller, "running"))
        assertEquals(listOf(57 to true), keys)
        other.close()
        assertEquals(listOf(57 to true, 57 to false), keys)
    }

    @Test fun staleControllerCannotClearOrPublishIntoItsReplacementsSlot() {
        state(ByteArray(45).apply { this[1] = 1 })
        assertEquals(listOf(57 to true), keys)
        val replacement = SteamControllerBle(RuntimeEnvironment.getApplication())
        val replacementHandler = ReflectionHelpers.getField<Handler>(replacement, "handler")
        shadowOf(replacementHandler.looper).pause()
        try {
            replacement.start()
            subscribe(replacement)
            val report = ByteArray(45).apply { this[1] = 2 }
            state(report, replacement)
            val reports = Writer.reports.size
            val connections = Writer.connections.toList()
            controller.start()
            shadowOf(handler.looper).idle()
            subscribe(controller)
            state(ByteArray(45))
            ReflectionHelpers.setField(controller, "featureRead", 7L)
            ReflectionHelpers.callInstanceMethod<Unit>(controller, "onFeatureRead",
                ReflectionHelpers.ClassParameter.from(ByteArray::class.java, ByteArray(2)))
            ReflectionHelpers.callInstanceMethod<Unit>(controller, "disconnect",
                ReflectionHelpers.ClassParameter.from(String::class.java, "old link lost"))
            controller.stop()
            shadowOf(handler.looper).idle()
            assertTrue(SteamControllerBle.connected)
            assertEquals(connections, Writer.connections)
            assertEquals(reports, Writer.reports.size)
            assertArrayEquals(report, Writer.reports.last())
            assertEquals(0, Writer.features)
            assertEquals(listOf(57 to true, 57 to false), keys)
            assertNull(ReflectionHelpers.getField<Any?>(controller, "routedInput"))
            replacement.stop()
            assertFalse(SteamControllerBle.connected)
            assertFalse(Writer.connections.last())
            assertTrue(Writer.reports.last().all { it == 0.toByte() })
        } finally {
            replacement.stop()
            drain(replacementHandler.looper)
        }
    }

    @Test fun stoppingAnUnstartedControllerPreservesTheActiveSlot() {
        subscribe(controller)
        val unused = SteamControllerBle(RuntimeEnvironment.getApplication())
        try {
            val reports = Writer.reports.size
            val connections = Writer.connections.toList()
            unused.stop()
            assertTrue(SteamControllerBle.connected)
            assertEquals(connections, Writer.connections)
            assertEquals(reports, Writer.reports.size)
        } finally {
            unused.stop()
            drain(ReflectionHelpers.getField<Handler>(unused, "handler").looper)
        }
    }

    @Test fun recognizesAllSteamControllerBleNames() {
        assertTrue(SteamControllerUuids.isSteamControllerName("Steam Controller"))
        assertTrue(SteamControllerUuids.isSteamControllerName("SteamController"))
        assertTrue(SteamControllerUuids.isSteamControllerName("Steam Ctrl"))
        assertFalse(SteamControllerUuids.isSteamControllerName("Xbox Wireless Controller"))
        assertFalse(SteamControllerUuids.isSteamControllerName(null))
    }

    @Test fun original2015FragmentedNotificationRoutesThroughInputRouterAndTritonState() {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:66")
        val gatt = ShadowBluetoothGatt.newInstance(device)
        val input2015 = SteamControllerUuids.INPUT_2015
        val characteristic = BluetoothGattCharacteristic(input2015, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        val descriptor = BluetoothGattDescriptor(SteamControllerUuids.CCCD, 0)
        characteristic.addDescriptor(descriptor)
        ReflectionHelpers.setField(controller, "gatt", gatt)
        ReflectionHelpers.setField(controller, "input", input2015)
        ReflectionHelpers.setField(controller, "reportId", 0x45)
        ReflectionHelpers.setField(controller, "model", SteamControllerModel.ORIGINAL_2015)

        val callback = ReflectionHelpers.getField<BluetoothGattCallback>(controller, "callback")
        callback.onDescriptorWrite(gatt, descriptor, BluetoothGatt.GATT_SUCCESS)
        assertEquals(SteamControllerModel.ORIGINAL_2015, SteamControllerBle.activeModel)

        val frag0 = byteArrayOf(0x80.toByte(), 0x14, 0x00, 0x80.toByte())
        val frag1 = byteArrayOf(0xC1.toByte(), 0x00, 0x00)
        callback.onCharacteristicChanged(gatt, characteristic, frag0)
        assertTrue(keys.isEmpty())
        callback.onCharacteristicChanged(gatt, characteristic, frag1)
        assertEquals(listOf(57 to true), keys)
        assertEquals(45, Writer.reports.last().size)
    }

    @Test fun fwTimestampPrefersNewerShippedValueAndFallsBack() {
        val cfg = File(RuntimeEnvironment.getApplication().filesDir, "linuxfs/root/.local/share/Steam/bin/hardwareupdater/hardwareupdater.cfg")
        cfg.parentFile!!.mkdirs()
        cfg.writeText("TRITON_FW_TS: 0x7FFFFFFF\n")
        assertEquals(0x7FFFFFFF, ReflectionHelpers.callInstanceMethod<Int>(controller, "resolveFwTimestamp"))
        cfg.writeText("TRITON_FW_TS: 0x00000001\n")
        assertEquals(Sc2015ReportParser.TRITON_FW_TIMESTAMP, ReflectionHelpers.callInstanceMethod<Int>(controller, "resolveFwTimestamp"))
        cfg.delete()
        assertEquals(Sc2015ReportParser.TRITON_FW_TIMESTAMP, ReflectionHelpers.callInstanceMethod<Int>(controller, "resolveFwTimestamp"))
    }

    @Test fun original2015SuppressesRumbleAndCapturesImuAndFeatureCommand() {
        ReflectionHelpers.setField(controller, "model", SteamControllerModel.ORIGINAL_2015)
        ReflectionHelpers.callInstanceMethod<Unit>(controller, "sendOutputReport",
            ReflectionHelpers.ClassParameter.from(Boolean::class.java, false),
            ReflectionHelpers.ClassParameter.from(ByteArray::class.java, byteArrayOf(0x80.toByte(), 0x01, 0x02)),
            ReflectionHelpers.ClassParameter.from(SteamControllerBle.OutputKind::class.java, SteamControllerBle.OutputKind.OTHER))
        assertTrue(ReflectionHelpers.getField<ArrayDeque<*>>(controller, "queuedWrites").isEmpty())
        ReflectionHelpers.callInstanceMethod<Unit>(controller, "sendOutputReport",
            ReflectionHelpers.ClassParameter.from(Boolean::class.java, true),
            ReflectionHelpers.ClassParameter.from(ByteArray::class.java, byteArrayOf(0x00, 0x87.toByte(), 0x06, 0x08, 0x07, 0x00, 0x30, 0x18, 0x00)),
            ReflectionHelpers.ClassParameter.from(SteamControllerBle.OutputKind::class.java, SteamControllerBle.OutputKind.OTHER))
        assertEquals(0x87, ReflectionHelpers.getField<Int>(controller, "pendingFeatureCmd2015"))
        assertArrayEquals(byteArrayOf(0xC0.toByte(), 0x87.toByte(), 0x03, 0x30, 0x18, 0x00),
            ReflectionHelpers.getField<ByteArray>(controller, "lastImuModeCmd2015"))
        assertFalse(ReflectionHelpers.getField<ArrayDeque<*>>(controller, "queuedWrites").isEmpty())
    }

    @Test fun original2015AnswersFeatureRequestSynthetically() {
        ReflectionHelpers.setField(controller, "pendingFeatureCmd2015", 0x83)
        Writer.featureRequest = 42L
        connect2015()
        assertEquals(1, Writer.featureReplies.size)
        assertEquals(42L, Writer.featureReplies[0].first)
        val reply = Writer.featureReplies[0].second!!
        assertEquals(62, reply.size)
        assertEquals(0x83, reply[0].toInt() and 0xFF)
    }

    @Test fun subscribeSelects2015AndSubscribesWithNotification() {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:66")
        val gatt = ShadowBluetoothGatt.newInstance(device)
        val service = BluetoothGattService(SteamControllerUuids.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val input = BluetoothGattCharacteristic(SteamControllerUuids.INPUT_2015, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        val cccd = BluetoothGattDescriptor(SteamControllerUuids.CCCD, 0)
        input.addDescriptor(cccd)
        service.addCharacteristic(input)
        shadowOf(gatt).allowCharacteristicNotification(input)
        shadowOf(gatt).addDiscoverableService(service)
        shadowOf(gatt).setGattCallback(object : BluetoothGattCallback() {})
        gatt.discoverServices()
        ReflectionHelpers.setField(controller, "gatt", gatt)
        ReflectionHelpers.callInstanceMethod<Unit>(controller, "subscribe",
            ReflectionHelpers.ClassParameter.from(BluetoothGatt::class.java, gatt))
        assertEquals(SteamControllerModel.ORIGINAL_2015, ReflectionHelpers.getField<SteamControllerModel>(controller, "model"))
        assertEquals(0x45, ReflectionHelpers.getField<Int>(controller, "reportId"))
        assertArrayEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE, cccd.value)
    }

    @Test fun subscribePrefersTritonOver2015AndUsesIndicationWithoutNotify() {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:66")
        val gatt = ShadowBluetoothGatt.newInstance(device)
        val service = BluetoothGattService(SteamControllerUuids.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val triton = BluetoothGattCharacteristic(SteamControllerUuids.INPUT_0X45, BluetoothGattCharacteristic.PROPERTY_INDICATE, 0)
        val tritonCccd = BluetoothGattDescriptor(SteamControllerUuids.CCCD, 0)
        triton.addDescriptor(tritonCccd)
        service.addCharacteristic(triton)
        val input2015 = BluetoothGattCharacteristic(SteamControllerUuids.INPUT_2015, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        input2015.addDescriptor(BluetoothGattDescriptor(SteamControllerUuids.CCCD, 0))
        service.addCharacteristic(input2015)
        shadowOf(gatt).allowCharacteristicNotification(triton)
        shadowOf(gatt).addDiscoverableService(service)
        shadowOf(gatt).setGattCallback(object : BluetoothGattCallback() {})
        gatt.discoverServices()
        ReflectionHelpers.setField(controller, "gatt", gatt)
        ReflectionHelpers.callInstanceMethod<Unit>(controller, "subscribe",
            ReflectionHelpers.ClassParameter.from(BluetoothGatt::class.java, gatt))
        assertEquals(SteamControllerModel.TRITON_2025, ReflectionHelpers.getField<SteamControllerModel>(controller, "model"))
        assertEquals(0x45, ReflectionHelpers.getField<Int>(controller, "reportId"))
        assertArrayEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE, tritonCccd.value)
    }

    @Test fun original2015RetriesValveModeAfterWriteFailureAndStopsAfterSuccess() {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:66")
        val gatt = ShadowBluetoothGatt.newInstance(device)
        val service = BluetoothGattService(SteamControllerUuids.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val input = BluetoothGattCharacteristic(SteamControllerUuids.INPUT_2015, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        val cccd = BluetoothGattDescriptor(SteamControllerUuids.CCCD, 0)
        input.addDescriptor(cccd)
        val report = BluetoothGattCharacteristic(SteamControllerUuids.REPORT, BluetoothGattCharacteristic.PROPERTY_WRITE, 0)
        service.addCharacteristic(input)
        service.addCharacteristic(report)
        shadowOf(gatt).addDiscoverableService(service)
        shadowOf(gatt).setGattCallback(object : BluetoothGattCallback() {})
        gatt.discoverServices()

        ReflectionHelpers.setField(controller, "gatt", gatt)
        ReflectionHelpers.setField(controller, "input", SteamControllerUuids.INPUT_2015)
        ReflectionHelpers.setField(controller, "reportId", 0x45)
        ReflectionHelpers.setField(controller, "model", SteamControllerModel.ORIGINAL_2015)
        ReflectionHelpers.setField(controller, "running", true)

        val callback = ReflectionHelpers.getField<BluetoothGattCallback>(controller, "callback")
        callback.onDescriptorWrite(gatt, cccd, BluetoothGatt.GATT_SUCCESS)
        assertFalse(ReflectionHelpers.getField<Boolean>(controller, "lizardOffSent"))
        assertArrayEquals(SteamControllerUuids.VALVE_MODE_2015, report.value)

        // First ValveMode write fails: flag must remain false and retry must be scheduled.
        callback.onCharacteristicWrite(gatt, report, BluetoothGatt.GATT_FAILURE)
        assertFalse(ReflectionHelpers.getField<Boolean>(controller, "lizardOffSent"))

        // An unrelated IMU command write completing before the retry must not mark ValveMode done.
        ReflectionHelpers.callInstanceMethod<Unit>(controller, "sendOutputReport",
            ReflectionHelpers.ClassParameter.from(Boolean::class.java, true),
            ReflectionHelpers.ClassParameter.from(ByteArray::class.java, byteArrayOf(0x00, 0x87.toByte(), 0x06, 0x08, 0x07, 0x00, 0x30, 0x18, 0x00)),
            ReflectionHelpers.ClassParameter.from(SteamControllerBle.OutputKind::class.java, SteamControllerBle.OutputKind.OTHER))
        val imuWrite = byteArrayOf(0xC0.toByte(), 0x87.toByte(), 0x03, 0x30, 0x18, 0x00)
        assertArrayEquals(imuWrite, report.value)
        callback.onCharacteristicWrite(gatt, report, BluetoothGatt.GATT_SUCCESS)
        assertFalse(ReflectionHelpers.getField<Boolean>(controller, "lizardOffSent"))

        // After the retry delay, ValveMode is written again; success marks the handshake complete.
        shadowOf(handler.looper).idleFor(500, TimeUnit.MILLISECONDS)
        assertArrayEquals(SteamControllerUuids.VALVE_MODE_2015, report.value)
        callback.onCharacteristicWrite(gatt, report, BluetoothGatt.GATT_SUCCESS)
        assertTrue(ReflectionHelpers.getField<Boolean>(controller, "lizardOffSent"))

        // No further ValveMode retries once completed.
        report.value = byteArrayOf(0x01)
        shadowOf(handler.looper).idleFor(2000, TimeUnit.MILLISECONDS)
        assertArrayEquals(byteArrayOf(0x01), report.value)
    }

    @Test fun original2015ConsumesFeatureCommandArrivingBetweenOutputAndRequestPoll() {
        val setCmdPacket = ByteArray(11).apply {
            this[0] = 2 // little-endian sequence = 2
            this[8] = 1 // feature = true
            this[9] = 0x00 // report ID
            this[10] = 0x83.toByte() // GET_ATTRIBUTES_VALUES
        }
        var outputPublished = false
        Writer.tritonOutputProvider = { lastSeq ->
            if (outputPublished && lastSeq < 2L) setCmdPacket else null
        }
        Writer.featureRequestProvider = {
            // Simulate SET_FEATURE + GET_FEATURE arriving between the initial output poll and feature request read.
            outputPublished = true
            99L
        }
        connect2015()
        assertEquals(1, Writer.featureReplies.size)
        assertEquals(99L, Writer.featureReplies[0].first)
        val reply = Writer.featureReplies[0].second!!
        assertEquals(62, reply.size)
        assertEquals(0x83, reply[0].toInt() and 0xFF)
    }

    @Test fun keepAliveExpiresStationaryPadTouchAndRepublishesCentered() {
        connect2015()
        val state2015 = ReflectionHelpers.getField<Sc2015State>(controller, "state2015")
        state2015.buttons = Sc2015ReportParser.BUTTON_RPAD_TOUCH
        state2015.rightPadX = 20000
        state2015.rightPadY = -20000
        state2015.rightPadSeenMs = 0L
        val reportsBefore = Writer.reports.size
        shadowOf(handler.looper).idleFor(400, TimeUnit.MILLISECONDS)
        assertEquals(0, state2015.buttons and Sc2015ReportParser.BUTTON_RPAD_TOUCH)
        assertTrue(Writer.reports.size > reportsBefore)
        val last = Writer.reports.last()
        assertEquals(0, (last[23].toInt() and 0xFF) or ((last[24].toInt() and 0xFF) shl 8))
    }

    @Test fun bleDoesNotOverwriteActiveUsbTritonOwner() {
        val usbOwner = Any()
        assertTrue(TritonSlot.acquire(usbOwner, TritonSlot.Transport.USB))
        try {
            val reportsBefore = Writer.reports.size
            val connectionsBefore = Writer.connections.size
            subscribe(controller)
            state(ByteArray(45).apply { this[1] = 1 })
            controller.stop()
            assertEquals(reportsBefore, Writer.reports.size)
            assertEquals(connectionsBefore, Writer.connections.size)
            assertTrue(TritonSlot.isOwnedBy(usbOwner))
        } finally {
            TritonSlot.release(usbOwner)
        }
    }

    @Test fun usbTakeoverReleasesHeldBleRoutedKeys() {
        subscribe(controller)
        state(ByteArray(45).apply { this[1] = 1 })
        assertEquals(listOf(57 to true), keys)
        val usbOwner = Any()
        try {
            val reportsBefore = Writer.reports.size
            val connectionsBefore = Writer.connections.size
            assertTrue(TritonSlot.acquire(usbOwner, TritonSlot.Transport.USB))
            shadowOf(handler.looper).idle()
            assertEquals(listOf(57 to true, 57 to false), keys)
            assertEquals(reportsBefore, Writer.reports.size)
            assertEquals(connectionsBefore, Writer.connections.size)
            assertTrue(TritonSlot.isOwnedBy(usbOwner))
        } finally {
            TritonSlot.release(usbOwner)
        }
    }

    @Test fun lateTakeoverReleaseKeepsKeysHeldAfterBleRegainsTheSlot() {
        subscribe(controller)
        state(ByteArray(45).apply { this[1] = 1 })
        val usbOwner = Any()
        assertTrue(TritonSlot.acquire(usbOwner, TritonSlot.Transport.USB))
        TritonSlot.release(usbOwner)
        state(ByteArray(45).apply { this[1] = 1 })
        val reports = Writer.reports.size
        shadowOf(handler.looper).idle()
        assertTrue(TritonSlot.isOwnedBy(controller))
        assertEquals(listOf(57 to true), keys)
        assertEquals(reports, Writer.reports.size)
    }

    @Test fun outputPollStopsWhileUsbHasTheSlotAndStartsAgainWithIt() {
        var polls = 0
        Writer.tritonOutputProvider = { polls++; null }
        ReflectionHelpers.setField(controller, "running", true)
        subscribe(controller)
        val looper = shadowOf(handler.looper)
        looper.idleFor(40, TimeUnit.MILLISECONDS)
        assertTrue(polls >= 10)

        val usbOwner = Any()
        assertTrue(TritonSlot.acquire(usbOwner, TritonSlot.Transport.USB))
        looper.idleFor(40, TimeUnit.MILLISECONDS)
        val displaced = polls
        looper.idleFor(10, TimeUnit.SECONDS)
        assertEquals(displaced, polls)

        TritonSlot.release(usbOwner)
        state(ByteArray(45))
        looper.idleFor(40, TimeUnit.MILLISECONDS)
        assertTrue(polls >= displaced + 10)
    }

    @Test fun relaunchedControllerTakesTheSlotFromThePreviousOne() {
        subscribe(controller)
        assertTrue(TritonSlot.isOwnedBy(controller))
        val next = SteamControllerBle(RuntimeEnvironment.getApplication(), router)
        val looper = ReflectionHelpers.getField<Handler>(next, "handler").looper
        shadowOf(looper).pause()
        try {
            next.start()
            controller.stop()
            subscribe(next)
            assertTrue(TritonSlot.isOwnedBy(next))
            assertTrue(Writer.connections.last())
            state(ByteArray(45).apply { this[1] = 1 }, next)
            assertEquals(listOf(57 to true), keys)
        } finally {
            next.stop()
            drain(looper)
        }
    }

    @Test fun bleFailsDanglingFeatureRequestAfterUsbSentTheSetFeature() {
        val usbOwner = Any()
        assertTrue(TritonSlot.acquire(usbOwner, TritonSlot.Transport.USB))
        TritonSlot.recordFeatureSet(usbOwner)
        assertTrue(TritonSlot.release(usbOwner))

        ReflectionHelpers.setField(controller, "pendingFeatureCmd2015", 0x83)
        Writer.featureRequest = 51L
        connect2015()
        assertEquals(1, Writer.featureReplies.size)
        assertEquals(51L, Writer.featureReplies[0].first)
        assertNull(Writer.featureReplies[0].second)

        var sent = false
        Writer.tritonOutputProvider = {
            if (sent) null else {
                sent = true
                ByteArray(11).apply {
                    this[0] = 2
                    this[8] = 1
                    this[9] = 0x00
                    this[10] = 0x83.toByte()
                }
            }
        }
        Writer.featureRequest = 52L
        shadowOf(handler.looper).idleFor(10, TimeUnit.MILLISECONDS)
        assertEquals(2, Writer.featureReplies.size)
        assertEquals(52L, Writer.featureReplies[1].first)
        assertEquals(0x83, Writer.featureReplies[1].second!![0].toInt() and 0xFF)
    }

    @Test
    @Config(sdk = [34], manifest = Config.NONE, shadows = [SteamControllerBleTest.Writer::class, SteamControllerBleTest.ReadableGatt::class])
    fun staleGattFeatureReplyFromBeforeUsbTakeoverIsDroppedAfterBleReacquires() {
        val (gatt, report, callback) = subscribeWithReport()
        callback.onCharacteristicWrite(gatt, report, BluetoothGatt.GATT_SUCCESS)

        Writer.featureRequest = 61L
        shadowOf(handler.looper).idleFor(10, TimeUnit.MILLISECONDS)
        assertEquals(61L, ReflectionHelpers.getField<Long>(controller, "activeFeatureReadRequest"))

        val usbOwner = Any()
        assertTrue(TritonSlot.acquire(usbOwner, TritonSlot.Transport.USB))
        assertTrue(TritonSlot.release(usbOwner))
        Writer.featureRequest = 62L
        state(ByteArray(45))
        shadowOf(handler.looper).idleFor(10, TimeUnit.MILLISECONDS)
        assertTrue(TritonSlot.isOwnedBy(controller))

        // Request 61's late GATT completion must be dropped rather than answering request 62.
        ReflectionHelpers.callInstanceMethod<Unit>(
            controller,
            "onFeatureRead",
            ReflectionHelpers.ClassParameter.from(ByteArray::class.java, byteArrayOf(0x01, 0x83.toByte())),
        )
        assertTrue(Writer.featureReplies.isEmpty())
        assertEquals(62L, ReflectionHelpers.getField<Long>(controller, "activeFeatureReadRequest"))

        // Request 62's own GATT completion answers request 62.
        ReflectionHelpers.callInstanceMethod<Unit>(
            controller,
            "onFeatureRead",
            ReflectionHelpers.ClassParameter.from(ByteArray::class.java, byteArrayOf(0x01, 0x87.toByte())),
        )
        assertEquals(1, Writer.featureReplies.size)
        assertEquals(62L, Writer.featureReplies[0].first)
        assertEquals(0x87.toByte(), Writer.featureReplies[0].second!![1])
    }

    @Test
    @Config(sdk = [34], manifest = Config.NONE, shadows = [SteamControllerBleTest.Writer::class, SteamControllerBleTest.ReadableGatt::class])
    fun secondFeatureRequestDoesNotStealInFlightGattReadReply() {
        val (gatt, report, callback) = subscribeWithReport()
        callback.onCharacteristicWrite(gatt, report, BluetoothGatt.GATT_SUCCESS)

        Writer.featureRequest = 71L
        shadowOf(handler.looper).idleFor(10, TimeUnit.MILLISECONDS)
        assertEquals(71L, ReflectionHelpers.getField<Long>(controller, "activeFeatureReadRequest"))

        Writer.featureRequest = 72L
        shadowOf(handler.looper).idleFor(10, TimeUnit.MILLISECONDS)
        assertEquals(71L, ReflectionHelpers.getField<Long>(controller, "activeFeatureReadRequest"))

        ReflectionHelpers.callInstanceMethod<Unit>(
            controller,
            "onFeatureRead",
            ReflectionHelpers.ClassParameter.from(ByteArray::class.java, byteArrayOf(0x01, 0x83.toByte())),
        )
        assertEquals(1, Writer.featureReplies.size)
        assertEquals(71L, Writer.featureReplies[0].first)
        assertEquals(0x83.toByte(), Writer.featureReplies[0].second!![1])
        assertEquals(72L, ReflectionHelpers.getField<Long>(controller, "activeFeatureReadRequest"))

        ReflectionHelpers.callInstanceMethod<Unit>(
            controller,
            "onFeatureRead",
            ReflectionHelpers.ClassParameter.from(ByteArray::class.java, byteArrayOf(0x01, 0x87.toByte())),
        )
        assertEquals(2, Writer.featureReplies.size)
        assertEquals(72L, Writer.featureReplies[1].first)
        assertEquals(0x87.toByte(), Writer.featureReplies[1].second!![1])
    }

    private fun subscribeWithReport(): Triple<BluetoothGatt, BluetoothGattCharacteristic, BluetoothGattCallback> {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:55")
        val gatt = ShadowBluetoothGatt.newInstance(device)
        val service = BluetoothGattService(SteamControllerUuids.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val input = BluetoothGattCharacteristic(SteamControllerUuids.INPUT_0X45, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        val descriptor = BluetoothGattDescriptor(SteamControllerUuids.CCCD, 0)
        input.addDescriptor(descriptor)
        val report = BluetoothGattCharacteristic(
            SteamControllerUuids.REPORT,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE,
            0,
        )
        service.addCharacteristic(input)
        service.addCharacteristic(report)
        shadowOf(gatt).addDiscoverableService(service)
        shadowOf(gatt).setGattCallback(object : BluetoothGattCallback() {})
        gatt.discoverServices()

        ReflectionHelpers.setField(controller, "gatt", gatt)
        ReflectionHelpers.setField(controller, "input", SteamControllerUuids.INPUT_0X45)
        ReflectionHelpers.setField(controller, "reportId", 0x45)
        ReflectionHelpers.setField(controller, "running", true)
        val callback = ReflectionHelpers.getField<BluetoothGattCallback>(controller, "callback")
        callback.onDescriptorWrite(gatt, descriptor, BluetoothGatt.GATT_SUCCESS)
        return Triple(gatt, report, callback)
    }

    private fun connect2015() {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:66")
        val gatt = ShadowBluetoothGatt.newInstance(device)
        val characteristic = BluetoothGattCharacteristic(SteamControllerUuids.INPUT_2015, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        val descriptor = BluetoothGattDescriptor(SteamControllerUuids.CCCD, 0)
        characteristic.addDescriptor(descriptor)
        ReflectionHelpers.setField(controller, "gatt", gatt)
        ReflectionHelpers.setField(controller, "input", SteamControllerUuids.INPUT_2015)
        ReflectionHelpers.setField(controller, "reportId", 0x45)
        ReflectionHelpers.setField(controller, "model", SteamControllerModel.ORIGINAL_2015)
        ReflectionHelpers.setField(controller, "running", true)
        ReflectionHelpers.getField<BluetoothGattCallback>(controller, "callback")
            .onDescriptorWrite(gatt, descriptor, BluetoothGatt.GATT_SUCCESS)
    }

    private fun subscribe(target: SteamControllerBle) {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:55")
        val gatt = ShadowBluetoothGatt.newInstance(device)
        val input = UUID.fromString("100F6C7A-1735-4313-B402-38567131E5F3")
        val characteristic = BluetoothGattCharacteristic(input, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0)
        val descriptor = BluetoothGattDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"), 0)
        characteristic.addDescriptor(descriptor)
        ReflectionHelpers.setField(target, "gatt", gatt)
        ReflectionHelpers.setField(target, "input", input)
        ReflectionHelpers.setField(target, "reportId", 0x45)
        ReflectionHelpers.getField<BluetoothGattCallback>(target, "callback")
            .onDescriptorWrite(gatt, descriptor, BluetoothGatt.GATT_SUCCESS)
    }

    private fun state(bytes: ByteArray, target: SteamControllerBle = controller) = ReflectionHelpers.callInstanceMethod<Unit>(target, "onState",
        ReflectionHelpers.ClassParameter.from(ByteArray::class.java, bytes))

    @Implements(FakeInputWriter::class)
    class Writer {
        companion object {
            val reports = ArrayList<ByteArray>()
            val connections = ArrayList<Boolean>()
            val featureReplies = ArrayList<Pair<Long, ByteArray?>>()
            var features = 0
            var featureRequest = 0L
            var tritonOutput: ByteArray? = null
            var tritonOutputProvider: ((Long) -> ByteArray?)? = null
            var featureRequestProvider: (() -> Long)? = null
            @JvmStatic @Implementation fun writeTritonState(slot: Int, reportId: Int, report: ByteArray) { reports += report.copyOf() }
            @JvmStatic @Implementation fun setTritonConnected(slot: Int, connected: Boolean) { connections += connected }
            @JvmStatic @Implementation fun writeTritonFeatureReply(slot: Int, request: Long, report: ByteArray?) { features++; featureReplies += request to report?.copyOf() }
            @JvmStatic @Implementation fun readTritonFeatureRequest(slot: Int): Long = featureRequestProvider?.invoke() ?: featureRequest
            @JvmStatic @Implementation fun readTritonOutput(slot: Int, lastSequence: Long): ByteArray? = tritonOutputProvider?.invoke(lastSequence) ?: tritonOutput
        }
    }

    @Implements(BluetoothGatt::class)
    class ReadableGatt : ShadowBluetoothGatt() {
        @Implementation fun readCharacteristic(characteristic: BluetoothGattCharacteristic): Boolean = true
    }
}
