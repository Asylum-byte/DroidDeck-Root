package com.droiddeck.launcher.frontend

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The program a Windows shortcut (.lnk) starts. */
object ShellLink {
    class Target(val path: String, val arguments: String)

    private const val HAS_ID_LIST = 0x1
    private const val HAS_LINK_INFO = 0x2
    private const val HAS_NAME = 0x4
    private const val HAS_RELATIVE_PATH = 0x8
    private const val HAS_WORKING_DIR = 0x10
    private const val HAS_ARGUMENTS = 0x20
    private const val IS_UNICODE = 0x80
    private const val HAS_ENVIRONMENT = 0x200
    private const val ENVIRONMENT_BLOCK = 0xA0000001.toInt()

    fun parse(data: ByteArray): Target? = runCatching {
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) != 0x4C || b.getInt(4) != 0x00021401) return null
        val flags = b.getInt(20)
        var at = 0x4C
        if (flags and HAS_ID_LIST != 0) at += 2 + (b.getShort(at).toInt() and 0xFFFF)
        var path = ""
        if (flags and HAS_LINK_INFO != 0) {
            path = linkInfo(b, data, at)
            at += b.getInt(at)
        }
        val unicode = flags and IS_UNICODE != 0
        var arguments = ""
        for (flag in intArrayOf(HAS_NAME, HAS_RELATIVE_PATH, HAS_WORKING_DIR, HAS_ARGUMENTS, 0x40)) {
            if (flags and flag == 0) continue
            val length = (b.getShort(at).toInt() and 0xFFFF) * if (unicode) 2 else 1
            if (flag == HAS_ARGUMENTS) arguments = String(data, at + 2, length, if (unicode) Charsets.UTF_16LE else Charsets.ISO_8859_1)
            at += 2 + length
        }
        if (path.isEmpty() && flags and HAS_ENVIRONMENT != 0) path = environment(b, data, at)
        Target(path, arguments).takeIf { path.isNotEmpty() }
    }.getOrNull()

    private fun linkInfo(b: ByteBuffer, data: ByteArray, start: Int): String {
        val header = b.getInt(start + 4)
        if (b.getInt(start + 8) and 1 == 0) return ""
        // The Unicode forms are only there with the longer header.
        if (header >= 0x24) {
            val base = b.getInt(start + 28)
            if (base != 0) return wide(data, start + base) + wide(data, start + b.getInt(start + 32))
        }
        return narrow(data, start + b.getInt(start + 16)) + narrow(data, start + b.getInt(start + 24))
    }

    private fun environment(b: ByteBuffer, data: ByteArray, start: Int): String {
        var at = start
        while (at + 8 <= data.size) {
            val size = b.getInt(at)
            if (size < 8) return ""
            if (b.getInt(at + 4) == ENVIRONMENT_BLOCK) return wide(data, at + 8 + 260)
            at += size
        }
        return ""
    }

    private fun narrow(data: ByteArray, start: Int): String {
        var end = start
        while (data[end].toInt() != 0) end++
        return String(data, start, end - start, Charsets.ISO_8859_1)
    }

    private fun wide(data: ByteArray, start: Int): String {
        var end = start
        while (data[end].toInt() != 0 || data[end + 1].toInt() != 0) end += 2
        return String(data, start, end - start, Charsets.UTF_16LE)
    }
}
