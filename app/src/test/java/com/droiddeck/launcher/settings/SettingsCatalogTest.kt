package com.droiddeck.launcher.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Reads the app's own source, so that a new setting has to be put in [SettingsCatalog] or in one of the lists here
 * before it ships.
 */
class SettingsCatalogTest {
    private val sources = File("src/main/java/com/droiddeck/launcher").walk().filter { it.extension == "kt" || it.extension == "java" }
        .associate { it.name to it.readText() }

    private val access = Regex("""[.\s](?:get|put)(Boolean|Int|Long|Float|String|StringSet)\(\s*("[^"]*"|[A-Z][A-Z_0-9]+)\s*[,)]""")
    private val constant = Regex("""const val (\w+) = "([^"]*)"""")
    private val template = Regex("""\$\{[^}]*\}|\$\w+""")

    /** The literal keys a file reads or writes with their stored types, `$id` and the like as `*`. */
    private fun keys(file: String): Set<Pair<String, String>> {
        val text = sources.getValue(file)
        val constants = constant.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
        return access.findAll(text).mapNotNull { match ->
            val name = match.groupValues[2]
            val key = if (name.startsWith("\"")) name.trim('"') else constants[name] ?: return@mapNotNull null
            key.replace(template, "*") to match.groupValues[1]
        }.toSet()
    }

    private fun type(stored: String) = when (stored) {
        "Boolean" -> SettingType.FLAG
        "Int" -> SettingType.INT
        "Float" -> SettingType.FLOAT
        "String" -> SettingType.TEXT
        "StringSet" -> SettingType.LIST
        else -> null
    }

    private fun check(group: String, files: List<String>, local: Set<String>) {
        val rules = requireNotNull(SettingsCatalog.group(group))
        val found = files.flatMap(::keys).toSet()
        val undecided = found.map { it.first }.filter { it !in local && rules.rule(it.replace("*", "1")) == null }.toSortedSet()
        assertTrue("$group: put these in SettingsCatalog, or in this test when they belong to the device: $undecided", undecided.isEmpty())
        val both = found.map { it.first }.filter { it in local && rules.rule(it.replace("*", "1")) != null }.toSortedSet()
        assertTrue("$group: exported and left out: $both", both.isEmpty())
        for ((key, stored) in found) {
            val rule = rules.rule(key.replace("*", "1")) ?: continue
            assertEquals("$group/$key", type(stored), rule.type)
        }
    }

    @Test fun everySessionSettingIsDecided() = check("session", listOf("SessionPrefs.kt", "BuildWatermarkSetting.kt", "OfflineMode.kt"), LOCAL_SESSION)

    /** `id`, `gmax`, `index` and the like are fields inside a stored JSON value, not keys. */
    @Test fun everySettingOfTheSmallerGroupsIsDecided() {
        check("appearance", listOf("AppUiPrefs.kt"), emptySet())
        check("controller", listOf("ControllerPrefs.kt"), emptySet())
        check("steamTouch", listOf("SteamTouchControls.kt"), setOf("copiedLayout"))
        check("glasses", listOf("Glasses.kt"), setOf("permissionDenied", "sbsFailed"))
        check("soundtracks", listOf("SoundtrackSettings.kt"), setOf("resumeRoot", "resumeId", "resumePosition"))
        check("apps", listOf("HomeFolders.kt", "HomeHidden.kt", "HomeIcons.kt", "HomeLibrary.kt", "IconPack.kt", "AndroidAppsPage.kt"), setOf("icon_overrides", "id", "name"))
        check("power", listOf("PowerConfig.kt"), setOf("learn.*.*.*", "foreign.choice", "snapshot", "batt", "gmax", "gmin", "perf"))
        check("files", listOf("ExplorerState.kt"), setOf("lastFilePickerDir", "index"))
    }

    @Test fun everyPreferenceFileIsDecided() {
        val literal = Regex("""getSharedPreferences\(\s*"([^"]+)"""")
        val named = Regex("""getSharedPreferences\(\s*(?:\w+\.)*([A-Z][A-Z_]+)\b""")
        val javaConstant = Regex("""String (\w+) = "([^"]*)"""")
        val found = sources.values.flatMap { text ->
            val constants = (constant.findAll(text) + javaConstant.findAll(text)).associate { it.groupValues[1] to it.groupValues[2] }
            literal.findAll(text).map { it.groupValues[1] } + named.findAll(text).mapNotNull { constants[it.groupValues[1]] }
        }.toSortedSet()
        assertTrue("the source scan found too little: $found", found.size > 50)
        val undecided = found - SettingsCatalog.groups.map { it.prefs }.toSet() - LOCAL_FILES
        assertTrue("put these in SettingsCatalog, or in this test when they belong to the device: $undecided", undecided.isEmpty())
    }

    @Test fun nothingPrivateIsListed() {
        val names = SettingsCatalog.groups.flatMap { group -> group.rules.map { "${group.prefs}/${it.pattern}" } }
        val private = Regex("token|password|secret|credential|account|root\\.allowed|commands|proxy", RegexOption.IGNORE_CASE)
        assertEquals(emptyList<String>(), names.filter { private.containsMatchIn(it) })
        assertTrue(SettingsCatalog.groups.none { it.prefs in LOCAL_FILES })
    }

    private companion object {
        /** Kept in the session file, but not taken along. */
        val LOCAL_SESSION = (
            // Folders, games and what is stored where
            "addedAdopted:*:* addedAdopted:Exe:* addedAppId:* addedArt:*:* addedExe:* addedExeSeen:* addedGamesDir addedGamesDirs " +
                "addedLaunch:* addedName:* addedStartIn:* addedTrainers:* removedAddedGames gamesFoldersMigrated romsDir gameFolderBinds " +
                "gameStorage gameStorageLabel defaultStorage defaultStorageFolder defaultStorageFolderLabel storesInstallTarget storeFolder:* " +
                "battleNetFolder:* battleNetNoSteamSet steamLibraries steamLibraryNextId protonOnCard cacheOnCard.* " +
                // Installed packages and programs
                "gpuDriverMode androidDriver linuxDriver linuxDriver.steam linuxDriver.desktop gpuAutoInstalled refusedBundledDriver " +
                "meteredDriverAnswer hostVulkanApi venus vkBridge vkBridgeSafe bridgeFellBack bridgeFallbackReason bridgeNoFrame bridgeProtonDxvk " +
                "maliFallbackByAuto steamGpuCompositing componentTakeOver.* componentTakeOver.fex fexMode fexPair fexMixLinux fexMixWindows fexChoiceAt " +
                "steamClientArch bootMovie bootMovieApplyNext bootMovieCustomName bootMovieSteamSeen bootMovieShuffleSeen:* " +
                // Permissions, access and accounts
                "mic micAsked bluetoothAsked wifiDiscovery wifiDiscoveryAsked mountSharedStorage agentTab " +
                "steam_offline steam_offline_mode steam_offline_auto steam_offline_by_network " +
                // Needs Wireless debugging or the device's own kernel
                "clearCachedApps backgroundAppLimit childProcessHandoff diskSpill sessionSnapshots cardboard cardboardSourceBeforeSteamVr switchProInputDevice " +
                // Diagnostics
                "logs gameDebugLogsEnabled detailedGraphicsLogs storageDiagnostics vac_diagnostics shaderPrepManual " +
                // Seen, asked and searched
                "appsTabHomeSeen deckyZipWarningSeen penSeen ntsyncDefaultV1 settingsSearches slowUsbDismissed"
            ).split(' ').toSet()

        /** Accounts, caches, packages, permissions and what belongs to this device alone. */
        val LOCAL_FILES = (
            "added_games_played agent android-steam-apps app_updates arm-nss background-app-limit battlenet_agent_installs companions download-source driver_bundles " +
                "epic_code_login file_manager_prefs folder_sizes game_files game_picker gpu_auto_trial graphics_driver graphics_report hexen " +
                "home-recents input-profiles input-surfaces loading lossless lossless_install lsfg_npu onboarding phantom-process-limit " +
                "proton-auto-updates quest_xr_panels redmagic-air-triggers redmagic-performance-state remote-controllers runtime-auto-update settings-copy " +
                "steam-store steam_featured steam_guides steamvr_recovery stores stores.amazon stores.cloud stores.ea stores.epic stores.gamejolt " +
                "stores.gog stores.humble stores.itch stores.rockstar stores.ubisoft syncthing turnip_releases upscaler-bionic-pending upscaler-output " +
                "xbox-backcompat-components xbox_cloud xbox_cloud_games"
            ).split(' ').toSet()
    }
}
