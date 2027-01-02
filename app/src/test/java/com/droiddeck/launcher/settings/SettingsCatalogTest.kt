package com.droiddeck.launcher.settings

import com.droiddeck.launcher.session.SettingsReset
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
    private val literal = Regex("""getSharedPreferences\(\s*"([^"]+)"""")
    private val named = Regex("""getSharedPreferences\(\s*(?:\w+\.)*([A-Z][A-Z_]+)\b""")
    private val javaConstant = Regex("""String (\w+) = "([^"]*)"""")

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

    private fun constants(text: String) =
        (constant.findAll(text) + javaConstant.findAll(text)).associate { it.groupValues[1] to it.groupValues[2] }

    /** The preference files a source opens, by name or through [ACCESSORS]. */
    private fun opened(text: String): Set<String> {
        val constants = constants(text)
        return (literal.findAll(text).map { it.groupValues[1] } + named.findAll(text).mapNotNull { constants[it.groupValues[1]] } +
            ACCESSORS.filterKeys { it in text }.values).toSet()
    }

    private fun check(file: String, groups: List<SettingsGroupRules>, local: Set<String>) {
        for ((key, stored) in keys(file)) {
            val rules = groups.mapNotNull { it.rule(key.replace("*", "1")) }
            if (key in local) assertTrue("$file: $key is exported and left out", rules.isEmpty())
            else {
                assertTrue("$file: put $key in SettingsCatalog, or in this test when it belongs to the device", rules.isNotEmpty())
                assertTrue("$file: $key is stored as $stored", rules.any { it.type == type(stored) })
            }
        }
    }

    @Test fun everySessionSettingIsDecided() = listOf("SessionPrefs.kt", "BuildWatermarkSetting.kt", "OfflineMode.kt").forEach {
        check(it, listOf(requireNotNull(SettingsCatalog.group("session"))), LOCAL_SESSION)
    }

    /** `penSetting(context, "pen", ...)` and `fun hudKey(...) = if (...) "hudDeck" else "hud"` hide their keys from [keys]. */
    @Test fun sessionSettingsBehindHelpersAreDecided() {
        val text = sources.getValue("SessionPrefs.kt")
        val passed = Regex("""\b(?!fun )\w+\(context, "([\w.]+)"""").findAll(text).map { it.groupValues[1] }
        val chosen = Regex("""(?:fun \w*Key\([^=]*=|get\w+\(if \(\w+\))[^\n]*\n?[^\n]*""").findAll(text)
            .flatMap { Regex(""""([A-Za-z][\w.]+)"""").findAll(it.value) }.map { it.groupValues[1] }
        val reset = SettingsReset.SESSION_KEYS + SettingsReset.SESSION_PREFIXES.map { it + "1" }
        val found = (passed + chosen + reset).filterNot { it.endsWith(".") }.toSortedSet()
        assertTrue("the source scan found too little: $found", found.containsAll(listOf("pen", "steamUiLite", "hudDeck", "gamepadLeft", "picturePosition.portrait")))
        val rules = requireNotNull(SettingsCatalog.group("session"))
        val undecided = found.filter { rules.rule(it) == null && it !in LOCAL_SESSION && it !in RETIRED_SESSION }
        assertTrue("put these in SettingsCatalog, or in this test when they belong to the device: $undecided", undecided.isEmpty())
    }

    @Test fun everySettingInAnExportedFileIsDecided() {
        val checked = sources.mapNotNull { (file, text) ->
            val groups = opened(text).let { names -> SettingsCatalog.groups.filter { it.prefs in names } }
            if (groups.isEmpty()) null else file.also { check(it, groups, LOCAL_KEYS[it].orEmpty().split(" ").toSet() + if (groups.any { group -> group.name == "session" }) LOCAL_SESSION else emptySet()) }
        }
        assertTrue("the source scan found too little: $checked", checked.size > 25)
    }

    @Test fun everyPreferenceFileIsDecided() {
        val found = sources.values.flatMap(::opened).toSortedSet()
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
        /** Calls that open an exported preference file for another source. */
        val ACCESSORS = mapOf("ControllerPrefs.prefs(" to "controller")

        /** Still cleared by a reset, but no longer read. */
        val RETIRED_SESSION = setOf(
            "bottomStripTabs", "hudColor", "nativeUserland", "performanceMode.1", "prootFastPath", "prootNoSeccomp", "questDefaultsV1", "storesOpenTab",
        )

        /** By source file: kept on the device, or only a field inside a stored JSON value. */
        val LOCAL_KEYS = mapOf(
            "ExplorerState.kt" to "lastFilePickerDir index",
            "FilePickerActivity.kt" to "lastFilePickerDir",
            "GameSpaceFan.kt" to "heldComponents",
            "Glasses.kt" to "permissionDenied sbsFailed",
            "HandTracking.kt" to "handCameraAsked",
            "HomeFolders.kt" to "id name",
            "HomeIcons.kt" to "icon_overrides",
            "HomeWidgets.kt" to "widgets id w h",
            "InputLibraries.kt" to
                "base bindings control desktop device id keyCode kind library name physical profile scanCode selected steam template version",
            "PhysicalShortcuts.kt" to "action device keyCode name scanCode",
            "PowerAccess.kt" to "root.allowed",
            "PowerConfig.kt" to "learn.*.*.* foreign.choice snapshot batt gmax gmin perf",
            "PowerManager.kt" to "root.allowed",
            "RedmagicPerformance.kt" to "applied previous",
            "SoundtrackSettings.kt" to "resumeRoot resumeId resumePosition",
            "SteamTouchControls.kt" to "copiedLayout",
            "XboxLibraryCache.kt" to "access account cloud id library market pc savedAt schema title",
        )

        /** Kept in the session file, but not taken along. */
        val LOCAL_SESSION = (
            // Folders, games and what is stored where
            "addedAdopted:*:* addedAdopted:Exe:* addedAppId:* addedArt:*:* addedExe:* addedExeSeen:* addedGamesDir addedGamesDirs " +
                "addedLaunch:* addedName:* addedStartIn:* addedTrainers:* removedAddedGames gamesFoldersMigrated romsDir gameFolderBinds " +
                "gameStorage gameStorageLabel defaultStorage defaultStorageFolder defaultStorageFolderLabel storesInstallTarget storeFolder:* " +
                "battleNetFolder:* battleNetNoSteamSet steamLibraries steamLibraryNextId protonOnCard cacheOnCard.* allOnCard cardReturns " +
                // Earlier names, which SessionPrefs turns into the current ones before an export
                "launcherFullscreen runSteamAtStartup dualScreenLauncher secondScreenPanel picturePosition soundtracksEnabled gameStoresEnabled " +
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
                // Root fork: the chroot switch, an old boost and a limit still to be lifted
                "liveLimitLeft rootChroot rootGameBoost " +
                // Diagnostics
                "logs enhancedDiagnosticsNext gameDebugLogsEnabled detailedGraphicsLogs storageDiagnostics vac_diagnostics shaderPrepManual " +
                // Seen, asked and searched
                "appsTabHomeSeen deckyZipWarningSeen penSeen ntsyncDefaultV1 settingsSearches slowUsbDismissed displayCpusIgnored"
            ).split(' ').toSet()

        /** Accounts, caches, packages, permissions and what belongs to this device alone. */
        val LOCAL_FILES = (
            "added_games_played agent android-steam-apps app_updates arm-nss background-app-limit battlenet_agent_installs companions download-source driver_bundles " +
                "epic_code_login file_manager_prefs folder_sizes game_files game_picker gpu_auto_trial graphics_driver graphics_report hexen " +
                "home-recents input-profiles input-surfaces loading lossless lossless_install lsfg_npu mods onboarding phantom-process-limit play_time " +
                "proton-auto-updates quest_xr_panels redmagic-air-triggers redmagic-performance-state remote-controllers root-game-profiles runtime-auto-update settings-copy " +
                "steam-store steam_featured steam_guides steamvr_recovery stores stores.amazon stores.cloud stores.ea stores.epic stores.gamejolt " +
                "stores.gog stores.humble stores.itch stores.rockstar stores.ubisoft syncthing turnip_releases upscaler-bionic-pending upscaler-output " +
                "xbox-backcompat-components xbox_cloud xbox_cloud_games"
            ).split(' ').toSet()
    }
}
