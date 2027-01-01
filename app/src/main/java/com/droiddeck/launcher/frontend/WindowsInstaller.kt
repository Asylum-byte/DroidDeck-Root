package com.droiddeck.launcher.frontend

import java.io.File
import java.io.RandomAccessFile

/** Tells an installer from a program that can be played as it is. */
object WindowsInstaller {
    val EXTENSIONS = listOf("exe", "msi", "bat", "cmd")
    private val NAME = Regex("(?i)(^|[^a-z])(setup|install|installer)([^a-z]|$)|(setup|installer)$")
    private const val HEAD = 1 shl 20

    /** What the common installer builders leave in the program they make. */
    private val MARKS = listOf("Inno Setup", "Nullsoft.NSIS", "NullsoftInst", "InstallShield", ".wixburn", "7-Zip Installer")
        .map { it.toByteArray(Charsets.US_ASCII) }

    fun runs(file: File): Boolean = file.extension.lowercase() in EXTENSIONS

    fun looksLike(file: File): Boolean = when (file.extension.lowercase()) {
        "msi" -> true
        "exe" -> NAME.containsMatchIn(file.nameWithoutExtension) || marked(file)
        else -> false
    }

    private fun marked(file: File): Boolean = runCatching {
        RandomAccessFile(file, "r").use { source ->
            val head = ByteArray(minOf(source.length(), HEAD.toLong()).toInt())
            source.readFully(head)
            MARKS.any { find(head, it) }
        }
    }.getOrDefault(false)

    private fun find(data: ByteArray, mark: ByteArray): Boolean {
        for (at in 0..data.size - mark.size) {
            var i = 0
            while (i < mark.size && data[at + i] == mark[i]) i++
            if (i == mark.size) return true
        }
        return false
    }
}
