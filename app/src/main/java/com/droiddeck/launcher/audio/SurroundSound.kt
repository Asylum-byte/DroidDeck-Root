package com.droiddeck.launcher.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.Spatializer
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.droiddeck.launcher.core.FileUtils
import java.io.File

/**
 * The speakers Android renders for a game on the current output, as the mask WAVEFORMATEXTENSIBLE, AAudio and the
 * native side (tools/directaudio/da_layout.h) share. Java's channel masks are the same bits two places up.
 */
object SurroundSound {
    private const val TAG = "SurroundSound"
    const val STEREO = 0x3
    const val FIVE_ONE = 0x3f
    const val SEVEN_ONE = 0x63f
    const val FILE_NAME = "speakers"

    fun channelMask(speakers: Int): Int = speakers shl 2

    fun offered(renders: (Int) -> Boolean): Int = listOf(SEVEN_ONE, FIVE_ONE).firstOrNull(renders) ?: STEREO

    fun supported(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2 && runCatching { spatializes(spatializer(context)) }.getOrDefault(false)

    fun current(context: Context): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S_V2) return STEREO
        return try {
            val spatializer = spatializer(context)
            if (spatializes(spatializer) && spatializer.isAvailable && spatializer.isEnabled) offered { renders(spatializer, it) }
            else STEREO
        } catch (e: Exception) {
            Log.w(TAG, "could not ask Android for its speakers; staying stereo", e)
            STEREO
        }
    }

    @RequiresApi(Build.VERSION_CODES.S_V2)
    internal fun spatializer(context: Context): Spatializer =
        (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).spatializer

    @RequiresApi(Build.VERSION_CODES.S_V2)
    private fun spatializes(spatializer: Spatializer): Boolean =
        spatializer.immersiveAudioLevel != Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE

    @RequiresApi(Build.VERSION_CODES.S_V2)
    private fun renders(spatializer: Spatializer, speakers: Int): Boolean = spatializer.canBeSpatialized(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build(),
        AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(DirectAudioTiming.SAMPLE_RATE)
            .setChannelMask(channelMask(speakers))
            .build(),
    )

    /** Read by the relay and the PulseAudio sink, which fold to stereo whatever the route does not render. */
    fun write(control: File, speakers: Int): Boolean {
        val next = File(control.path + ".new")
        return FileUtils.writeString(next, speakers.toString()) && next.renameTo(control)
    }
}
