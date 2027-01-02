package com.droiddeck.launcher.session

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFileAttributeView

internal object SteamDeckIdentityFiles {
    @Synchronized
    fun binds(dir: File, arch: String?, room: Int): List<String> {
        if (room < 2) return emptyList()
        val properties = when (arch) {
            "arm64" -> mapOf(
                "/proc/device-tree/compatible" to "Valve\u0000",
                "/proc/device-tree/model" to "Jupiter\u0000",
            )
            "x86_64" -> mapOf(
                "/sys/devices/virtual/dmi/id/sys_vendor" to "Valve\n",
                "/sys/devices/virtual/dmi/id/product_name" to "Jupiter\n",
            )
            else -> return emptyList()
        }

        // Saved processes can reopen these same paths after a later session or app restart.
        Files.createDirectories(dir.toPath())
        if (!Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) throw IOException("Invalid Steam Deck identity directory")
        return properties.map { (guest, value) ->
            val file = File(dir, guest.substringAfterLast('/'))
            stage(file, value.toByteArray())
            "${file.path}:$guest"
        }
    }

    private fun readOnly(file: File): Boolean {
        val posix = Files.getFileAttributeView(file.toPath(), PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
        return posix?.readAttributes()?.permissions()?.none { it.name.endsWith("_WRITE") } ?: !file.canWrite()
    }

    private fun stage(file: File, value: ByteArray) {
        val target = file.toPath()
        if (Files.exists(target, NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(target, NOFOLLOW_LINKS)) {
                throw IOException("Invalid Steam Deck identity property: ${file.name}")
            }
            if (readOnly(file) && file.length() == value.size.toLong() &&
                Files.readAllBytes(target).contentEquals(value)) return
        }

        val temp = Files.createTempFile(file.parentFile!!.toPath(), "deck", null)
        try {
            Files.write(temp, value)
            if (!temp.toFile().setReadOnly()) throw IOException("Cannot protect Steam Deck identity")
            Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            if (Files.exists(temp, NOFOLLOW_LINKS)) {
                temp.toFile().setWritable(true)
                Files.deleteIfExists(temp)
            }
        }
    }
}
