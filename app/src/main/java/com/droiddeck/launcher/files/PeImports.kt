package com.droiddeck.launcher.files

import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale

/** The DLLs a Windows program's import table names: what Windows loads before the program runs. */
object PeImports {
    private const val MAX_IMPORTS = 512
    private const val MAX_NAME = 128

    /** Lower-case names, or an empty set when [file] is not a Windows program or can't be read. */
    fun of(file: File): Set<String> = runCatching { RandomAccessFile(file, "r").use(::parse) }.getOrDefault(emptySet())

    private fun parse(raf: RandomAccessFile): Set<String> {
        val dos = raf.at(0, 0x40)
        if (u16(dos, 0) != 0x5A4D) return emptySet()
        val pe = u32(dos, 0x3C)
        val coff = raf.at(pe, 24)
        if (u32(coff, 0) != 0x4550L) return emptySet()
        val optional = raf.at(pe + 24, u16(coff, 20))
        val directories = if (u16(optional, 0) == 0x20B) 112 else 96
        if (directories + 16 > optional.size) return emptySet()
        val sections = raf.at(pe + 24 + optional.size, u16(coff, 6).coerceAtMost(96) * 40)

        fun offset(rva: Long): Long? = (sections.indices step 40).firstNotNullOfOrNull { s ->
            val start = u32(sections, s + 12)
            (u32(sections, s + 20) + rva - start).takeIf { rva >= start && rva < start + u32(sections, s + 16) }
        }

        var entry = u32(optional, directories + 8).takeIf { it != 0L }?.let(::offset) ?: return emptySet()
        val names = LinkedHashSet<String>()
        repeat(MAX_IMPORTS) {
            val name = u32(raf.at(entry, 20), 12)
            if (name == 0L) return names
            offset(name)?.let { raf.text(it) }?.takeIf { it.isNotEmpty() }?.let { names += it.lowercase(Locale.US) }
            entry += 20
        }
        return names
    }

    private fun RandomAccessFile.at(offset: Long, size: Int): ByteArray {
        if (offset < 0 || offset + size > length()) throw EOFException()
        seek(offset)
        return ByteArray(size).also { readFully(it) }
    }

    private fun RandomAccessFile.text(offset: Long): String {
        val bytes = at(offset, minOf(MAX_NAME.toLong(), length() - offset).toInt())
        return String(bytes, 0, bytes.indexOf(0).let { if (it < 0) bytes.size else it }, Charsets.US_ASCII)
    }

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, o: Int) = u16(b, o).toLong() or (u16(b, o + 2).toLong() shl 16)
}
