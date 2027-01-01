package com.droiddeck.launcher.session

import android.content.Context
import com.droiddeck.launcher.core.GameEnvironment
import com.droiddeck.launcher.frontend.AddedGames
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.frontend.SteamShortcuts
import com.droiddeck.launcher.stores.epic.EpicClient
import kotlin.math.roundToInt

object NoSteamLaunch {
    const val PROTON_RUN = "/usr/local/bin/droiddeck-proton-run"
    const val EPIC = "/usr/local/bin/droiddeck-epic"
    const val BATTLENET = com.droiddeck.launcher.runtime.BattleNet.PROGRAM

    class Command(val program: String, val args: List<String>, val name: String)

    fun hasWindowsDesktop(game: Library.SteamGame): Boolean =
        game.library != Library.EPIC_LAUNCHER &&
            (game.library != Library.STEAM_SHORTCUT || game.shortcutDirect) &&
            game.protonPrefix?.isDirectory == true

    /** [battleNetDir] is the guest folder of a Battle.net game: those share Battle.net's prefix, and [command] names none. */
    fun windowsDesktop(
        command: Command, wallpaper: String? = null, battleNetDir: String? = null,
        places: List<WindowsPlaces.Place> = emptyList(), run: String? = null,
    ): Command? {
        val where = when (command.program) {
            PROTON_RUN -> command.args
            BATTLENET -> listOf("--prefix", com.droiddeck.launcher.runtime.BattleNet.APP_ID.toString()) +
                (battleNetDir?.let { listOf("--dir", it) } ?: emptyList())
            else -> return null
        }
        return Command(PROTON_RUN, desktop(wallpaper, places, run) + where, command.name)
    }

    /** A Windows desktop in a prefix of its own, for an installer that belongs to no game. */
    fun installerDesktop(prefix: Long, name: String, wallpaper: String?, places: List<WindowsPlaces.Place>, run: String): Command =
        Command(PROTON_RUN, desktop(wallpaper, places, run) + listOf("--prefix", prefix.toString()), name)

    private fun desktop(wallpaper: String?, places: List<WindowsPlaces.Place>, run: String?): List<String> =
        listOf("--windows-desktop") + (wallpaper?.let { listOf("--wallpaper", it) } ?: emptyList()) +
            WindowsPlaces.arguments(places) + (run?.let { listOf("--run", it) } ?: emptyList())

    fun isWindowsDesktop(program: String?, args: List<String>): Boolean = program == PROTON_RUN && "--windows-desktop" in args

    /** Windows draws small. On a handheld its text and buttons need this few lines; installers expect the width. */
    fun desktopSize(screen: Pair<Int, Int>): Pair<Int, Int> {
        val scale = maxOf(800.0 / screen.first, 600.0 / screen.second)
        if (scale >= 1) return screen
        return (screen.first * scale / 2).roundToInt() * 2 to (screen.second * scale / 2).roundToInt() * 2
    }

    fun running(mode: String, program: String?): Boolean =
        mode == SessionService.MODE_RUN && program in setOf(PROTON_RUN, EPIC, BATTLENET)

    fun windowsGames(mode: String, program: String?): Boolean =
        mode == SessionService.MODE_STEAM || mode == SessionService.MODE_DESKTOP || running(mode, program)

    fun scope(game: Library.SteamGame): String? = when {
        game.library == Library.EPIC_LAUNCHER -> EpicClient.shortcutAppId.toString()
        game.library == Library.BATTLENET_LAUNCHER -> com.droiddeck.launcher.runtime.BattleNet.APP_ID.toString()
        game.library == Library.STEAM_SHORTCUT -> game.profileKey.takeIf { game.shortcutDirect }
        game.library == Library.ADDED || game.appId > 0 -> game.profileKey
        else -> null
    }?.takeIf { it.isNotEmpty() && GameEnvironment.validScope(it) }

    fun enabled(config: GameEnvironment.Config, game: Library.SteamGame): Boolean =
        scope(game)?.let { GameEnvironment.gameNoSteam(config, it) } == true

    fun enabled(context: Context, game: Library.SteamGame): Boolean =
        scope(game) != null && game.gameFiles?.let { com.droiddeck.launcher.stores.StoreGameSidecar.read(it)?.isMac } != true &&
            runCatching { enabled(GameEnvironmentStore.read(context), game) }.getOrDefault(false)

    fun enabled(context: Context, appId: Long): Boolean = runCatching {
        GameEnvironment.gameNoSteam(GameEnvironmentStore.read(context), (appId and 0xFFFFFFFFL).toString())
    }.getOrDefault(false)

    fun scopeOf(program: String?, args: List<String>, battleNetTitle: (String) -> String? = { null }): String? = when (program) {
        EPIC -> EpicClient.shortcutAppId.toString()
        BATTLENET -> args.getOrNull(args.indexOf("launch") + 1)?.takeIf { args.contains("launch") }?.let(battleNetTitle)
            ?: com.droiddeck.launcher.runtime.BattleNet.APP_ID.toString()
        PROTON_RUN -> protonId(args)
        else -> null
    }?.takeIf { it.isNotEmpty() && GameEnvironment.validScope(it) }

    private fun protonId(args: List<String>): String? = option(args, "--app") ?: option(args, "--prefix")

    fun battleNetTitleScope(context: Context, code: String): String? =
        AddedGames.scan(context).firstOrNull { game ->
            game.source == com.droiddeck.launcher.stores.Store.BATTLENET.id &&
                game.storeId?.let(com.droiddeck.launcher.runtime.BattleNet::title)?.code == code
        }?.let { settingsId(it).toString() }

    fun resolution(config: GameEnvironment.Config, scope: String?, output: Pair<Int, Int>): Pair<Int, Int>? {
        val choice = scope?.let { GameEnvironment.gameResolution(config, it) } ?: return null
        return com.droiddeck.launcher.core.GameResolution.resolve(choice, output)
    }

    fun needsAddedGame(game: Library.SteamGame): Boolean = game.library == Library.ADDED && !viaBattleNet(game)

    private fun viaBattleNet(game: Library.SteamGame): Boolean =
        game.library == Library.ADDED && game.source == com.droiddeck.launcher.stores.Store.BATTLENET.id

    fun command(game: Library.SteamGame, added: AddedGames.Game?, shortcut: SteamShortcuts.Resolved? = null): Command? = when {
        game.library == Library.EPIC_LAUNCHER -> Command(EPIC, listOf("run"), game.name)
        game.library == Library.BATTLENET_LAUNCHER -> Command(BATTLENET, listOf("open"), game.name)
        viaBattleNet(game) ->
            game.storeId?.let(com.droiddeck.launcher.runtime.BattleNet::title)?.let { Command(BATTLENET, listOf("launch", it.code), game.name) }
        game.library == Library.STEAM_SHORTCUT -> shortcut?.takeIf { it.direct }?.let(::shortcutCommand)
        game.library == Library.ADDED -> added?.takeUnless { it.linux || it.mac }?.let { a -> a.steamAppId?.let { Command(PROTON_RUN, listOf("--app", it.toString()), a.name) } ?: addedCommand(a) }
        game.appId > 0 -> Command(PROTON_RUN, listOf("--app", game.appId.toString()), game.name)
        else -> null
    }

    // No --options: droiddeck-proton-run reads the shortcut's current launch options from shortcuts.vdf.
    fun shortcutCommand(s: SteamShortcuts.Resolved): Command? {
        val exe = s.guestExe ?: return null
        val dir = s.guestDir ?: return null
        return Command(PROTON_RUN, listOf("--app", s.entry.id.toString(), "--dir", dir, "--", exe), s.entry.name)
    }

    fun addedCommand(game: AddedGames.Game): Command = Command(
        PROTON_RUN,
        listOf("--app", (game.appId and 0xFFFFFFFFL).toString(), "--dir", game.guestDir) +
            (if (game.launchOptions.isEmpty()) emptyList() else listOf("--options", game.launchOptions)) +
            listOf("--", game.guestExe),
        game.name,
    )

    fun settingsId(game: AddedGames.Game): Long = (game.steamAppId?.toLong() ?: game.appId) and 0xFFFFFFFFL

    fun addedGame(context: Context, game: Library.SteamGame): AddedGames.Game? {
        val id = game.appId.toLong() and 0xFFFFFFFFL
        val one = game.gameFiles?.let { AddedGames.single(context, it.path, reuse = true) }
        return one?.takeIf { settingsId(it) == id } ?: AddedGames.scan(context).firstOrNull { settingsId(it) == id }
    }

    private fun option(args: List<String>, name: String): String? {
        val at = args.indexOf(name)
        return if (at >= 0) args.getOrNull(at + 1) else null
    }

    fun addedGame(context: Context, args: List<String>): AddedGames.Game? {
        val id = option(args, "--app")?.toLongOrNull() ?: return null
        return AddedGames.scan(context).firstOrNull { settingsId(it) == id }
    }

    /** The added game the session is playing. With the Steam client, the one in front comes before the one the app
     *  asked for: Steam's own library can start games too. */
    fun currentGame(context: Context, mode: String, gameId: String?, args: List<String>, focused: Long = 0): AddedGames.Game? {
        if (mode != SessionService.MODE_STEAM) return addedGame(context, args)
        if (gameId.isNullOrEmpty() && focused <= 0) return null
        val games = AddedGames.scan(context)
        return games.firstOrNull { focused > 0 && settingsId(it) == focused }
            ?: games.firstOrNull { java.lang.Long.toUnsignedString(it.gameId) == gameId }
    }

    private const val STEAM_UI = 769L

    class Attach(val appId: Long, val dir: String?)

    fun attach(program: String?, args: List<String>): Attach? {
        if (program != PROTON_RUN) return null
        val id = option(args, "--app")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return Attach(id, option(args, "--dir")?.takeIf { it.isNotEmpty() })
    }

    /** The app id of the game in front, or of the one the app asked for while Steam's own windows are in front. */
    fun appInFront(gameId: String?, args: List<String>, focused: Long): Long? =
        focused.takeIf { it > 0 && it != STEAM_UI }
            ?: option(args, "--app")?.toLongOrNull()?.takeIf { it > 0 }
            ?: gameId?.toULongOrNull()?.takeIf { it in 1uL..UInt.MAX_VALUE.toULong() }?.toLong()

    fun nameFor(program: String?, args: List<String>): String? = when (program) {
        EPIC -> Library.EPIC_LAUNCHER_NAME
        BATTLENET -> args.getOrNull(args.indexOf("launch") + 1)?.takeIf { args.contains("launch") }?.let { names[it] } ?: com.droiddeck.launcher.stores.Store.BATTLENET.label
        PROTON_RUN -> protonId(args)?.let { names[it] }
        else -> null
    }

    val names = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun remember(command: Command) {
        if (command.program == PROTON_RUN) protonId(command.args)?.let { names[it] = command.name }
        if (command.program == BATTLENET) command.args.getOrNull(command.args.indexOf("launch") + 1)?.takeIf { command.args.contains("launch") }?.let { names[it] = command.name }
    }
}
