package com.droiddeck.launcher.storage

import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import com.droiddeck.launcher.R
import com.droiddeck.launcher.session.CardCaches
import com.droiddeck.launcher.session.CardPrograms
import com.droiddeck.launcher.session.ProtonOnCard
import com.droiddeck.launcher.session.UsbLink
import java.io.File

/** An SD card or a USB drive. [sizes] is what DroidDeck keeps on it, or null until that was measured once. */
data class CardVolume(
    val name: String, val root: File, val appFolder: File, val total: Long, val free: Long,
    val sizes: Map<Bucket, Long>? = null, val at: Long = 0L,
) {
    val droiddeck: Long get() = sizes?.values?.sum() ?: 0L
    val used: Long get() = total - free
}

internal object CardVolumes {
    private const val APP_DATA = "/Android/data/"

    /** The cards and drives that are in now, without what is on them. */
    fun list(context: Context): List<CardVolume> {
        val storage = context.getSystemService(StorageManager::class.java)
        val primary = context.getExternalFilesDir(null)?.absolutePath
        return context.getExternalFilesDirs(null).orEmpty().filterNotNull().mapNotNull { dir ->
            val path = dir.absolutePath
            if (path == primary || path.startsWith("/storage/emulated/") || APP_DATA !in path) return@mapNotNull null
            runCatching {
                if (Environment.getExternalStorageState(dir) != Environment.MEDIA_MOUNTED) return@runCatching null
                val name = storage?.getStorageVolume(dir)?.getDescription(context)?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.equals("android", ignoreCase = true) } ?: context.getString(R.string.fm_drive_sd)
                val stat = StatFs(path)
                CardVolume(name, File(path.substringBefore(APP_DATA)), dir, stat.totalBytes, stat.availableBytes)
            }.getOrNull()
        }
    }

    /** What the card switches moved to [card], or null when it could not be read. Slow: it walks the card. */
    fun moved(card: CardVolume, measure: (File) -> Long? = { StorageScan.measureFolder(it) }): Map<Bucket, Long>? {
        val sizes = HashMap<Bucket, Long>()
        fun add(bucket: Bucket, folder: File): Boolean {
            if (!folder.exists()) return true
            sizes[bucket] = (sizes[bucket] ?: 0L) + (if (folder.isFile) folder.length() else measure(folder) ?: return false)
            return true
        }
        if (!add(Bucket.TOOLS, File(card.appFolder, ProtonOnCard.FOLDER))) return null
        if (!add(Bucket.SYSTEM, File(card.appFolder, CardPrograms.FOLDER))) return null
        val caches = File(card.appFolder, CardCaches.FOLDER)
        val folders = caches.listFiles() ?: return if (caches.exists()) null else sizes
        return sizes.takeIf { folders.all { add(CardCaches.bucket(it.name), it) } }
    }

    private fun CardVolume.holds(folder: File?) = folder != null && File(UsbLink.storagePath(folder.invariantSeparatorsPath)).startsWith(root)

    fun holds(card: CardVolume, game: GameUsage) = card.holds(game.gameDir) || card.holds(game.workshopDir)

    /** Whether the size of every game on [card] is known: one that is not would show as files of someone else. */
    fun measured(card: CardVolume, report: StorageReport, storeBytes: (StoreGameUsage) -> Long): Boolean =
        report.games.none { card.holds(it.gameDir) && it.game < 0 || card.holds(it.workshopDir) && it.workshop < 0 } &&
            report.storeGames.none { card.holds(it.game.folder) && storeBytes(it) < 0 }

    /** [moved] with the games, and with Steam's tools, that [report] has on [card]. [storeBytes] is below 0 while unknown. */
    fun sizes(card: CardVolume, report: StorageReport, moved: Map<Bucket, Long>, storeBytes: (StoreGameUsage) -> Long): Map<Bucket, Long> {
        fun here(folder: File?) = card.holds(folder)
        val own = mapOf(
            Bucket.GAMES to report.games.filter { here(it.gameDir) }.sumOf { it.game.coerceAtLeast(0) },
            Bucket.GAME_DATA to report.games.filter { here(it.workshopDir) }.sumOf { it.workshop.coerceAtLeast(0) },
            Bucket.STORES to report.storeGames.filter { here(it.game.folder) }.sumOf { storeBytes(it).coerceAtLeast(0) },
            Bucket.TOOLS to report.tools.filter { t -> t.dirs.isNotEmpty() && t.dirs.all(::here) }.sumOf { it.bytes },
        )
        return Bucket.entries.associateWith { (own[it] ?: 0L) + (moved[it] ?: 0L) }.filterValues { it > 0 }
    }
}
