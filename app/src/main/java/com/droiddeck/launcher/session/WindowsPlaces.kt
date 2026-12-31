package com.droiddeck.launcher.session

import android.content.Context
import android.os.Environment
import com.droiddeck.launcher.files.StorageRoots
import com.droiddeck.launcher.frontend.AddedGames
import com.droiddeck.launcher.runtime.LinuxRuntime
import java.io.File

/** The phone's own folders, as a Windows desktop's drives. The names are the ones droiddeck-proton-run accepts. */
object WindowsPlaces {
    private const val DOWNLOADS = "Downloads"
    private const val INTERNAL = "Internal storage"
    private const val CARD = "SD card"
    private const val USB = "USB storage"
    private const val SHARED_GUEST = "/root/Storage"

    class Place(val name: String, val host: File, val guest: String)

    fun list(context: Context): List<Place> {
        val shared = LinuxRuntime.sharedStorage(context)
        val internal = if (shared == null) emptyList() else listOf(
            Place(DOWNLOADS, File(shared, Environment.DIRECTORY_DOWNLOADS), "$SHARED_GUEST/${Environment.DIRECTORY_DOWNLOADS}"),
            Place(INTERNAL, shared, SHARED_GUEST),
        )
        return internal + removable(context)
    }

    /** Cards and USB drives keep their own path in the session. */
    fun removable(context: Context): List<Place> = StorageRoots.list(context)
        .filter { it.removable && it.readable }
        .map { Place(if (it.label.contains("usb", ignoreCase = true)) USB else CARD, it.dir, it.dir.path) }
        .distinctBy { it.name }

    fun arguments(places: List<Place>): List<String> = places.flatMap { listOf("--storage", "${it.name}=${it.guest}") }

    /** Where the session finds [file], which may be on a card that holds no games. */
    fun guestPath(context: Context, file: File, places: List<Place> = list(context)): String? =
        inside(file, places) ?: AddedGames.guestPath(context, file)

    fun hostPath(context: Context, guest: String): File? =
        if (guest.startsWith("/storage/")) File(guest) else AddedGames.hostPath(context, guest)

    internal fun inside(file: File, places: List<Place>): String? = places
        .filter { file.path.startsWith(it.host.path.trimEnd('/') + "/") }
        .maxByOrNull { it.host.path.length }
        ?.let { it.guest + file.path.substring(it.host.path.trimEnd('/').length) }
}
