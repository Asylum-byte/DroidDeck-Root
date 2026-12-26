package com.droiddeck.launcher.session

import android.content.res.Resources
import android.os.Build

object SplitScreen {
    // Older versions only honour FLAG_ACTIVITY_LAUNCH_ADJACENT once the task is already in split screen.
    private const val OPENS_FROM_FULLSCREEN = 32

    fun available(sdk: Int, supported: Boolean, gameElsewhere: Boolean): Boolean =
        sdk >= OPENS_FROM_FULLSCREEN && supported && !gameElsewhere

    fun available(gameElsewhere: Boolean): Boolean = available(Build.VERSION.SDK_INT, supportedBySystem(), gameElsewhere)

    // Android reports picture in picture as multi-window too.
    fun active(multiWindow: Boolean, pictureInPicture: Boolean): Boolean = multiWindow && !pictureInPicture

    fun focusWentBeside(splitScreen: Boolean, otherDisplay: Boolean): Boolean = splitScreen && !otherDisplay

    private fun supportedBySystem(): Boolean =
        listOf("config_supportsMultiWindow", "config_supportsSplitScreenMultiWindow").all(::systemFlag)

    private fun systemFlag(name: String): Boolean = runCatching {
        val system = Resources.getSystem()
        val id = system.getIdentifier(name, "bool", "android")
        id == 0 || system.getBoolean(id)
    }.getOrDefault(true)
}
