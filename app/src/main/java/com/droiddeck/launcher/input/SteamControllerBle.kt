package com.droiddeck.launcher.input

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import com.droiddeck.launcher.core.SteamIntegration
import com.droiddeck.launcher.input.steamcontroller.Sc2015PacketReassembler
import com.droiddeck.launcher.input.steamcontroller.Sc2015ReportParser
import com.droiddeck.launcher.input.steamcontroller.Sc2015State
import com.droiddeck.launcher.input.steamcontroller.SteamControllerDebug
import com.droiddeck.launcher.input.steamcontroller.SteamControllerModel
import com.droiddeck.launcher.input.steamcontroller.SteamControllerUuids
import com.droiddeck.launcher.session.SessionState
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.UUID

@SuppressLint("MissingPermission")
class SteamControllerBle(private val context: Context, router: InputRouter? = null) {
    private val inputLock = router ?: Any()
    private var routedInput = router?.let(::TritonInputRouter)
    @Volatile private var stopped = false
    private var started = false
    private val thread = HandlerThread("steam-controller-ble").apply { start() }
    private val handler = Handler(thread.looper)
    private class QueuedGattOp(
        val uuid: UUID,
        val value: ByteArray?,
        val featureRequest: Long = 0L,
        val featureGeneration: Long = -1L,
        val kind: OutputKind = OutputKind.OTHER,
    )

    private val outputReports = mutableMapOf<Int, UUID>()
    private val queuedWrites = ArrayDeque<QueuedGattOp>()
    internal enum class OutputKind { OTHER, NATIVE_RUMBLE, FALLBACK_RUMBLE;
        val retry get() = this != FALLBACK_RUMBLE
    }
    private var gatt: BluetoothGatt? = null
    private var running = false
    private var input: UUID? = null
    private var reportId = 0
    private var model = SteamControllerModel.TRITON_2025
    private val reassembler2015 = Sc2015PacketReassembler()
    private val state2015 = Sc2015State()
    private val tritonBuffer2015 = ByteArray(STATE_BYTES)
    private var packetCounter2015 = 0
    private var connectTimeNs = 0L
    private var pendingFeatureCmd2015 = 0
    private var lastImuModeCmd2015: ByteArray? = null
    private var lastStateEmitMs = 0L
    private val connectTask = Runnable { connect() }
    private val keepAliveTask = Runnable { keepAlive2015() }
    private val lizardRetryTask = Runnable { refreshLizardMode() }
    private val outputPollTask: Runnable = Runnable { pollOutput() }
    private var outputRetryPending = false
    private val outputRetryTask: Runnable = Runnable {
        outputRetryPending = false
        writeNextOutput()
    }
    private val fwTimestamp2015 by lazy { resolveFwTimestamp() }
    private var lizardOffSent = false
    private var lizardWriteInFlight = false
    private var reportedNone = false
    private var discoveries = 0
    private var outputSequence = 0L
    private var outputWritePending = false
    private var featureRead = 0L
    private var fallbackRumbleUntil = 0L
    private var fallbackRumbleReport = rumblePacket(0, 0)
    private var nextFallbackRumble = 0L
    private var lastNativeRumble = -RUMBLE_TIMEOUT_MS

    private var activeFeatureReadRequest = 0L
    private var activeFeatureReadGeneration = -1L

    fun start(): Unit = synchronized(inputLock) {
        if (stopped || started) return@synchronized
        started = true
        synchronized(slotLock) {
            // A relaunched session starts this before the previous activity stops its own.
            val previous = slotOwner
            slotOwner = this
            connected = false
            activeModel = null
            if (previous != null) {
                TritonSlot.releaseOrClear(previous) {
                    FakeInputWriter.writeTritonState(SLOT, 0x45, ByteArray(STATE_BYTES))
                    FakeInputWriter.setTritonConnected(SLOT, false)
                }
            } else {
                TritonSlot.resetIfUnowned {
                    FakeInputWriter.writeTritonState(SLOT, 0x45, ByteArray(STATE_BYTES))
                    FakeInputWriter.setTritonConnected(SLOT, false)
                }
            }
        }
        handler.post {
            if (stopped || slotOwner !== this || running) return@post
            running = true
            Log.i(TAG, "looking for a paired Steam Controller")
            connect()
        }
    }

    private inline fun withSlot(block: () -> Unit) = synchronized(inputLock) {
        synchronized(slotLock) {
            if (!stopped && slotOwner === this) block()
        }
    }

    fun stop() {
        synchronized(inputLock) {
            if (stopped) return
            stopped = true
            routedInput?.close()
            routedInput = null
            synchronized(slotLock) {
                if (slotOwner === this) {
                    TritonSlot.releaseOrClear(this) {
                        FakeInputWriter.writeTritonState(SLOT, if (reportId == 0x47) 0x47 else 0x45, ByteArray(STATE_BYTES))
                        FakeInputWriter.setTritonConnected(SLOT, false)
                    }
                    connected = false
                    activeModel = null
                    slotOwner = null
                }
            }
        }
        handler.post {
            running = false
            handler.removeCallbacksAndMessages(null)
            disconnect("session ended")
            thread.quitSafely()
        }
    }

    private fun retryConnection(why: String) {
        if (gatt != null) disconnect(why) else Log.w(TAG, why)
        if (running && !stopped && slotOwner === this) handler.postDelayed(connectTask, RETRY_MS)
    }

    private fun connect() {
        if (stopped || slotOwner !== this || !running || gatt != null) return
        if (SessionState.suspended || !SteamIntegration.bluetoothAllowed(context)) {
            handler.postDelayed(connectTask, RETRY_MS)
            return
        }
        try {
            connectPairedDevice()
        } catch (e: SecurityException) {
            retryConnection("Bluetooth permission lost during connection")
        }
    }

    private fun connectPairedDevice() {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val bonded = runCatching { adapter?.takeIf(BluetoothAdapter::isEnabled)?.bondedDevices }
            .onFailure { Log.w(TAG, "paired devices unreadable", it) }
            .getOrNull()
        val device = bonded?.firstOrNull(::isSteamController)
        if (device == null) {
            if (!reportedNone) {
                reportedNone = true
                Log.i(TAG, "no paired Steam Controller (Bluetooth ${if (adapter?.isEnabled == true) "on" else "off"}; paired: " +
                    (bonded?.joinToString { "\"${it.name}\" type ${it.type}" } ?: "unreadable") + "); looking again every ${RETRY_MS / 1000} s")
            }
            handler.postDelayed(connectTask, RETRY_MS)
            return
        }
        reportedNone = false
        Log.i(TAG, "connecting to \"${device.name}\"")
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler)
        if (gatt == null) retryConnection("Bluetooth refused connection")
    }

    private fun discover(g: BluetoothGatt) {
        if (g !== gatt || stopped || slotOwner !== this) return
        try {
            if (!g.discoverServices()) retryConnection("Bluetooth refused service discovery")
        } catch (e: SecurityException) {
            retryConnection("Bluetooth permission lost during service discovery")
        }
    }

    private fun disconnect(why: String) {
        val g = gatt ?: return
        gatt = null
        discoveries = 0
        input = null
        lizardOffSent = false
        lizardWriteInFlight = false
        handler.removeCallbacks(keepAliveTask)
        handler.removeCallbacks(lizardRetryTask)
        handler.removeCallbacks(outputPollTask)
        handler.removeCallbacks(outputRetryTask)
        outputRetryPending = false
        outputWritePending = false
        featureRead = 0L
        activeFeatureReadRequest = 0L
        activeFeatureReadGeneration = -1L
        pendingFeatureCmd2015 = 0
        lastImuModeCmd2015 = null
        reassembler2015.reset()
        state2015.reset()
        queuedWrites.clear()
        fallbackRumbleUntil = 0L
        nextFallbackRumble = 0L
        lastNativeRumble = -RUMBLE_TIMEOUT_MS
        outputReports.clear()
        synchronized(inputLock) {
            if (!stopped) {
                release()
                withSlot {
                    TritonSlot.releaseOrClear(this) {
                        FakeInputWriter.setTritonConnected(SLOT, false)
                    }
                    connected = false
                    activeModel = null
                }
            }
        }
        // Android can refuse these (BLUETOOTH_CONNECT revoked); an exception on this thread would end the app.
        runCatching { g.disconnect() }.onFailure { Log.w(TAG, "disconnect failed", it) }
        runCatching { g.close() }.onFailure { Log.w(TAG, "close failed", it) }
        Log.i(TAG, "disconnected: $why")
        listener?.invoke()
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) return
            SteamControllerDebug.log("GATT connection state change: status=$status newState=$newState")
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                discover(g)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                retryConnection("link lost (status $status)")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                retryConnection("service discovery failed (status $status)")
                return
            }
            SteamControllerDebug.log("GATT services discovered, requesting MTU 517")
            if (!g.requestMtu(517)) subscribe(g)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            SteamControllerDebug.log("GATT MTU changed: mtu=$mtu status=$status")
            if (g === gatt) subscribe(g)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (g !== gatt || descriptor.uuid != CCCD || descriptor.characteristic.uuid != input) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                retryConnection("notification subscription failed (status $status)")
                return
            }
            withSlot {
                if (connected) return
                handler.removeCallbacks(outputPollTask)
                Log.i(TAG, "subscribed to $model report 0x%02x (status %d)".format(reportId, status))
                connected = true
                activeModel = model
                TritonSlot.acquire(this@SteamControllerBle, TritonSlot.Transport.BLE, ::onDisplaced) {
                    FakeInputWriter.setTritonConnected(SLOT, true)
                }
            }
            listener?.invoke()
            if (connected) {
                if (model == SteamControllerModel.ORIGINAL_2015) {
                    runCatching { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                    handler.removeCallbacks(keepAliveTask)
                    handler.postDelayed(keepAliveTask, KEEPALIVE_2015_MS)
                }
                refreshLizardMode()
                pollOutput()
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (g !== gatt) return
            @Suppress("DEPRECATION")
            val isValveModeWrite = characteristic.uuid == REPORT && !lizardOffSent && (
                model != SteamControllerModel.ORIGINAL_2015 ||
                    lizardWriteInFlight ||
                    characteristic.value?.contentEquals(SteamControllerUuids.VALVE_MODE_2015) == true
                )
            lizardWriteInFlight = false
            if (isValveModeWrite) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    lizardOffSent = true
                    handler.removeCallbacks(lizardRetryTask)
                    Log.i(TAG, "lizard mode off for $model (status $status)")
                } else {
                    Log.w(TAG, "lizard mode off write failed for $model (status $status)")
                    if (model == SteamControllerModel.ORIGINAL_2015 && running && connected) {
                        handler.removeCallbacks(lizardRetryTask)
                        handler.postDelayed(lizardRetryTask, LIZARD_RETRY_2015_MS)
                    }
                }
            } else if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "output report write failed for ${characteristic.uuid} (status $status)")
            }
            outputWritePending = false
            writeNextOutput()
        }

        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (g === gatt) onFeatureRead(value.takeIf { status == BluetoothGatt.GATT_SUCCESS })
        }

        @Deprecated("Below Android 13 only", ReplaceWith(""))
        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            if (g === gatt) onFeatureRead(characteristic.value.takeIf { status == BluetoothGatt.GATT_SUCCESS })
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (g === gatt && characteristic.uuid == input) {
                if (model == SteamControllerModel.ORIGINAL_2015) onNotification2015(value) else onState(value)
            }
        }

        @Deprecated("Below Android 13 only", ReplaceWith(""))
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            if (g === gatt && characteristic.uuid == input) {
                val value = characteristic.value ?: return
                if (model == SteamControllerModel.ORIGINAL_2015) onNotification2015(value) else onState(value)
            }
        }
    }

    private fun subscribe(g: BluetoothGatt) {
        if (stopped || slotOwner !== this || g !== gatt || input != null) return
        val service = g.getService(SERVICE)
        if (service == null) {
            Log.w(TAG, "no Valve service on \"${g.device.name}\" (attempt ${discoveries + 1}); services: " +
                g.services.joinToString { it.uuid.toString().take(8) })
            if (++discoveries < 3) {
                refreshCache(g)
                handler.postDelayed({ discover(g) }, 500)
            } else {
                retryConnection("no Valve service")
            }
            return
        }
        SteamControllerDebug.log("Valve service characteristics: " +
            service.characteristics.joinToString { "${it.uuid.toString().take(8)}(props=0x${it.properties.toString(16)})" })

        val chr = service.getCharacteristic(INPUT_0X47)?.also {
            reportId = 0x47
            model = SteamControllerModel.TRITON_2025
        } ?: service.getCharacteristic(INPUT_0X45)?.also {
            reportId = 0x45
            model = SteamControllerModel.TRITON_2025
        } ?: service.getCharacteristic(INPUT_2015)?.also {
            reportId = 0x45
            model = SteamControllerModel.ORIGINAL_2015
        }
        if (chr == null) {
            retryConnection("no state report characteristic")
            return
        }
        outputReports.clear()
        if (model == SteamControllerModel.TRITON_2025) {
            service.characteristics.forEach { characteristic ->
                val uuid = characteristic.uuid.toString().lowercase()
                if (uuid.startsWith(OUTPUT_UUID_PREFIX)) {
                    val characteristicId = uuid.substring(6, 8).toIntOrNull(16) ?: return@forEach
                    val outputId = characteristicId - OUTPUT_UUID_OFFSET
                    if (outputId in 0x80..0x85) outputReports[outputId] = characteristic.uuid
                }
            }
            Log.i(TAG, "found Triton haptic reports: ${outputReports.keys.sorted().joinToString { "0x%02x".format(it) }}")
        } else {
            reassembler2015.reset()
            state2015.reset()
            packetCounter2015 = 0
            connectTimeNs = System.nanoTime()
            Log.i(TAG, "detected Steam Controller (2015 BLE) on characteristic ${chr.uuid.toString().take(8)}")
        }
        input = chr.uuid
        if (!g.setCharacteristicNotification(chr, true)) return retryConnection("Bluetooth refused notifications")
        val cccd = chr.getDescriptor(CCCD) ?: return retryConnection("state report cannot notify")
        val useIndicate = chr.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0 &&
            chr.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
        @Suppress("DEPRECATION")
        cccd.value = if (useIndicate) {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        @Suppress("DEPRECATION")
        if (!g.writeDescriptor(cccd)) retryConnection("Bluetooth refused notification subscription")
    }

    private fun refreshCache(g: BluetoothGatt) {
        runCatching { g.javaClass.getMethod("refresh").invoke(g) }
            .onFailure { Log.w(TAG, "could not refresh the service cache", it) }
    }

    private fun refreshLizardMode() = withSlot {
        if (!connected) return@withSlot
        if (model == SteamControllerModel.ORIGINAL_2015) {
            if (lizardOffSent || lizardWriteInFlight ||
                queuedWrites.any { it.uuid == REPORT && it.value?.contentEquals(SteamControllerUuids.VALVE_MODE_2015) == true }) {
                return@withSlot
            }
            enqueueOutput(REPORT, SteamControllerUuids.VALVE_MODE_2015.copyOf())
            lastImuModeCmd2015?.let { enqueueOutput(REPORT, it.copyOf()) }
            return@withSlot
        }
        val msg = ByteArray(FEATURE_BYTES)
        msg[0] = 0x87.toByte(); msg[1] = 3; msg[2] = 9
        enqueueOutput(REPORT, msg)
        handler.postDelayed(::refreshLizardMode, LIZARD_REFRESH_MS)
    }

    private fun onNotification2015(packet: ByteArray) = withSlot {
        val deframed = reassembler2015.onNotification(packet) ?: return@withSlot
        when (val parsed = Sc2015ReportParser.parse(deframed, state2015, SystemClock.uptimeMillis())) {
            is Sc2015ReportParser.ParsedReport.State -> emitState2015()
            is Sc2015ReportParser.ParsedReport.Status -> {
                batteryVoltageMv = parsed.voltageMv
                batteryPercent = parsed.batteryPercent
            }
            else -> Unit
        }
    }

    private fun emitState2015() {
        lastStateEmitMs = SystemClock.uptimeMillis()
        val report = Sc2015ReportParser.toTritonReport(
            state = state2015,
            packetNum = ++packetCounter2015,
            elapsedUs = (System.nanoTime() - connectTimeNs) / 1_000L,
            out = tritonBuffer2015
        )
        onState(report)
    }

    // Steam Input only advances its per-pad filters on new packet numbers, and the 2015 controller goes silent while idle.
    private fun keepAlive2015(): Unit = withSlot {
        if (!running || !connected || gatt == null || model != SteamControllerModel.ORIGINAL_2015) return@withSlot
        val now = SystemClock.uptimeMillis()
        if (Sc2015ReportParser.expireIdlePads(state2015, now)) {
            SteamControllerDebug.log { "2015 BLE pad touch expired after ${Sc2015ReportParser.PAD_IDLE_TIMEOUT_MS} ms without movement" }
            emitState2015()
        } else if (now - lastStateEmitMs >= KEEPALIVE_2015_MS) {
            emitState2015()
        }
        handler.postDelayed(keepAliveTask, KEEPALIVE_2015_MS)
    }

    private fun onState(data: ByteArray) = withSlot {
        if (data.size < STATE_BYTES) return@withSlot
        if (TritonSlot.hasOtherActiveOwner(this)) return@withSlot
        if (connected && !TritonSlot.isOwnedBy(this)) {
            val reacquired = TritonSlot.acquire(this, TritonSlot.Transport.BLE, ::onDisplaced) {
                FakeInputWriter.setTritonConnected(SLOT, true)
            }
            if (!reacquired) return@withSlot
            handler.removeCallbacks(outputPollTask)
            handler.post(outputPollTask)
        }
        val timing = InputTiming.begin()
        val report = routedInput?.route(data) ?: data
        // USB can take the slot from another thread between the check above and this write.
        TritonSlot.unlessDisplaced(this) { FakeInputWriter.writeTritonState(SLOT, reportId, report) }
        InputTiming.end(timing)
    }

    private fun onDisplaced() {
        handler.post { if (!TritonSlot.isOwnedBy(this)) release() }
    }

    private fun release() = synchronized(inputLock) {
        if (stopped) return@synchronized
        routedInput?.release()
        withSlot {
            TritonSlot.unlessDisplaced(this) {
                FakeInputWriter.writeTritonState(SLOT, if (reportId == 0x47) 0x47 else 0x45, ByteArray(STATE_BYTES))
            }
        }
    }

    private fun consumeOutput() {
        var output: ByteArray? = null
        TritonSlot.unlessDisplaced(this) {
            output = FakeInputWriter.readTritonOutput(SLOT, outputSequence)?.also {
                if (it[8] != 0.toByte()) TritonSlot.recordFeatureSet(this)
            }
        }
        output?.let {
            outputSequence = ByteBuffer.wrap(it, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
            val report = it.copyOfRange(9, it.size)
            val feature = it[8] != 0.toByte()
            sendOutputReport(feature, report, nativeOutputKind(feature, report))
        }
    }

    private fun pollOutput(): Unit = withSlot {
        if (!running || !connected || gatt == null) return@withSlot
        // While USB has the slot there is nothing to forward. onState starts this again with the slot.
        val generation = TritonSlot.ownedGeneration(this)
        if (generation < 0L) return@withSlot
        consumeOutput()
        val request = FakeInputWriter.readTritonFeatureRequest(SLOT)
        if (request != 0L && request != featureRead) {
            featureRead = request
            // Drain any SET_FEATURE command published after the initial poll and before GET_FEATURE.
            consumeOutput()
            if (TritonSlot.hasForeignFeatureSet(this)) {
                TritonSlot.ifOwnedGeneration(this, generation) {
                    FakeInputWriter.writeTritonFeatureReply(SLOT, featureRead, null)
                }
            } else if (model == SteamControllerModel.ORIGINAL_2015) {
                val reply = Sc2015ReportParser.buildFeatureReply(
                    command = pendingFeatureCmd2015,
                    batteryMv = state2015.batteryVoltageMv,
                    fwTimestamp = fwTimestamp2015
                )
                TritonSlot.ifOwnedGeneration(this, generation) {
                    FakeInputWriter.writeTritonFeatureReply(SLOT, featureRead, reply)
                }
            } else {
                queuedWrites.addLast(QueuedGattOp(REPORT, null, request, generation))
                writeNextOutput()
            }
        }
        if (fallbackRumbleUntil != 0L) pollFallbackRumble()
        handler.postDelayed(outputPollTask, OUTPUT_POLL_MS)
    }

    private fun pollFallbackRumble() {
        val now = SystemClock.uptimeMillis()
        if (now >= fallbackRumbleUntil) fallbackRumbleUntil = 0L
        if (!fallbackRumbleAllowed(now, fallbackRumbleUntil, nextFallbackRumble, lastNativeRumble) ||
            outputWritePending || queuedWrites.isNotEmpty()) return
        if (PadBridge.nativeSteamControllerPrimary() && !PadBridge.anyGuestControllerConnected()) {
            sendOutputReport(false, fallbackRumbleReport, OutputKind.FALLBACK_RUMBLE)
        }
        nextFallbackRumble = now + RUMBLE_RESEND_MS
    }

    private fun resolveFwTimestamp(): Int {
        val cfg = File(context.filesDir, "linuxfs/root/.local/share/Steam/bin/hardwareupdater/hardwareupdater.cfg")
        val shipped = runCatching {
            cfg.useLines { lines ->
                lines.firstNotNullOfOrNull { line ->
                    val idx = line.indexOf("TRITON_FW_TS:")
                    if (idx < 0) null
                    else line.substring(idx + "TRITON_FW_TS:".length).trim().removePrefix("0x").removePrefix("0X")
                        .takeWhile { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
                        .toLongOrNull(16)?.toInt()
                }
            }
        }.getOrNull() ?: 0
        return if (shipped.toUInt() > Sc2015ReportParser.TRITON_FW_TIMESTAMP.toUInt()) shipped else Sc2015ReportParser.TRITON_FW_TIMESTAMP
    }

    private fun onFeatureRead(value: ByteArray?) = withSlot {
        outputWritePending = false
        val request = activeFeatureReadRequest
        val generation = activeFeatureReadGeneration
        activeFeatureReadRequest = 0L
        activeFeatureReadGeneration = -1L
        if (request != 0L) {
            TritonSlot.ifOwnedGeneration(this, generation) {
                if (value == null) Log.w(TAG, "feature read failed")
                FakeInputWriter.writeTritonFeatureReply(SLOT, request, value)
            }
        }
        writeNextOutput()
    }

    private fun sendOutputReport(feature: Boolean, report: ByteArray, kind: OutputKind = OutputKind.OTHER) {
        if (report.size < 2) return
        if (model == SteamControllerModel.ORIGINAL_2015) {
            if (feature) {
                pendingFeatureCmd2015 = report[1].toInt() and 0xFF
                Sc2015ReportParser.extractImuModeCommand(report)?.let { imuCmd ->
                    lastImuModeCmd2015 = imuCmd
                    enqueueOutput(REPORT, imuCmd)
                }
            }
            return
        }
        val characteristic = if (feature) {
            REPORT
        } else {
            val id = report[0].toInt() and 0xff
            outputReports[id] ?: run {
                Log.w(TAG, "no BLE output characteristic for report 0x%02x".format(id))
                return
            }
        }
        enqueueOutput(characteristic, report.copyOfRange(1, report.size - 1), kind)
    }

    private fun enqueueOutput(characteristic: UUID, value: ByteArray?, kind: OutputKind = OutputKind.OTHER) {
        queuedWrites.addLast(QueuedGattOp(characteristic, value, kind = kind))
        writeNextOutput()
    }

    private fun retryOutput(write: QueuedGattOp) {
        queuedWrites.addFirst(write)
        outputRetryPending = handler.postDelayed(outputRetryTask, OUTPUT_RETRY_MS)
    }

    private fun writeNextOutput() = withSlot {
        if (outputWritePending || outputRetryPending) return@withSlot
        val g = gatt ?: return@withSlot
        while (true) {
            val op = queuedWrites.pollFirst() ?: return@withSlot
            if (op.value == null && op.featureRequest != 0L && TritonSlot.ownedGeneration(this) != op.featureGeneration) continue
            val characteristic = g.getService(SERVICE)?.getCharacteristic(op.uuid)
            if (characteristic == null) {
                Log.w(TAG, "BLE output characteristic ${op.uuid} disappeared")
                return@withSlot
            }
            if (op.value == null) {
                if (g.readCharacteristic(characteristic)) {
                    activeFeatureReadRequest = op.featureRequest
                    activeFeatureReadGeneration = op.featureGeneration
                    outputWritePending = true
                } else {
                    retryOutput(op)
                }
                return@withSlot
            }
            @Suppress("DEPRECATION")
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            characteristic.value = op.value
            @Suppress("DEPRECATION")
            if (!g.writeCharacteristic(characteristic)) {
                if (op.kind.retry) retryOutput(op)
            } else {
                if (op.kind == OutputKind.NATIVE_RUMBLE) lastNativeRumble = SystemClock.uptimeMillis()
                lizardWriteInFlight = op.uuid == REPORT && !lizardOffSent && (
                    model != SteamControllerModel.ORIGINAL_2015 ||
                        op.value.contentEquals(SteamControllerUuids.VALVE_MODE_2015)
                    )
                outputWritePending = true
            }
            return@withSlot
        }
    }

    companion object {
        private val slotLock = Any()
        @Volatile private var slotOwner: SteamControllerBle? = null
        private const val TAG = "SteamControllerBle"
        private const val SLOT = TritonSlot.SLOT
        private const val RETRY_MS = 5_000L
        private const val LIZARD_REFRESH_MS = 3_000L
        private const val LIZARD_RETRY_2015_MS = 500L
        private const val OUTPUT_POLL_MS = 4L
        private const val OUTPUT_RETRY_MS = 10L
        private const val KEEPALIVE_2015_MS = 10L
        private const val RUMBLE_REPORT = 0x80
        private const val RUMBLE_RESEND_MS = 40L
        private const val RUMBLE_TIMEOUT_MS = 50L

        private val HAPTIC_REPORTS = 0x80..0x85
        private val HAPTIC_FEATURES = setOf(0x8f, 0xea, 0xeb)

        internal fun nativeOutputKind(feature: Boolean, report: ByteArray): OutputKind {
            val haptic = if (feature) report.size > 1 && (report[1].toInt() and 0xff) in HAPTIC_FEATURES
                else report.isNotEmpty() && (report[0].toInt() and 0xff) in HAPTIC_REPORTS
            return if (haptic) OutputKind.NATIVE_RUMBLE else OutputKind.OTHER
        }

        internal fun rumblePacket(strong: Int, weak: Int): ByteArray =
            ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN).apply {
                put(0, RUMBLE_REPORT.toByte())
                putShort(4, strong.coerceIn(0, 65535).toShort())
                putShort(7, weak.coerceIn(0, 65535).toShort())
            }.array()

        internal fun fallbackRumbleAllowed(now: Long, until: Long, next: Long, lastNative: Long): Boolean =
            now < until && now >= next && now - lastNative >= RUMBLE_TIMEOUT_MS

        fun virtualRumble(strong: Int, weak: Int, durationMs: Long) {
            val owner = slotOwner ?: return
            owner.handler.post {
                owner.withSlot {
                    if (!connected || owner.gatt == null) return@withSlot
                    val now = SystemClock.uptimeMillis()
                    owner.fallbackRumbleReport = rumblePacket(strong, weak)
                    owner.fallbackRumbleUntil = if (strong == 0 && weak == 0) 0L else now + durationMs.coerceIn(0L, 5000L)
                    owner.nextFallbackRumble = now
                }
            }
        }

        private const val FEATURE_BYTES = 62
        private const val STATE_BYTES = 45
        private const val OUTPUT_UUID_PREFIX = "100f6c"
        private const val OUTPUT_UUID_OFFSET = 0x35

        private val SERVICE = SteamControllerUuids.SERVICE
        private val INPUT_2015 = SteamControllerUuids.INPUT_2015
        private val INPUT_0X45 = SteamControllerUuids.INPUT_0X45
        private val INPUT_0X47 = SteamControllerUuids.INPUT_0X47
        private val REPORT = SteamControllerUuids.REPORT
        private val CCCD = SteamControllerUuids.CCCD

        internal fun isSteamController(device: BluetoothDevice): Boolean =
            device.type and BluetoothDevice.DEVICE_TYPE_LE != 0 &&
                SteamControllerUuids.isSteamControllerName(device.name)

        @JvmStatic
        fun hasPairedController(context: Context): Boolean {
            if (!SteamIntegration.bluetoothAllowed(context)) return false
            val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return false
            return runCatching { adapter.isEnabled && adapter.bondedDevices.any(::isSteamController) }
                .onFailure { Log.w(TAG, "paired devices unreadable", it) }
                .getOrDefault(false)
        }

        @Volatile @JvmStatic
        var connected = false
            private set

        @Volatile @JvmStatic
        var activeModel: SteamControllerModel? = null
            private set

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
