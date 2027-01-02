package com.droiddeck.launcher.audio

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.Spatializer
import android.os.Build
import com.google.common.collect.ImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SurroundSoundTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun speakerMasksAreAndroidsOwn() {
        assertEquals(AudioFormat.CHANNEL_OUT_STEREO, SurroundSound.channelMask(SurroundSound.STEREO))
        assertEquals(AudioFormat.CHANNEL_OUT_5POINT1, SurroundSound.channelMask(SurroundSound.FIVE_ONE))
        assertEquals(AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, SurroundSound.channelMask(SurroundSound.SEVEN_ONE))
    }

    @Test fun gamesGetTheLargestLayoutTheOutputRenders() {
        assertEquals(SurroundSound.SEVEN_ONE, SurroundSound.offered { true })
        assertEquals(SurroundSound.FIVE_ONE, SurroundSound.offered { it == SurroundSound.FIVE_ONE })
        assertEquals(SurroundSound.STEREO, SurroundSound.offered { false })
    }

    @Test fun androidWithoutASpatializerStaysStereo() {
        val context = RuntimeEnvironment.getApplication()
        assertFalse(SurroundSound.supported(context))
        assertEquals(SurroundSound.STEREO, SurroundSound.current(context))
    }

    @Test fun theControlFileFollowsTheOutputAndGoesWithTheSession() {
        val control = File(folder.root, SurroundSound.FILE_NAME).apply { writeText("1599") }
        var renders = SurroundSound.STEREO
        var on = setOf(2)
        val told = mutableListOf<Int>()
        val surround = SurroundComponent(control, probe = { renders }, outputs = { on }, onSpeakers = { told += it })
        assertEquals(SurroundSound.STEREO, surround.speakers)
        surround.publish()
        assertEquals("3 1", control.readText())
        renders = SurroundSound.SEVEN_ONE
        surround.publish()
        surround.publish()
        assertEquals("1599 1", control.readText())
        // Another output with the same speakers is news to the relay and the sink, but not to the next game.
        on = setOf(9)
        surround.publish()
        assertEquals("1599 2", control.readText())
        control.delete()
        surround.publish()
        assertFalse(control.exists())
        renders = SurroundSound.FIVE_ONE
        on = setOf(2)
        surround.publish()
        assertEquals("63 3", control.readText())
        renders = SurroundSound.SEVEN_ONE
        surround.publish()
        assertEquals("1599 3", control.readText())
        assertEquals(SurroundSound.SEVEN_ONE, surround.speakers)
        assertEquals(listOf(SurroundSound.STEREO, SurroundSound.SEVEN_ONE, SurroundSound.FIVE_ONE, SurroundSound.SEVEN_ONE), told)
        surround.stop()
        assertFalse(control.exists())
        surround.publish()
        assertFalse(control.exists())
    }

    @Test @Config(sdk = [28, 33]) fun outputsAreTheOnesAndroidPlaysAGameOn() {
        val context = RuntimeEnvironment.getApplication()
        val audio = shadowOf(context.getSystemService(AudioManager::class.java))
        val speaker = device(3)
        val headphones = device(8)
        audio.setOutputDevices(listOf(speaker, headphones))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) assertEquals(setOf(3, 8), SurroundSound.outputs(context))
        else {
            val game = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build()
            audio.setAudioDevicesForAttributes(game, ImmutableList.of(headphones))
            assertEquals(setOf(8), SurroundSound.outputs(context))
        }
    }

    @Test @Config(sdk = [33], shadows = [NoSpatializerCallbacks::class]) fun aFailedWatchLeavesNoOtherBehind() {
        val context = RuntimeEnvironment.getApplication()
        val callbacks: Set<*> = ReflectionHelpers.getField(shadowOf(context.getSystemService(AudioManager::class.java)), "audioDeviceCallbacks")
        val surround = SurroundComponent(File(folder.root, SurroundSound.FILE_NAME), probe = { SurroundSound.STEREO }, outputs = { emptySet() }, onSpeakers = {})
        surround.attach(context)
        surround.start()
        assertEquals(1, callbacks.size)
        surround.stop()
        assertTrue(callbacks.isEmpty())
    }

    private fun device(id: Int): AudioDeviceInfo = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).build().also {
        val port = ReflectionHelpers.getField<Any>(it, "mPort")
        ReflectionHelpers.setField(ReflectionHelpers.getField<Any>(port, "mHandle"), "mId", id)
    }

    @Implements(Spatializer::class)
    class NoSpatializerCallbacks {
        @Implementation fun addOnSpatializerStateChangedListener(executor: Executor, listener: Spatializer.OnSpatializerStateChangedListener) {
            throw RuntimeException("no audio service")
        }
    }

    @Test fun aSurroundSinkIsToldItsSpeakersAndAStereoOneIsLoadedAsBefore() {
        val control = File(folder.root, SurroundSound.FILE_NAME)
        assertTrue(PulseAudioComponent.speakerArguments(null).isEmpty())
        val stereo = SurroundComponent(control, probe = { SurroundSound.STEREO }, outputs = { emptySet() }, onSpeakers = {}).apply { publish() }
        assertTrue(PulseAudioComponent.speakerArguments(stereo).isEmpty())
        val surround = SurroundComponent(control, probe = { SurroundSound.SEVEN_ONE }, outputs = { emptySet() }, onSpeakers = {}).apply { publish() }
        assertEquals(listOf("speakers=1599", "speakers_control=${control.absolutePath}"),
            PulseAudioComponent.speakerArguments(surround))
    }
}
