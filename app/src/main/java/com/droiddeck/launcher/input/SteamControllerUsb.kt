package com.droiddeck.launcher.input

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Parcelable
import android.os.SystemClock
import android.util.Log
import com.droiddeck.launcher.input.steamcontroller.SteamControllerModel
import com.droiddeck.launcher.session.SessionState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

class SteamControllerUsb(
    private val context: Context,
    router: InputRouter? = null,
    private val routeActive: () -> Boolean = { SessionState.tritonPad },
    private val transportFactory: (UsbManager, UsbDevice) -> UsbTransport? = ::AndroidUsbTransport,
) {
    interface UsbTransport {
        val deviceName: String
        val vendorId: Int
        val productId: Int
        val isDongle: Boolean
        val slotIds: List<Int>
        fun claimAll(): List<Int>
        /** Blocks until an interface delivers a report; false once the device is gone or [cancelInput] was called. */
        fun awaitInput(report: InputReport): Boolean
        fun cancelInput()
        fun writeOutput(slotId: Int, report: ByteArray, timeoutMs: Int): Int
        fun sendFeature(slotId: Int, report: ByteArray, timeoutMs: Int): Int
        fun getFeature(slotId: Int, reportId: Int, buffer: ByteArray, timeoutMs: Int): Int
        fun close()
    }

    class InputReport {
        val data = ByteArray(USB_PACKET_MAX)
        var slotId = -1
        var length = 0
    }

    private val inputLock = router ?: Any()
    private val workerLock = Any()
    private var routedInput = router?.let(::TritonInputRouter)
    private val usb by lazy { context.getSystemService(Context.USB_SERVICE) as? UsbManager }
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var thread: HandlerThread? = null
    @Volatile private var handler: Handler? = null
    private val permissionAction by lazy { context.packageName + ".STEAM_CONTROLLER_USB_PERMISSION" }

    @Volatile private var stopped = false
    @Volatile private var running = false
    private var started = false
    private var receiverRegistered = false
    private val askedDevices = ConcurrentHashMap.newKeySet<String>()
    private val failedDevices = ConcurrentHashMap.newKeySet<String>()
    private val readFailures = ConcurrentHashMap<String, Int>()

    /** The device that serves the controller. One controller is served at a time: the first one that shows up. */
    @Volatile private var activeSession: DeviceSession? = null
    /** Held devices with no controller yet. A dongle reports a controller that connects only while it is held. */
    private val waiting = CopyOnWriteArrayList<DeviceSession>()
    private var outputSequence = 0L
    private var featureRead = 0L
    /** The request this thread has seen and not answered, and the end of the guest's wait for it. */
    private var featureSeen = 0L
    private var featureSeenDeadlineMs = 0L
    private var lastFeatureCmd = 0
    private var lastReportId = REPORT_ID_STATE_BLE
    private var fallbackRumbleUntil = 0L
    private var fallbackRumbleReport = SteamControllerBle.rumblePacket(0, 0)
    private var nextFallbackRumble = 0L
    private var lastNativeRumble = -FALLBACK_RUMBLE_QUIET_MS

    private val pollTask = Runnable { pollAndMaintain() }
    private val scanTask = Runnable { scan() }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = usbDeviceExtra(intent)
            when (intent.action) {
                permissionAction -> {
                    // Below API 33 this receiver is exported, so the broadcast may be another app's. It counts only
                    // for a controller this driver asked about, and its answer is not taken: Android is asked about
                    // the controller that is attached under that name.
                    val attached = device?.let { sent ->
                        runCatching {
                            usb?.deviceList?.values?.firstOrNull { it.deviceName == sent.deviceName }
                        }.getOrNull()?.takeIf(::isSupportedDevice)
                    }
                    if (attached != null && attached.deviceName in askedDevices) {
                        val granted = runCatching { usb?.hasPermission(attached) == true }.getOrDefault(false)
                        Log.i(TAG, "USB Steam Controller access ${if (granted) "granted" else "denied"}")
                        if (granted) forgetFailures(attached) else failedDevices.add(attached.deviceName)
                    }
                    maybeScan()
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    if (device == null || isSupportedDevice(device)) {
                        device?.let { forgetFailures(it) }
                        maybeScan()
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (device != null && isSupportedDevice(device)) {
                        forgetFailures(device)
                        postIfWorker {
                            val gone = waiting.firstOrNull { it.transport.deviceName == device.deviceName }
                            if (gone != null) {
                                closeWaiting(gone, "USB device detached")
                            } else if (activeSession?.transport?.deviceName == device.deviceName) {
                                closeSession("USB device detached")
                                scan()
                            }
                        }
                    }
                }
            }
        }
    }

    fun start(): Unit = synchronized(inputLock) {
        if (stopped || started) return@synchronized
        started = true
        synchronized(slotLock) {
            // A relaunched session starts this before the previous activity stops its own.
            val previous = slotOwner
            slotOwner = this
            connected = false
            if (previous != null) {
                TritonSlot.releaseOrClear(previous) {
                    FakeInputWriter.writeTritonState(SLOT, REPORT_ID_STATE_BLE, ByteArray(STATE_BYTES))
                    FakeInputWriter.setTritonConnected(SLOT, false)
                }
                previous.postIfWorker { previous.closeSession("replaced by a new session") }
            } else {
                TritonSlot.resetIfUnowned {
                    FakeInputWriter.writeTritonState(SLOT, REPORT_ID_STATE_BLE, ByteArray(STATE_BYTES))
                    FakeInputWriter.setTritonConnected(SLOT, false)
                }
            }
        }
        running = true
        mainHandler.post {
            if (stopped || slotOwner !== this || !running) return@post
            registerReceiver()
            maybeScan()
        }
    }

    fun onRouteChanged() {
        if (stopped) return
        mainHandler.post {
            if (stopped || slotOwner !== this || !running) return@post
            maybeScan()
        }
    }

    /** Runs on every change of [SessionState.suspended]: nothing here wakes up on its own while that is set. */
    fun onSuspendChanged() {
        if (stopped || SessionState.suspended) return
        activeSession?.wake()
        for (session in waiting) session.wake()
        postIfWorker(::resumePolling)
        onRouteChanged()
    }

    private fun resumePolling() {
        val session = activeSession ?: return
        if (session.activeSlot < 0) return
        handler?.removeCallbacks(pollTask)
        handler?.post(pollTask)
    }

    fun stop() {
        synchronized(inputLock) {
            if (stopped) return
            stopped = true
            running = false
            routedInput?.close()
            routedInput = null
            synchronized(slotLock) {
                if (slotOwner === this) {
                    TritonSlot.release(this) {
                        FakeInputWriter.writeTritonState(SLOT, lastReportId, ByteArray(STATE_BYTES))
                        FakeInputWriter.setTritonConnected(SLOT, false)
                    }
                    connected = false
                    slotOwner = null
                }
            }
        }
        mainHandler.post { unregisterReceiver() }
        val workerHandler: Handler?
        val workerThread: HandlerThread?
        synchronized(workerLock) {
            workerHandler = handler
            workerThread = thread
            handler = null
            thread = null
        }
        workerHandler?.post {
            workerHandler.removeCallbacksAndMessages(null)
            closeSession("session ended")
            workerThread?.quitSafely()
        }
    }

    private fun ensureWorker(): Handler? = synchronized(workerLock) {
        if (stopped || slotOwner !== this) return@synchronized null
        handler?.let { return@synchronized it }
        val worker = HandlerThread("steam-controller-usb").apply { start() }
        val created = Handler(worker.looper)
        thread = worker
        handler = created
        created
    }

    private fun postIfWorker(action: () -> Unit) {
        val target = synchronized(workerLock) { if (stopped) null else handler }
        target?.post(action)
    }

    private fun hasAttachedCandidate(): Boolean {
        val manager = usb ?: return false
        return runCatching { manager.deviceList.values.any { isSupportedDevice(it) && it.deviceName !in failedDevices } }
            .getOrDefault(false)
    }

    private fun forgetFailures(device: UsbDevice) {
        askedDevices.remove(device.deviceName)
        failedDevices.remove(device.deviceName)
        readFailures.remove(device.deviceName)
    }

    /** True while this driver holds [device], or is about to: it may claim it now and serves no controller yet. */
    private fun reservesDevice(device: UsbDevice): Boolean {
        if (!running || stopped || !isSupportedDevice(device)) return false
        if (heldDevices[device.deviceName] === this) return true
        return routeActive() && activeSession == null && !SessionState.suspended && device.deviceName !in failedDevices &&
            runCatching { usb?.hasPermission(device) == true }.getOrDefault(false)
    }

    /**
     * The same for one interface: only a controller interface, and of a device that is claimed only those the claim
     * got. Android still has the others.
     */
    private fun reservesInterface(device: UsbDevice, iface: UsbInterface): Boolean {
        if (!isControllerInterface(device.productId, iface.id, iface.interfaceClass)) return false
        if (!reservesDevice(device)) return false
        val name = device.deviceName
        val session = activeSession?.takeIf { it.transport.deviceName == name }
            ?: waiting.firstOrNull { it.transport.deviceName == name }
        return session == null || iface.id in session.slots
    }

    private fun maybeScan() {
        if (stopped || slotOwner !== this || !running) return
        if (!routeActive()) {
            postIfWorker {
                closeSession("native Steam Controller route inactive")
                if (routeActive()) scan()
            }
            return
        }
        if (activeSession == null && hasAttachedCandidate()) ensureWorker()?.let { scheduleScan(it, 0L) }
    }

    private fun scheduleScan(worker: Handler, delayMs: Long) {
        worker.removeCallbacks(scanTask)
        worker.postDelayed(scanTask, delayMs)
    }

    /** False once another instance has replaced this one or the slot is no longer its own. */
    private fun holdsSlot(): Boolean = slotOwner === this && TritonSlot.isOwnedBy(this)

    private inline fun withSlot(block: () -> Unit) = synchronized(inputLock) {
        synchronized(slotLock) {
            if (!stopped && slotOwner === this) block()
        }
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter(permissionAction).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, null, mainHandler, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter, null, mainHandler)
            }
            receiverRegistered = true
        }.onFailure { Log.w(TAG, "USB receiver registration failed", it) }
    }

    private fun unregisterReceiver() {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(receiver) }
        receiverRegistered = false
    }

    private fun scan() {
        if (stopped || slotOwner !== this || !running) return
        if (!routeActive()) {
            closeSession("native Steam Controller route inactive")
            return
        }
        if (SessionState.suspended) return
        // The instance this one replaces releases its keys when it closes, and its close scans again.
        if (heldDevices.values.any { it !== this }) return
        // Until a controller is served, every device is taken: a claimed dongle is not a controller yet.
        if (activeSession != null) return
        val manager = usb ?: return
        val candidates = manager.deviceList.values
            .filter { isSupportedDevice(it) && it.deviceName !in failedDevices && heldDevices[it.deviceName] !== this }
            .sortedBy { isProteusDongle(it.productId) }
        for (device in candidates) {
            if (!manager.hasPermission(device)) {
                if (askedDevices.add(device.deviceName)) askPermission(manager, device)
                continue
            }
            val transport = transportFactory(manager, device)
            if (transport == null) {
                failedDevices.add(device.deviceName)
                Log.w(TAG, String.format(Locale.ROOT, "could not open USB Steam Controller %04x:%04x", device.vendorId, device.productId))
                listener?.invoke()
                continue
            }
            if (openTransport(transport) && activeSession != null) return
        }
    }

    internal fun openTransport(transport: UsbTransport): Boolean {
        if (stopped || slotOwner !== this || !running || ensureWorker() == null) {
            transport.close()
            return false
        }
        // Android refuses a claim while the instance this one replaces still has the interfaces. Its close scans again.
        if (heldDevices.putIfAbsent(transport.deviceName, this) != null) {
            transport.close()
            return false
        }
        // Not while returnLeftover() has an interface of this device for a moment: the claim would miss that one.
        val claimed = synchronized(claimLock) {
            runCatching { transport.claimAll() }
                .onFailure { Log.w(TAG, "claiming the USB Steam Controller failed", it) }
                .getOrDefault(emptyList())
        }
        if (claimed.isEmpty()) {
            transport.close()
            // Before the device is given back: whoever hears of that must find that this driver has given it up.
            failedDevices.add(transport.deviceName)
            unhold(transport.deviceName)
            Log.w(TAG, String.format(Locale.ROOT, "could not claim HID interfaces on USB Steam Controller %04x:%04x",
                transport.vendorId, transport.productId))
            return false
        }
        Log.i(TAG, String.format(Locale.ROOT, "opened USB Steam Controller %04x:%04x (interfaces %s)",
            transport.vendorId, transport.productId, claimed.joinToString()))
        val session = DeviceSession(transport, claimed)
        waiting.add(session)
        // Android still has the interfaces that the claim did not get, and so may the USB mouse fallback.
        if (claimed.size < transport.slotIds.size) listener?.invoke()
        if (!transport.isDongle) {
            selectSlot(session, claimed.first(), "wired")
        } else {
            val initiallyConnected = claimed.firstOrNull { queryDongleSlotConnected(transport, it) == true }
            if (initiallyConnected != null) selectSlot(session, initiallyConnected, "dongle query")
        }
        session.start()
        return true
    }

    /** Gives back every device this instance holds. */
    private fun closeSession(why: String) {
        val session = activeSession
        if (session == null && waiting.isEmpty()) return
        activeSession = null
        handler?.removeCallbacks(pollTask)
        for (other in waiting) closeWaiting(other, why)
        if (session != null) {
            try {
                session.stop()
                lastFeatureCmd = 0
                featureRead = 0L
                featureSeen = 0L
                synchronized(inputLock) {
                    if (!stopped) {
                        routedInput?.release()
                        withSlot {
                            TritonSlot.release(this) {
                                FakeInputWriter.writeTritonState(SLOT, lastReportId, ByteArray(STATE_BYTES))
                                FakeInputWriter.setTritonConnected(SLOT, false)
                            }
                            connected = false
                        }
                    }
                }
            } finally {
                // Last, so that a successor's first key press cannot come before this instance's releases.
                unhold(session.transport.deviceName)
            }
        }
        Log.i(TAG, "closed USB Steam Controller: $why")
        listener?.invoke()
    }

    /** Gives back one device that serves no controller. */
    private fun closeWaiting(session: DeviceSession, why: String) {
        if (!waiting.remove(session)) return
        try {
            session.stop()
        } finally {
            unhold(session.transport.deviceName)
        }
        Log.i(TAG, "released a USB Steam Controller device with no controller on it: $why")
    }

    /**
     * Gives a device back, by whichever path. An instance that has replaced this one claims nothing while this one
     * holds a device, so it is told of every one that is given back and looks again. The session is told as well:
     * the USB mouse fallback may have been refused this device while it was reserved.
     */
    private fun unhold(deviceName: String) {
        if (!heldDevices.remove(deviceName, this)) return
        slotOwner?.takeIf { it !== this }?.onRouteChanged()
        listener?.invoke()
    }

    private fun askPermission(manager: UsbManager, device: UsbDevice) {
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val intent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(permissionAction).setPackage(context.packageName),
            flags,
        )
        runCatching {
            Log.i(TAG, String.format(Locale.ROOT, "requesting USB permission for %04x:%04x", device.vendorId, device.productId))
            manager.requestPermission(device, intent)
        }.onFailure {
            askedDevices.remove(device.deviceName)
            Log.w(TAG, "requestPermission failed", it)
        }
    }

    private fun selectSlot(session: DeviceSession, slotId: Int, reason: String) {
        val serving = activeSession
        // While a controller is served, one that shows up on another device is not taken.
        val eligible = if (serving == null) session in waiting else serving === session
        if (!eligible || !routeActive()) return
        var acquired = false
        var tookOver = false
        withSlot {
            acquired = TritonSlot.acquire(this, TritonSlot.Transport.USB) { changedOwner ->
                tookOver = changedOwner
                // What the Bluetooth controller last reported is not this controller's state.
                if (changedOwner) FakeInputWriter.writeTritonState(SLOT, lastReportId, ByteArray(STATE_BYTES))
                FakeInputWriter.setTritonConnected(SLOT, true)
            }
            if (acquired) connected = true
        }
        if (!acquired) return
        if (serving == null) {
            waiting.remove(session)
            activeSession = session
            outputSequence = 0L
            // While this controller is served, Android has the other devices back.
            for (other in waiting) closeWaiting(other, "another controller is served")
        }
        val changed = session.activeSlot != slotId
        if (serving == null || tookOver || changed) {
            lastFeatureCmd = 0
            featureSeen = 0L
        }
        session.activeSlot = slotId
        session.lastLizardRefreshMs = 0L
        resumePolling()
        if (changed) {
            Log.i(TAG, "USB Steam Controller connected on interface $slotId ($reason)")
            sendLizardOff(session, slotId)
            listener?.invoke()
        }
    }

    private fun disconnectSlot(session: DeviceSession, slotId: Int, reason: String) {
        if (activeSession !== session || session.activeSlot != slotId) return
        session.activeSlot = -1
        activeSession = null
        waiting.add(session)
        handler?.removeCallbacks(pollTask)
        lastFeatureCmd = 0
        featureSeen = 0L
        synchronized(inputLock) {
            if (!stopped) {
                routedInput?.release()
                withSlot {
                    TritonSlot.release(this) {
                        FakeInputWriter.writeTritonState(SLOT, lastReportId, ByteArray(STATE_BYTES))
                        FakeInputWriter.setTritonConnected(SLOT, false)
                    }
                    connected = false
                }
            }
        }
        Log.i(TAG, "USB Steam Controller disconnected on interface $slotId ($reason)")
        listener?.invoke()
        if (session.transport.isDongle) handler?.let { scheduleScan(it, 0L) }
    }

    /** A controller switched off while reads were paused may have sent its disconnect report to nobody. */
    private fun recheckDongleSlot(session: DeviceSession) {
        val slotId = session.activeSlot
        if (activeSession !== session || slotId < 0 || !session.transport.isDongle) return
        if (queryDongleSlotConnected(session.transport, slotId) == false) disconnectSlot(session, slotId, "dongle query")
    }

    private fun onPacket(session: DeviceSession, slotId: Int, data: ByteArray, length: Int) {
        val parsed = parseInputPacket(data, length) ?: return
        when (parsed) {
            is ParsedPacket.Wireless -> {
                postIfWorker {
                    if (parsed.connected) {
                        if (session.activeSlot < 0 || session.activeSlot == slotId) {
                            selectSlot(session, slotId, "wireless connect")
                        }
                    } else {
                        disconnectSlot(session, slotId, "wireless disconnect")
                    }
                }
            }
            is ParsedPacket.Battery -> {
                batteryPercent = parsed.percent
                batteryVoltageMv = parsed.voltageMv
                if (session.activeSlot < 0 && session.claimConnectPost()) {
                    postIfWorker {
                        session.clearConnectPost()
                        if (session.activeSlot < 0) selectSlot(session, slotId, "battery report")
                    }
                }
            }
            is ParsedPacket.State -> {
                if (session.activeSlot != slotId) {
                    // A wired controller can have more HID interfaces than the one that reports its state.
                    if ((session.activeSlot < 0 || !session.transport.isDongle) && session.claimConnectPost()) {
                        postIfWorker {
                            session.clearConnectPost()
                            if (session.activeSlot < 0 || !session.transport.isDongle) selectSlot(session, slotId, "input report")
                        }
                    }
                    return
                }
                withSlot {
                    if (activeSession !== session || !TritonSlot.isOwnedBy(this)) return@withSlot
                    lastReportId = parsed.reportId
                    val timing = InputTiming.begin()
                    val report = routedInput?.route(parsed.payload) ?: parsed.payload
                    TritonSlot.ifOwnedBy(this) { FakeInputWriter.writeTritonState(SLOT, parsed.reportId, report) }
                    InputTiming.end(timing)
                }
            }
        }
    }

    private fun pollAndMaintain() {
        val session = activeSession ?: return
        val slotId = session.activeSlot
        if (stopped || slotOwner !== this || !running || slotId < 0) return
        if (SessionState.suspended) {
            session.lastLizardRefreshMs = 0L
            return
        }
        if (TritonSlot.isOwnedBy(this)) {
            // The ring has no time for a request, so the guest's 500 ms wait for it is counted from the look that
            // first finds it, also over more than one pass. The request was made no later than that, so one that
            // the guest may still wait for always gets a transfer, and the guest ignores an answer that comes after
            // it gave up. The writes that go out before a request is found share 500 ms from the start of the pass.
            val started = SystemClock.uptimeMillis()
            val atStart = pendingFeatureRequest()
            val wroteFeature = consumeOutputs(
                session, slotId, if (atStart != 0L) featureSeenDeadlineMs else started + GUEST_FEATURE_BUDGET_MS)
            // The guest may have made a request meanwhile, or have given up on the one above and made the next.
            val request = pendingFeatureRequest()
            if (request != 0L) {
                // The guest puts a request's command into the ring before it makes the request, so this drain,
                // which starts with the request known, sends that command. It shares the request's deadline with
                // the read.
                consumeOutputs(session, slotId, featureSeenDeadlineMs)
                // A request that has replaced this one during that drain may still have its command in the ring.
                // Nothing is read for it and it is not marked as read: the next pass drains first.
                if (pendingFeatureRequest() == request) {
                    featureRead = request
                    val reply = if (lastFeatureCmd == 0) {
                        Log.w(TAG, "USB feature read skipped on interface $slotId (no feature command sent)")
                        null
                    } else {
                        val budget = featureSeenDeadlineMs - SystemClock.uptimeMillis()
                        readFeatureWithRetries(
                            session.transport, slotId, lastFeatureCmd, budget, stillWanted = ::holdsSlot
                        ).also {
                            if (it == null) {
                                Log.w(TAG, "USB feature read failed on interface $slotId (cmd 0x%02x)".format(lastFeatureCmd))
                            }
                        }
                    }
                    withSlot {
                        if (activeSession === session) {
                            TritonSlot.ifOwnedBy(this) {
                                FakeInputWriter.writeTritonFeatureReply(SLOT, request, reply)
                            }
                        }
                    }
                }
            } else if (!wroteFeature) {
                val now = SystemClock.uptimeMillis()
                if (session.lastLizardRefreshMs == 0L || now - session.lastLizardRefreshMs >= LIZARD_REFRESH_MS) {
                    // A request that comes during this write is found by the next pass, and its 500 ms start there.
                    sendLizardOff(session, slotId)
                }
            }
            pollFallbackRumble(session, slotId)
        }
        handler?.postDelayed(pollTask, OUTPUT_POLL_MS)
    }

    /** The feature request that has no answer yet, or 0. One that is seen for the first time gets its deadline. */
    private fun pendingFeatureRequest(): Long {
        val request = FakeInputWriter.readTritonFeatureRequest(SLOT)
        if (request == 0L || request == featureRead) return 0L
        if (request != featureSeen) {
            featureSeen = request
            featureSeenDeadlineMs = SystemClock.uptimeMillis() + GUEST_FEATURE_BUDGET_MS
        }
        return request
    }

    private fun consumeOutputs(session: DeviceSession, slotId: Int, deadline: Long): Boolean {
        var count = 0
        var wroteFeature = false
        while (count++ < MAX_OUTPUT_BURST) {
            // What is left in the ring once the time is up goes out on the next pass.
            if (SystemClock.uptimeMillis() >= deadline) break
            // Reading a report acknowledges it for every transport, so only the slot's holder may.
            val output = synchronized(slotLock) {
                var read: ByteArray? = null
                if (slotOwner === this) {
                    TritonSlot.ifOwnedBy(this) {
                        read = FakeInputWriter.readTritonOutput(SLOT, outputSequence)?.also {
                            if (it[8] != 0.toByte()) TritonSlot.recordFeatureSet(this)
                        }
                    }
                }
                read
            } ?: break
            outputSequence = ByteBuffer.wrap(output, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
            val feature = output[8] != 0.toByte()
            val report = output.copyOfRange(9, output.size)
            if (report.size < 2) continue
            if (feature) {
                val packet = buildFeaturePacket(report)
                if (packet == null) {
                    lastFeatureCmd = 0
                    continue
                }
                wroteFeature = true
                val cmd = packet[1].toInt() and 0xFF
                val sent = sendFeatureWithRetries(
                    session.transport, slotId, packet, deadline - SystemClock.uptimeMillis(), stillWanted = ::holdsSlot)
                lastFeatureCmd = if (sent) cmd else 0
            } else if (isHapticReport(report)) {
                session.transport.writeOutput(slotId, report, OUTPUT_TIMEOUT_MS)
            }
            if (SteamControllerBle.nativeOutputKind(feature, report) == SteamControllerBle.OutputKind.NATIVE_RUMBLE) {
                lastNativeRumble = SystemClock.uptimeMillis()
            }
        }
        return wroteFeature
    }

    /** Rumble for a game that drives another pad, held back while Steam sends haptics of its own. */
    private fun pollFallbackRumble(session: DeviceSession, slotId: Int) {
        if (fallbackRumbleUntil == 0L) return
        val now = SystemClock.uptimeMillis()
        if (now >= fallbackRumbleUntil) fallbackRumbleUntil = 0L
        if (!SteamControllerBle.fallbackRumbleAllowed(now, fallbackRumbleUntil, nextFallbackRumble, lastNativeRumble)) return
        if (PadBridge.nativeSteamControllerPrimary() && !PadBridge.anyGuestControllerConnected()) {
            session.transport.writeOutput(slotId, fallbackRumbleReport, OUTPUT_TIMEOUT_MS)
        }
        nextFallbackRumble = now + FALLBACK_RUMBLE_RESEND_MS
    }

    private fun sendLizardOff(session: DeviceSession, slotId: Int) {
        val sent = sendFeatureWithRetries(session.transport, slotId, buildLizardOffPacket(), stillWanted = ::holdsSlot)
        session.lastLizardRefreshMs = SystemClock.uptimeMillis()
        if (!sent) Log.w(TAG, "lizard mode off write failed on USB interface $slotId")
    }

    private inner class DeviceSession(val transport: UsbTransport, val slots: List<Int>) {
        @Volatile private var active = true
        @Volatile var activeSlot = -1
        var lastLizardRefreshMs = 0L
        private var delivered = false
        private val connectPost = AtomicBoolean(false)
        private val wakeups = Semaphore(0)
        private val reader = Thread(::readLoop, "sc-usb-reader").apply { isDaemon = true }

        fun claimConnectPost(): Boolean = connectPost.compareAndSet(false, true)
        fun clearConnectPost() = connectPost.set(false)

        fun start() = reader.start()
        fun wake() = wakeups.release()

        // Closing the connection frees it under a pending request, so the reader has to be out of it first.
        fun stop() {
            active = false
            wake()
            transport.cancelInput()
            reader.join()
            transport.close()
        }

        private fun readLoop() {
            val report = InputReport()
            val failures = HashMap<Int, Int>()
            while (active && !stopped) {
                if (SessionState.suspended) {
                    wakeups.drainPermits()
                    if (active && SessionState.suspended) wakeups.acquireUninterruptibly()
                    if (active && !SessionState.suspended) postIfWorker { recheckDongleSlot(this) }
                    continue
                }
                if (!runCatching { transport.awaitInput(report) }.getOrDefault(false)) break
                if (report.length > 0) {
                    delivered = true
                    if (failures.isNotEmpty()) failures.remove(report.slotId)
                    onPacket(this, report.slotId, report.data, report.length)
                } else if (failures.merge(report.slotId, 1, Int::plus)!! >= MAX_FAST_FAILURES) {
                    break
                }
            }
            val worked = delivered
            if (active) postIfWorker {
                if (activeSession === this) closeSession("USB read error")
                else if (this in waiting) closeWaiting(this, "USB read error")
                else return@postIfWorker
                retryAfterReadError(transport.deviceName, worked)
            }
        }
    }

    // Reads that fail again without one report in between will not start working by reopening the device.
    private fun retryAfterReadError(deviceName: String, worked: Boolean) {
        val failures = if (worked) 1 else (readFailures[deviceName] ?: 0) + 1
        val worker = handler ?: return
        if (failures > MAX_READ_RETRIES) {
            readFailures.remove(deviceName)
            failedDevices.add(deviceName)
            Log.w(TAG, "USB Steam Controller $deviceName keeps failing; not reopened until it is plugged in again")
            listener?.invoke()
            scheduleScan(worker, 0L)
        } else {
            readFailures[deviceName] = failures
            scheduleScan(worker, RETRY_MS)
        }
    }

    private class AndroidUsbTransport(
        private val manager: UsbManager,
        private val device: UsbDevice,
    ) : UsbTransport {
        override val deviceName: String = device.deviceName
        override val vendorId: Int = device.vendorId
        override val productId: Int = device.productId
        override val isDongle: Boolean = isProteusDongle(productId)

        private val interfaces = findControllerInterfaces(device)
        override val slotIds: List<Int> = interfaces.map { it.usbInterface.id }
        private val bySlot = interfaces.associateBy { it.usbInterface.id }
        private var connection: UsbDeviceConnection? = null
        private val claimed = mutableListOf<UsbInterface>()
        private val requestLock = Any()
        private val inputs = mutableListOf<InputRequest>()
        private var inputCancelled = false

        override fun claimAll(): List<Int> {
            val conn = manager.openDevice(device) ?: return emptyList()
            connection = conn
            val ok = mutableListOf<Int>()
            for (entry in interfaces) {
                if (!conn.claimInterface(entry.usbInterface, true)) continue
                claimed.add(entry.usbInterface)
                val request = UsbRequest()
                if (!request.initialize(conn, entry.inEndpoint)) {
                    request.close()
                    continue
                }
                val size = entry.inEndpoint.maxPacketSize.takeIf { it in 1..USB_PACKET_MAX } ?: USB_PACKET_MAX
                inputs.add(InputRequest(entry.usbInterface.id, request, ByteBuffer.allocateDirect(size)))
                ok.add(entry.usbInterface.id)
            }
            return ok
        }

        override fun awaitInput(report: InputReport): Boolean {
            val conn = connection ?: return false
            synchronized(requestLock) {
                if (inputCancelled) return false
                for (input in inputs) {
                    if (input.queued) continue
                    input.buffer.clear()
                    if (!input.request.queue(input.buffer)) return false
                    input.queued = true
                }
            }
            val completed = conn.requestWait() ?: return false
            synchronized(requestLock) {
                val input = inputs.firstOrNull { it.request === completed } ?: return false
                input.queued = false
                if (inputCancelled) return false
                input.buffer.flip()
                report.slotId = input.slotId
                report.length = input.buffer.remaining()
                input.buffer.get(report.data, 0, report.length)
            }
            return true
        }

        override fun cancelInput() = synchronized(requestLock) {
            inputCancelled = true
            for (input in inputs) if (input.queued) input.request.cancel()
        }

        override fun writeOutput(slotId: Int, report: ByteArray, timeoutMs: Int): Int {
            val conn = connection ?: return -1
            val entry = bySlot[slotId] ?: return -1
            val out = entry.outEndpoint
            if (out != null) return conn.bulkTransfer(out, report, report.size, timeoutMs)
            val reportId = report[0].toInt() and 0xFF
            return conn.controlTransfer(
                HID_SET_REPORT_REQUEST_TYPE,
                HID_SET_REPORT,
                (HID_REPORT_TYPE_OUTPUT shl 8) or reportId,
                slotId,
                report,
                0,
                report.size,
                timeoutMs,
            )
        }

        override fun sendFeature(slotId: Int, report: ByteArray, timeoutMs: Int): Int {
            val conn = connection ?: return -1
            val reportId = report[0].toInt() and 0xFF
            return conn.controlTransfer(
                HID_SET_REPORT_REQUEST_TYPE,
                HID_SET_REPORT,
                (HID_REPORT_TYPE_FEATURE shl 8) or reportId,
                slotId,
                report,
                0,
                report.size,
                timeoutMs,
            )
        }

        override fun getFeature(slotId: Int, reportId: Int, buffer: ByteArray, timeoutMs: Int): Int {
            val conn = connection ?: return -1
            return conn.controlTransfer(
                HID_GET_REPORT_REQUEST_TYPE,
                HID_GET_REPORT,
                (HID_REPORT_TYPE_FEATURE shl 8) or (reportId and 0xFF),
                slotId,
                buffer,
                0,
                buffer.size,
                timeoutMs,
            )
        }

        override fun close() {
            val conn = connection ?: return
            connection = null
            for (iface in claimed) runCatching { conn.releaseInterface(iface) }
            claimed.clear()
            runCatching { conn.close() }
            for (input in inputs) input.request.close()
            inputs.clear()
        }

        private class InputRequest(val slotId: Int, val request: UsbRequest, val buffer: ByteBuffer) {
            var queued = false
        }
    }

    internal data class ControllerInterface(
        val usbInterface: UsbInterface,
        val inEndpoint: UsbEndpoint,
        val outEndpoint: UsbEndpoint?,
    )

    internal sealed class ParsedPacket {
        class State(val reportId: Int, val payload: ByteArray) : ParsedPacket()
        class Battery(val percent: Int, val voltageMv: Int) : ParsedPacket()
        class Wireless(val connected: Boolean) : ParsedPacket()
    }

    companion object {
        private val slotLock = Any()
        @Volatile private var slotOwner: SteamControllerUsb? = null
        private val heldDevices = ConcurrentHashMap<String, SteamControllerUsb>()
        /** Held for the moment in which interfaces of one device are claimed, here or by [returnLeftover]. */
        private val claimLock = Any()

        private const val FALLBACK_RUMBLE_RESEND_MS = 40L
        private const val FALLBACK_RUMBLE_QUIET_MS = 50L
        private const val TAG = "SteamControllerUsb"
        private const val SLOT = TritonSlot.SLOT
        private const val RETRY_MS = 2_000L
        private const val LIZARD_REFRESH_MS = 3_000L
        private const val OUTPUT_POLL_MS = 4L
        private const val CONTROL_TIMEOUT_MS = 250
        private const val OUTPUT_TIMEOUT_MS = 50
        private const val GUEST_FEATURE_BUDGET_MS = 500L
        private const val FEATURE_RETRY_SLEEP_MS = 15L
        private const val FEATURE_SEND_RETRIES = 5
        private const val FEATURE_GET_RETRIES = 15
        private const val MAX_FAST_FAILURES = 5
        private const val MAX_READ_RETRIES = 3
        private const val MAX_OUTPUT_BURST = 8
        private const val USB_PACKET_MAX = 64

        const val VALVE_VENDOR_ID = 0x28DE
        const val PID_TRITON_WIRED = 0x1302
        const val PID_PROTEUS_DONGLE = 0x1304
        const val PID_NEREID_DONGLE = 0x1305

        private const val STATE_BYTES = 45
        internal const val FEATURE_REPORT_BYTES = 64

        internal const val REPORT_ID_FEATURES_CONTROLLER = 0x01
        internal const val REPORT_ID_FEATURES_DONGLE = 0x02
        internal const val REPORT_ID_STATE_FULL = 0x42
        internal const val REPORT_ID_BATTERY = 0x43
        internal const val REPORT_ID_STATE_BLE = 0x45
        internal const val REPORT_ID_WIRELESS_X = 0x46
        internal const val REPORT_ID_STATE_TIMESTAMP = 0x47
        internal const val REPORT_ID_WIRELESS = 0x79
        private const val REPORT_ID_HAPTIC_FIRST = 0x80
        private const val REPORT_ID_HAPTIC_LAST = 0x85

        private const val CMD_SET_SETTINGS_VALUES = 0x87
        private const val CMD_DONGLE_GET_WIRELESS_STATE = 0xB4
        private const val SETTING_LIZARD_MODE = 0x09
        private const val WIRELESS_EVENT_DISCONNECT = 1
        private const val WIRELESS_EVENT_CONNECT = 2

        private const val HID_SET_REPORT_REQUEST_TYPE = 0x21
        private const val HID_GET_REPORT_REQUEST_TYPE = 0xA1
        private const val HID_GET_REPORT = 0x01
        private const val HID_SET_REPORT = 0x09
        private const val HID_REPORT_TYPE_OUTPUT = 0x02
        private const val HID_REPORT_TYPE_FEATURE = 0x03

        @JvmStatic
        fun isSupportedUsbIds(vendorId: Int, productId: Int): Boolean =
            vendorId == VALVE_VENDOR_ID && (productId == PID_TRITON_WIRED || isProteusDongle(productId))

        @JvmStatic
        fun isProteusDongle(productId: Int): Boolean =
            productId == PID_PROTEUS_DONGLE || productId == PID_NEREID_DONGLE

        @JvmStatic
        fun isSupportedDevice(device: UsbDevice): Boolean =
            isSupportedUsbIds(device.vendorId, device.productId)

        /** True while this driver has the device or may still claim it. */
        @JvmStatic
        fun reserves(device: UsbDevice): Boolean = slotOwner?.reservesDevice(device) == true

        /** True for an interface that this driver reads or is about to claim. Nothing else may take that one. */
        @JvmStatic
        fun reserves(device: UsbDevice, iface: UsbInterface): Boolean =
            slotOwner?.reservesInterface(device, iface) == true

        @JvmStatic
        fun hasController(context: Context): Boolean {
            val manager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
            return runCatching { manager.deviceList.values.any(::isSupportedDevice) }
                .onFailure { Log.w(TAG, "USB device list unreadable", it) }
                .getOrDefault(false)
        }

        // Proteus/Nereid dongles expose 4 controller HID interfaces on 2..5; 0-1 are internal comms and 6 is pogo pins.
        internal fun isControllerInterface(productId: Int, interfaceId: Int, interfaceClass: Int): Boolean {
            if (interfaceClass != UsbConstants.USB_CLASS_HID) return false
            return if (isProteusDongle(productId)) interfaceId in 2..5 else true
        }

        internal fun findControllerInterfaces(device: UsbDevice): List<ControllerInterface> {
            val seen = mutableSetOf<Int>()
            val result = mutableListOf<ControllerInterface>()
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                if (!isControllerInterface(device.productId, iface.id, iface.interfaceClass)) continue
                if (!seen.add(iface.id)) continue
                var inEp: UsbEndpoint? = null
                var outEp: UsbEndpoint? = null
                for (j in 0 until iface.endpointCount) {
                    val ep = iface.getEndpoint(j)
                    if (ep.type != UsbConstants.USB_ENDPOINT_XFER_INT) continue
                    if (ep.direction == UsbConstants.USB_DIR_IN && inEp == null) inEp = ep
                    else if (ep.direction == UsbConstants.USB_DIR_OUT && outEp == null) outEp = ep
                }
                if (inEp != null) result.add(ControllerInterface(iface, inEp, outEp))
            }
            return result
        }

        internal fun buildLizardOffPacket(): ByteArray = ByteArray(FEATURE_REPORT_BYTES).apply {
            this[0] = REPORT_ID_FEATURES_CONTROLLER.toByte()
            this[1] = CMD_SET_SETTINGS_VALUES.toByte()
            this[2] = 0x03
            this[3] = SETTING_LIZARD_MODE.toByte()
        }

        // The output reports /dev/hidraw18 advertises, which are also the only ones Bluetooth has a characteristic for.
        internal fun isHapticReport(report: ByteArray): Boolean =
            (report[0].toInt() and 0xFF) in REPORT_ID_HAPTIC_FIRST..REPORT_ID_HAPTIC_LAST

        // /dev/hidraw18 advertises only the controller's feature report; the dongle's own one stays with this driver.
        internal fun buildFeaturePacket(report: ByteArray): ByteArray? {
            val id = report[0].toInt() and 0xFF
            if (id != 0 && id != REPORT_ID_FEATURES_CONTROLLER) return null
            val packet = ByteArray(FEATURE_REPORT_BYTES)
            packet[0] = REPORT_ID_FEATURES_CONTROLLER.toByte()
            val copyLen = minOf(report.size - 1, FEATURE_REPORT_BYTES - 1)
            if (copyLen > 0) System.arraycopy(report, 1, packet, 1, copyLen)
            return packet
        }

        // First 45 bytes of 0x42 (TritonMTUFull_t) match 0x45 (TritonMTUNoQuat_t), which /dev/hidraw18 advertises.
        internal fun parseInputPacket(data: ByteArray, length: Int): ParsedPacket? {
            if (length < 2) return null
            return when (data[0].toInt() and 0xFF) {
                REPORT_ID_STATE_FULL, REPORT_ID_STATE_BLE -> {
                    if (length < 1 + STATE_BYTES) null
                    else ParsedPacket.State(REPORT_ID_STATE_BLE, data.copyOfRange(1, 1 + STATE_BYTES))
                }
                REPORT_ID_STATE_TIMESTAMP -> {
                    if (length < 1 + STATE_BYTES) null
                    else ParsedPacket.State(REPORT_ID_STATE_TIMESTAMP, data.copyOfRange(1, 1 + STATE_BYTES))
                }
                REPORT_ID_BATTERY -> {
                    if (length < 5) null
                    else {
                        val percent = (data[2].toInt() and 0xFF).coerceIn(0, 100)
                        val voltage = (data[3].toInt() and 0xFF) or ((data[4].toInt() and 0xFF) shl 8)
                        ParsedPacket.Battery(percent, voltage)
                    }
                }
                REPORT_ID_WIRELESS, REPORT_ID_WIRELESS_X -> when (data[1].toInt() and 0xFF) {
                    WIRELESS_EVENT_CONNECT -> ParsedPacket.Wireless(true)
                    WIRELESS_EVENT_DISCONNECT -> ParsedPacket.Wireless(false)
                    else -> null
                }
                else -> null
            }
        }

        /** Null when the dongle gave no usable answer. */
        internal fun queryDongleSlotConnected(transport: UsbTransport, slotId: Int): Boolean? {
            val cmd = ByteArray(FEATURE_REPORT_BYTES).apply {
                this[0] = REPORT_ID_FEATURES_DONGLE.toByte()
                this[1] = CMD_DONGLE_GET_WIRELESS_STATE.toByte()
            }
            if (transport.sendFeature(slotId, cmd, CONTROL_TIMEOUT_MS) < 0) return null
            val reply = ByteArray(FEATURE_REPORT_BYTES)
            val read = transport.getFeature(slotId, REPORT_ID_FEATURES_DONGLE, reply, CONTROL_TIMEOUT_MS)
            if (read < 4) return null
            val offset = if ((reply[0].toInt() and 0xFF) == REPORT_ID_FEATURES_DONGLE) 1 else 0
            if ((reply[offset].toInt() and 0xFF) != CMD_DONGLE_GET_WIRELESS_STATE || reply[offset + 1].toInt() == 0) return null
            return (reply[offset + 2].toInt() and 0xFF) == WIRELESS_EVENT_CONNECT
        }

        // A write that fails is tried again only while the guest can still be waiting for what follows it. No attempt
        // starts unless [stillWanted]: a replaced instance sends nothing more to the controller it had.
        internal fun sendFeatureWithRetries(
            transport: UsbTransport,
            slotId: Int,
            packet: ByteArray,
            budgetMs: Long = GUEST_FEATURE_BUDGET_MS,
            nowMs: () -> Long = SystemClock::uptimeMillis,
            sleep: (Long) -> Unit = { Thread.sleep(it) },
            stillWanted: () -> Boolean = { true },
        ): Boolean {
            val deadline = nowMs() + budgetMs
            for (attempt in 0 until FEATURE_SEND_RETRIES) {
                val remaining = (deadline - nowMs()).toInt()
                if (remaining <= 0 || !stillWanted()) break
                if (transport.sendFeature(slotId, packet, minOf(CONTROL_TIMEOUT_MS, remaining)) >= 0) return true
                if (attempt + 1 < FEATURE_SEND_RETRIES) {
                    val sleepRemaining = deadline - nowMs()
                    if (sleepRemaining <= 0L) break
                    runCatching { sleep(minOf(FEATURE_RETRY_SLEEP_MS, sleepRemaining)) }
                }
            }
            return false
        }

        // Over 2.4 GHz, GET_REPORT can return EPIPE or a stale command briefly while the wireless reply is in flight.
        // Stay within fakeinput_steam.cpp's TRITON_FEATURE_TIMEOUT_MS (500 ms) so a silent controller cannot stall later requests.
        internal fun readFeatureWithRetries(
            transport: UsbTransport,
            slotId: Int,
            expectedCmd: Int,
            budgetMs: Long = GUEST_FEATURE_BUDGET_MS,
            nowMs: () -> Long = SystemClock::uptimeMillis,
            sleep: (Long) -> Unit = { Thread.sleep(it) },
            stillWanted: () -> Boolean = { true },
        ): ByteArray? {
            if (expectedCmd == 0) return null
            val deadline = nowMs() + budgetMs
            for (attempt in 0 until FEATURE_GET_RETRIES) {
                val remaining = (deadline - nowMs()).toInt()
                if (remaining <= 0 || !stillWanted()) break
                val buf = ByteArray(FEATURE_REPORT_BYTES)
                val read = transport.getFeature(slotId, REPORT_ID_FEATURES_CONTROLLER, buf, minOf(CONTROL_TIMEOUT_MS, remaining))
                if (read > 1) {
                    val reply = if (read == buf.size) buf else buf.copyOf(read)
                    val cmdOffset = if ((reply[0].toInt() and 0xFF) == REPORT_ID_FEATURES_CONTROLLER) 1 else 0
                    val replyCmd = if (cmdOffset < reply.size) reply[cmdOffset].toInt() and 0xFF else 0
                    if (replyCmd == expectedCmd) return reply
                }
                if (attempt + 1 < FEATURE_GET_RETRIES) {
                    val sleepRemaining = deadline - nowMs()
                    if (sleepRemaining <= 0L) break
                    runCatching { sleep(minOf(FEATURE_RETRY_SLEEP_MS, sleepRemaining)) }
                }
            }
            return null
        }

        internal fun usbDeviceExtra(intent: Intent): UsbDevice? = runCatching {
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") (intent.getParcelableExtra<Parcelable>(UsbManager.EXTRA_DEVICE) as? UsbDevice)
        }.getOrNull()

        fun virtualRumble(strong: Int, weak: Int, durationMs: Long) {
            val owner = slotOwner ?: return
            owner.postIfWorker {
                val now = SystemClock.uptimeMillis()
                owner.fallbackRumbleReport = SteamControllerBle.rumblePacket(strong, weak)
                owner.fallbackRumbleUntil = if (strong == 0 && weak == 0) 0L else now + durationMs.coerceIn(0L, 5000L)
                owner.nextFallbackRumble = now
            }
        }

        fun returnLeftover(context: Context) {
            Thread({
                runCatching {
                    val usb = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return@runCatching
                    for (device in usb.deviceList.values) {
                        if (!isSupportedDevice(device) || !usb.hasPermission(device)) continue
                        val interfaces = findControllerInterfaces(device)
                        if (interfaces.isEmpty()) continue
                        var returned = false
                        // A session that starts now claims this device before or after this, not in the middle of it.
                        synchronized(claimLock) {
                            val connection = usb.openDevice(device) ?: return@synchronized
                            for (entry in interfaces) {
                                if (connection.claimInterface(entry.usbInterface, false)) {
                                    connection.releaseInterface(entry.usbInterface)
                                    returned = true
                                }
                            }
                            connection.close()
                        }
                        if (returned) Log.i(TAG, "returned USB Steam Controller \"${device.productName}\" to Android")
                    }
                }.onFailure { Log.w(TAG, "returning USB Steam Controller to Android failed", it) }
            }, "sc-usb-return").start()
        }

        @Volatile @JvmStatic
        var connected = false
            private set

        @JvmStatic
        val activeModel: SteamControllerModel?
            get() = if (connected) SteamControllerModel.TRITON_2025 else null

        @Volatile @JvmStatic
        var batteryVoltageMv = 0
            private set

        @Volatile @JvmStatic
        var batteryPercent = 100
            private set

        @Volatile @JvmStatic
        var listener: (() -> Unit)? = null
    }
}
