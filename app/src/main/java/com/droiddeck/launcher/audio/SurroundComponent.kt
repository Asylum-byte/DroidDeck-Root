package com.droiddeck.launcher.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.Spatializer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.droiddeck.launcher.core.SessionPart
import java.io.File
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Keeps [control] at the speakers Android renders on the current output for as long as the session runs. */
class SurroundComponent(
    val control: File,
    private val debounceMs: Long = AudioTimingComponent.ROUTE_DEBOUNCE_MS,
    private val probe: () -> Int,
    private val outputs: () -> Set<Int>,
    private val onSpeakers: (Int) -> Unit,
) : SessionPart() {
    private val lock = Any()
    private var executor: ScheduledExecutorService? = null
    private var unwatch: List<() -> Unit> = emptyList()
    private var stopped = false
    private var publishedOutputs: Set<Int>? = null
    private var outputChanges = 0

    @Volatile
    private var published: Int? = null

    val speakers: Int
        get() = published ?: SurroundSound.STEREO

    fun publish() {
        val found = probe()
        val on = outputs()
        synchronized(lock) {
            if (stopped || (found == published && on == publishedOutputs)) return
            val change = if (on == publishedOutputs) outputChanges else outputChanges + 1
            if (!SurroundSound.write(control, found, change)) {
                Log.w(TAG, "could not write $control")
                return
            }
            publishedOutputs = on
            outputChanges = change
            if (found == published) return
            published = found
        }
        Log.i(TAG, "audio: this output renders speakers 0x${found.toString(16)}")
        onSpeakers(found)
    }

    internal fun onRouteChanged() {
        val exec = synchronized(lock) { executor.takeUnless { stopped } } ?: return
        runCatching { exec.schedule(::publish, debounceMs, TimeUnit.MILLISECONDS) }
    }

    override fun start() {
        synchronized(lock) {
            if (stopped) return
            // Its thread lasts only as long as an output change takes to settle.
            executor = ScheduledThreadPoolExecutor(1) { Thread(it, "surround-sound").apply { isDaemon = true } }.apply {
                setKeepAliveTime(1, TimeUnit.SECONDS)
                allowCoreThreadTimeOut(true)
            }
        }
        val context = app() ?: return
        keep { watchDevices(context) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2) keep { watchSpatializer(context) }
    }

    /** Each watch by itself: one that fails neither loses the other's end nor keeps it from starting. */
    private fun keep(watch: () -> (() -> Unit)?) {
        val end = try {
            watch()
        } catch (e: Exception) {
            Log.w(TAG, "audio: could not watch the output's speakers", e)
            null
        } ?: return
        val late = synchronized(lock) {
            if (!stopped) unwatch += end
            stopped
        }
        if (late) end()
    }

    private fun watchDevices(context: Context): (() -> Unit)? {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) = onRouteChanged()
            override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) = onRouteChanged()
        }
        manager.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        return { manager.unregisterAudioDeviceCallback(callback) }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.S_V2)
    private fun watchSpatializer(context: Context): () -> Unit {
        val spatializer = SurroundSound.spatializer(context)
        val listener = object : Spatializer.OnSpatializerStateChangedListener {
            override fun onSpatializerEnabledChanged(spat: Spatializer, enabled: Boolean) = onRouteChanged()
            override fun onSpatializerAvailableChanged(spat: Spatializer, available: Boolean) = onRouteChanged()
        }
        spatializer.addOnSpatializerStateChangedListener({ it.run() }, listener)
        return { spatializer.removeOnSpatializerStateChangedListener(listener) }
    }

    override fun stop() {
        val watched = synchronized(lock) {
            stopped = true
            executor?.shutdownNow()
            executor = null
            unwatch.also { unwatch = emptyList() }
        }
        watched.forEach { runCatching(it) }
        control.delete()
    }

    private companion object {
        const val TAG = "SurroundSound"
    }
}
