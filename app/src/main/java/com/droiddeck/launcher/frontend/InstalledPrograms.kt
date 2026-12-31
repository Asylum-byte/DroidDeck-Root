package com.droiddeck.launcher.frontend

import android.content.Context
import android.util.Log
import java.io.File
import java.util.zip.CRC32
import org.json.JSONArray
import org.json.JSONObject

/** Finds what an installer put into a prefix, so the programs can be added to the Library. */
object InstalledPrograms {
    class Program(val name: String, val exe: File, val arguments: String)

    /** A program the player started on a Windows desktop. [before] is what the prefix held by then. */
    class Pending(val prefix: File, val before: Set<String>)

    private const val TAG = "InstalledPrograms"
    private const val FILE = "windows-program-started.json"
    private const val PUBLIC_DESKTOP = "users/Public/Desktop"
    private const val COMMON_MENU = "ProgramData/Microsoft/Windows/Start Menu"
    private const val USER = "users/steamuser"
    private val LINK_FOLDERS = listOf(PUBLIC_DESKTOP, "$USER/Desktop", COMMON_MENU, "$USER/AppData/Roaming/Microsoft/Windows/Start Menu")
    private val PROGRAM_FOLDERS = listOf("Program Files", "Program Files (x86)", "$USER/AppData/Local/Programs", "")
    private const val MENU_DEPTH = 5
    private val ENVIRONMENT = mapOf(
        "%programfiles%" to "C:\\Program Files", "%programfiles(x86)%" to "C:\\Program Files (x86)", "%systemdrive%" to "C:",
    )

    /** The prefix an installer gets when it was not started for a game: the same one each time, so an update finds the first install. */
    fun prefixId(installer: File): Long {
        val name = installer.nameWithoutExtension.lowercase().replace(Regex("[^a-z]+"), " ").trim().ifEmpty { installer.name }
        return CRC32().apply { update("installer:$name".toByteArray()) }.value or 0x80000000L
    }

    fun start(context: Context, prefix: File) {
        val seen = JSONArray()
        contents(prefix).forEach { seen.put(it) }
        File(context.filesDir, FILE).writeText(JSONObject().put("prefix", prefix.path).put("before", seen).toString())
    }

    fun waiting(context: Context): Boolean = File(context.filesDir, FILE).isFile

    fun take(context: Context): Pending? {
        val file = File(context.filesDir, FILE)
        if (!file.isFile) return null
        return try {
            val saved = JSONObject(file.readText())
            val before = saved.getJSONArray("before")
            Pending(File(saved.getString("prefix")), (0 until before.length()).mapTo(HashSet()) { before.getString(it) })
        } catch (e: Exception) {
            Log.w(TAG, "the started program is not known any more", e)
            null
        } finally {
            file.delete()
        }
    }

    private fun drive(prefix: File) = File(prefix, "drive_c")

    private fun links(prefix: File): List<File> = LINK_FOLDERS.flatMap { folder ->
        File(drive(prefix), folder).walkTopDown().maxDepth(MENU_DEPTH).filter { it.isFile && it.extension.equals("lnk", ignoreCase = true) }.toList()
    }

    private fun folders(prefix: File): List<File> =
        PROGRAM_FOLDERS.flatMap { File(drive(prefix), it).listFiles().orEmpty().filter(File::isDirectory) }

    private fun contents(prefix: File): List<String> = (links(prefix) + folders(prefix)).map { it.path }

    /** What came since [Pending.before]: from its shortcuts, or from its folders when the installer made none. */
    fun found(pending: Pending, host: (guest: String) -> File?): List<Program> {
        val linked = links(pending.prefix).filter { it.path !in pending.before }.mapNotNull { program(pending.prefix, it, host) }
        if (linked.isNotEmpty()) return onePerFolder(linked)
        return folders(pending.prefix).filter { it.path !in pending.before && it.name.lowercase() !in SYSTEM_FOLDERS }
            .mapNotNull { folder ->
                GameExePicker.rank(folder) { !AddedGames.skipExe(it.name) }.exes.firstOrNull()?.let { Program(folder.name, it, "") }
            }
    }

    /** The Library holds one entry for a folder. The program with a desktop shortcut comes first in [programs]. */
    private fun onePerFolder(programs: List<Program>): List<Program> {
        val kept = ArrayList<Program>()
        for (program in programs) {
            val folder = program.exe.parentFile?.path ?: continue
            if (kept.none { inside(folder, it.exe.parentFile!!.path) || inside(it.exe.parentFile!!.path, folder) }) kept += program
        }
        return kept
    }

    internal fun inside(path: String, folder: String) = path == folder || path.startsWith(folder.trimEnd('/') + "/")

    /** What Windows and Proton put there themselves. Proton has a stand-in for Steam. */
    private val SYSTEM_FOLDERS = setOf(
        "windows", "users", "programdata", "program files", "program files (x86)", "common files", "internet explorer",
        "windows media player", "windows nt", "openxr", "vrclient", "steam",
    )

    private fun program(prefix: File, link: File, host: (String) -> File?): Program? {
        val target = runCatching { ShellLink.parse(link.readBytes()) }.getOrNull() ?: return null
        val exe = file(prefix, target.path, host) ?: return null
        val name = link.nameWithoutExtension
        return when {
            !exe.extension.equals("exe", ignoreCase = true) || AddedGames.skipExe(exe.name) -> null
            name.contains("uninstall", ignoreCase = true) -> null
            exe.path.startsWith(File(drive(prefix), "windows").path + "/") -> null
            else -> Program(name, exe, target.arguments.trim().takeIf { it.none { c -> c.isISOControl() } }.orEmpty())
        }
    }

    /** The file behind a Windows path. Windows ignores case in it, Linux does not. A drive is a link to a path of the
     *  session, which [host] finds. */
    internal fun file(prefix: File, path: String, host: (String) -> File?): File? {
        var windows = path.trim().trim('"')
        for ((name, value) in ENVIRONMENT) if (windows.startsWith(name, ignoreCase = true)) windows = value + windows.substring(name.length)
        if (windows.length < 4 || windows[1] != ':') return null
        val letter = windows[0].lowercaseChar()
        var at = drive(prefix)
        if (letter != 'c') {
            val link = File(prefix, "dosdevices/$letter:").toPath()
            at = runCatching { java.nio.file.Files.readSymbolicLink(link).toString() }.getOrNull()?.let(host) ?: return null
        }
        for (part in windows.substring(2).split('\\', '/').filter { it.isNotEmpty() }) {
            if (part == "..") return null
            at = File(at, part).takeIf { it.exists() }
                ?: at.listFiles()?.firstOrNull { it.name.equals(part, ignoreCase = true) } ?: return null
        }
        return at.takeIf { it.isFile }
    }

    /** Launch options that keep a program in the prefix it was installed in, however it is started. */
    fun launchOptions(guestCompatdata: String, arguments: String): String =
        "STEAM_COMPAT_DATA_PATH=\"$guestCompatdata\" %command%" + if (arguments.isEmpty()) "" else " $arguments"
}
