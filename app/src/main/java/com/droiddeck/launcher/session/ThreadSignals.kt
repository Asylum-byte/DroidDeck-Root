package com.droiddeck.launcher.session

internal object ThreadSignals {
    init {
        System.loadLibrary("sdnative")
    }

    fun prepare() {}

    @JvmStatic external fun tgkill(tgid: Int, tid: Int, signal: Int): Int

    @JvmStatic external fun ignoreSignal(signal: Int): Int

    @JvmStatic external fun getAffinity(pid: Int): ByteArray?

    @JvmStatic external fun setAffinity(tid: Int, mask: ByteArray): Int

    /** Sends a waiting worker (libddworker.so) at socket [to] the bytes of a [launch] and the [fds] it names. 0, or the errno. */
    @JvmStatic external fun sendLaunch(to: Int, launch: ByteArray, fds: IntArray): Int
}
