package com.droiddeck.launcher.session

import android.content.Context

/**
 * Root fork: the switch between "DroidDeck Original" (the app as upstream ships it) and "DroidDeck Modded" (the
 * fork's own features, each with its own setting). Every place where the fork changes what upstream does asks
 * [active] first. A session keeps the mode it started with, so a change never leaves half of the features on.
 */
object ForkMode {
    @Volatile private var session: Boolean? = null

    /** What the switch says; the next session starts with it. */
    fun chosen(context: Context): Boolean = SessionPrefs.forkModded(context)

    /** Whether the fork's features may act now. */
    @JvmStatic
    fun active(context: Context): Boolean = session ?: chosen(context)

    fun sessionStarted(context: Context) { session = chosen(context) }

    fun sessionEnded() { session = null }

    /**
     * Turning it on with every governor and limiter of the fork still off switches on those that need no value of
     * the user's; once one of them is set, the settings stay as they are.
     */
    fun choose(context: Context, modded: Boolean) {
        val before = chosen(context)
        SessionPrefs.setForkModded(context, modded)
        if (!modded || before) return
        val untouched = !SessionPrefs.rootQuietBackground(context) && !SessionPrefs.rootSteamThrottle(context) &&
            !SessionPrefs.rootSoftThrottle(context) && SessionPrefs.rootWattTargetTenths(context) == 0
        if (!untouched) return
        SessionPrefs.setRootQuietBackground(context, true)
        SessionPrefs.setRootSteamThrottle(context, true)
        SessionPrefs.setRootSoftThrottle(context, true)
    }
}
