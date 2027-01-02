package com.droiddeck.launcher.settings

internal enum class SettingType { FLAG, INT, FLOAT, TEXT, LIST }

/**
 * A setting, or with one `*` in [pattern] every setting of that shape. [sameDevice] settings depend on the chip, the
 * screen or the vendor's own features, and are only read back on the same model.
 */
internal class SettingRule(val pattern: String, val type: SettingType, val sameDevice: Boolean) {
    private val start = pattern.substringBefore('*')
    private val end = pattern.substringAfter('*', "")
    val wildcard = '*' in pattern

    fun covers(key: String) =
        if (wildcard) key.length > start.length + end.length && key.startsWith(start) && key.endsWith(end) else key == pattern
}

/** One preference file under its name in a settings file. */
internal class SettingsGroupRules(val name: String, val prefs: String, val rules: List<SettingRule>) {
    private val exact = rules.filter { !it.wildcard }.associateBy { it.pattern }
    private val wildcards = rules.filter { it.wildcard }.sortedByDescending { it.pattern.length }

    init {
        require(rules.distinctBy { it.pattern }.size == rules.size) { "$name lists a setting twice" }
    }

    fun rule(key: String): SettingRule? = exact[key] ?: wildcards.firstOrNull { it.covers(key) }
}

/**
 * Every setting a settings file carries. Anything not listed stays on the device: sign-ins, permissions, folders,
 * installed packages and what the app has seen or measured. `SettingsCatalogTest` fails for a setting in neither list.
 *
 * A key never changes its type or its meaning. Give the new one another name and add a step to [SettingsMigrations].
 */
internal object SettingsCatalog {
    private class Rules {
        val list = mutableListOf<SettingRule>()
        private var sameDevice = false

        private fun add(type: SettingType, names: String) {
            names.split(Regex("\\s+")).filter { it.isNotEmpty() }.forEach { list += SettingRule(it, type, sameDevice) }
        }

        fun flags(names: String) = add(SettingType.FLAG, names)
        fun ints(names: String) = add(SettingType.INT, names)
        fun floats(names: String) = add(SettingType.FLOAT, names)
        fun texts(names: String) = add(SettingType.TEXT, names)
        fun lists(names: String) = add(SettingType.LIST, names)

        fun onSameDevice(block: Rules.() -> Unit) {
            sameDevice = true
            block()
            sameDevice = false
        }
    }

    private fun group(name: String, prefs: String = name, block: Rules.() -> Unit) =
        SettingsGroupRules(name, prefs, Rules().apply(block).list)

    val groups: List<SettingsGroupRules> = listOf(
        group("session") {
            flags(
                """
                launcherFrost frostWallpaper frostCards controllerHaptics animations lowStorageWarning
                discordPresence addedGamesArt dualScreenSessionControls
                androidTextFieldKeyboard soundtracksIngame storesShowMature
                storesTabOrderCustomized railLabels developerTools moreTabRows customThemeRgb gradientFromSystem
                libraryShowHidden libraryShowAndroidGames libraryShowNonSteamGames libraryShowRatings libraryShowSize libraryShowStoreNames
                libraryShowTitle libraryShowUninstalled showGlassesShortcut previewShortcuts buildWatermark
                hud hudDeck hudFps hudBattery hudGraph hudOnlyDuringGame bottomHud telemetryAuto memoryKillNotice slowUsbWarningOff
                backHold backActionsInverted dockedMenuController drawerCornerTap steamMenuSwipes penPalm pipAutoEnter
                unfoldedControls unfoldedControlsWithController oscRearButtons oscTrackpads directCursor evdevMouse touchpadClicks
                stretch16x9 avoidNotch integerScaling blackFrameInsertion bottomDesktopDirectTouch monitorPhoneOff
                returnAfterGame protonAutoUpdates valveProtonOnDemand noXalia steamSleep steamDownloadsInBackground
                shaderPrecache adaptiveSuspendOnLowMemory directAudio surroundSound steamDeckIdentity desktopAsUser cursorComposite
                bootMovieSound bootMovieShuffle skipBootMovie
                """,
            )
            ints(
                """
                frostTransparency frostCardTransparency hudOpacity backDoubleTapMs pcKeyboardSize pcKeyboardOpacity
                cursorSizePercent libraryCardLevel gameStoresParallel navTabLayout bottomBrightness innerGamerSpeed
                trueBlackHighlight gradientPrimary gradientSecondary customThemeBackground customThemeError
                customThemeGood customThemeLine customThemeLine2 customThemeOnBackground customThemeOnPrimary
                customThemeOnSurfaceVariant customThemePrimary customThemeSignal customThemeSurface
                customThemeSurfaceVariant customThemeWarning upscaler upscaleSharpness upscaleFrameGenOrder
                textureAnisotropy adaptiveSuspendDelaySeconds bootMovieSeconds bootMovieVolume
                """,
            )
            texts(
                """
                theme launcherFullscreenMode sessionFullscreenMode launcherTabLayout startupSession navTabOrder
                navTabShelved navTabHidden libraryTabPlaces libraryTabsHidden storesTabOrder storesTabHidden storesSort
                storesView storesEpicMode storesInstallLanguage gameStoresSpeedTier portsSort drawerPageOrder
                drawerPageHidden drawerSections dualScreenMode dualScreenSessionMode
                secondScreenPanel.desktop secondScreenPanel.game secondScreenPanel.app.* bottomPage.app.* bottomQamLayout bottomStripMetrics
                deckPanel statsStrip statsHud statsDash statsSpeedUnit __KEEP_droidDeckHud__ touch pen penButton osc shape
                steamController desktopKeyboard pcKeyboardHiddenKeys wowChatInput
                monitorResolution.* picturePosition.portrait picturePosition.landscape screenEffects screenEffects.profiles
                screenEffects.activeProfile upscaler.gameOverrides textureLodBias gameTextureFiltering suspendPolicy.*
                componentMode.* fexPreset guestHostname steamUiLite steamDownloadPause gamepadLeft gamepadRight
                """,
            )
            lists("libraryFavorites libraryHidden libraryTags libraryTagNames telemetryOff")
            onSameDevice {
                flags(
                    """
                    tuSysmem glThread noGlError zinkLazy mangoapp gpuClockPin gamescopeRealtime producerAcquireFences
                    paceCores gameThreadHints fastSync fsyncFirst syncFallback forceSsbs clientCpusOverride displayCpusOwn lowLatency
                    renderOnCommit vsyncThread hdr.* zeroCopy.*
                    forkModded matchRefreshToGame rootAutoPhantom rootQuietBackground rootSoftThrottle rootSteamThrottle
                    """,
                )
                ints("orientation orientation.* drawerWidthDp resolutionCap.* fpsLimit.* graphicsMemoryLimitMb rootWattTargetTenths sessionBrightnessPercent")
                texts(
                    """
                    displayResolution.* customRes.* clientCpus gameCpus displayCpus tpUbwcMode xwaylandRedraw
                    mirrorRegion.app.* mirrorHide.app.* __KEEP_droidDeckHudPos__
                    """,
                )
            }
        },
        group("language") { texts("app_language") },
        group("appearance", "app-ui") {
            flags("hide-home-from-recents page-swipe")
            texts("home-page android-app-display")
            onSameDevice { ints("orientation scale") }
        },
        group("apps", "home_launcher") {
            flags("grid_labels icon_pack_app_colors")
            ints("grid_icon grid_spacing")
            texts("sort filter customOrder folders icon_pack")
            lists("hidden library_added library_removed")
        },
        group("controller") {
            flags(
                """
                adaptiveSticks joyConVr keyboardButton qamButton rumble selectSteam snap steamButton stickClick
                trackpadMomentum virtualHaptics handCamera
                """,
            )
            ints("deadZone editorGrid onScreenOpacity opacity size tint rumbleLeftMin rumbleLeftMax rumbleRightMin rumbleRightMax")
            texts("map.*")
            onSameDevice { texts("physicalShortcuts layout.* handCameraSide") }
        },
        group("gestures", "touch_gestures") { texts("default game.*") },
        group("steamTouch", "steam_touch") { flags("autoFade feedback gyro shake") },
        group("vrControllers", "vr_controllers") {
            flags("sticksMoveHands")
            texts("emulate")
        },
        group("frameGeneration", "frame_gen") {
            flags("pacer pacer_ddfg")
            ints("multiplier target lsfg_flow lsfg_model game.*.multiplier game.*.target")
            texts("engine game.*.engine")
            onSameDevice { flags("npu npu_hud_hold game.*.npu game.*.npu_hud_hold") }
        },
        group("power") {
            onSameDevice {
                flags("menus sleep")
                texts("config.*")
            }
        },
        group("redmagicPerformance", "redmagic_performance") { onSameDevice { ints("mode game.*.mode") } },
        group("redmagicFan", "game_space_fan") { onSameDevice { flags("enabled") } },
        group("glasses") {
            flags("auto3d gameOnGlasses handControllers headTracking joyConTracking positionalTracking steadyHandAim sunblock")
            ints("eyeHeightCm picture3d refreshHz sbsHz screenDistanceDm screenWidthDm vrFovDeg")
            texts("resolution2d resolution3d resolutionVr")
        },
        group("soundtracks", "soundtrack_settings") {
            flags("eqOn skipSilence")
            ints("bass")
            floats("pitch speed")
            texts("bands")
        },
        group("wallpaper", "wall_wallpaper") {
            ints("fps")
            floats("speed")
        },
        group("files", "file_manager") {
            flags("fmCompactRows fmFolderSizes fmFoldersFirst fmGridView fmSortDesc fxSecond places_folded")
            texts("fmSortBy fxLayout")
        },
        group("libraryNames", "entry_names") { texts("*") },
        group("storage", "storage-cleanup") { flags("keepGameFiles") },
        group("nexus") { flags("show_adult") },
        group("xbox") { texts("libraryFilter") },
    )

    private val byName = groups.associateBy { it.name }

    fun group(name: String): SettingsGroupRules? = byName[name]
}
