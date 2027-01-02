package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeDown
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.stores.CatalogItem
import com.droiddeck.launcher.stores.CredentialCipher
import com.droiddeck.launcher.stores.InstalledStoreGame
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.StoreAccounts
import com.droiddeck.launcher.stores.StoreBackend
import com.droiddeck.launcher.stores.StoresState
import com.droiddeck.launcher.stores.xbox.XboxLibraryFilter
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.spec.SecretKeySpec

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1200dp-h752dp-land", application = android.app.Application::class)
class LibraryVisibilityTest {
    @get:Rule val compose = createRobolectricComposeRule()
    private val ctx get() = RuntimeEnvironment.getApplication()
    private var generation by mutableIntStateOf(0)
    private lateinit var inputMode: InputModeManager

    @Before fun prepare() {
        StoreAccounts.keys = CredentialCipher.KeyProvider { SecretKeySpec(ByteArray(32) { 7 }, "AES") }
        StoreAccounts.keystoreFailed = false
        ctx.getSharedPreferences("session", 0).edit().clear().commit()
        SessionPrefs.setLibraryShowTitle(ctx, true)
        LibraryView.source = LIBRARY_ALL
        LibraryView.query = ""
        LibraryView.focusFirst = false
        DevPreview.library = LibraryPreview.OFF
        StoresState.library.clear()
        StoresState.accounts.clear()
        for (store in listOf(Store.GOG, Store.EPIC)) {
            StoreAccounts.write(ctx, store, JSONObject().put("access_token", "test-only").put("display_name", "Library test"))
            StoresState.accounts[store] = "Library test"
            StoresState.library[store] = listOf(CatalogItem(store, "owned", "Uninstalled ${store.shortLabel}", null, owned = true, sizeBytes = 1024))
        }
    }

    @After fun clear() {
        Steps.drop()
        StoresState.resetRefreshForTest()
        XboxLibraryFilter.set(ctx, XboxLibraryFilter.ALL)
        for (store in listOf(Store.GOG, Store.EPIC)) StoreAccounts.clear(ctx, store)
        StoreAccounts.keys = CredentialCipher.Keystore
        StoreAccounts.keystoreFailed = false
        StoresState.library.clear()
        StoresState.accounts.clear()
        ctx.getSharedPreferences("session", 0).edit().clear().commit()
        SessionPrefs.setLibraryShowTitle(ctx, true)
        LibraryView.source = LIBRARY_ALL
        LibraryView.query = ""
        LibraryView.focusFirst = false
        DevPreview.library = LibraryPreview.OFF
    }

    @Test fun uninstalledGamesStayFoldedUnderTheirRowAndTheChoiceSurvivesReopeningLibrary() {
        show()
        compose.onNodeWithText("Installed Steam game").assertExists()
        compose.onNodeWithText("Uninstalled GOG").assertDoesNotExist()
        compose.onNodeWithText("NOT INSTALLED  ·  2").assertExists()
        toggleNotInstalled(true)
        compose.onNodeWithText("Uninstalled GOG").assertExists()
        compose.runOnIdle { generation++; Snapshot.sendApplyNotifications() }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithText("Uninstalled GOG").assertExists()
        toggleNotInstalled(false)
        compose.onNodeWithText("Uninstalled GOG").assertDoesNotExist()
    }

    @Test fun theNotInstalledRowReplacesTheFilterButtonAndSortStillOpens() {
        show()
        compose.onNodeWithContentDescription("Filter · Installed only").assertDoesNotExist()
        compose.onNodeWithTag("library-not-installed").assertExists()
        assertFalse(SessionPrefs.libraryShowUninstalled(ctx))
        compose.onNodeWithContentDescription("Sort").performClick()
        compose.mainClock.advanceTimeBy(2_000)
        compose.onAllNodesWithText("Sort").assertCountEquals(1)
        compose.onNodeWithText("Recently played").assertIsDisplayed()
    }

    @Test fun theXboxFilterOnlyOffersTheXboxAccessChoices() {
        StoreAccounts.write(ctx, Store.XBOX, JSONObject().put("username", "Library test"))
        StoresState.accounts[Store.XBOX] = "Library test"
        StoresState.library[Store.XBOX] = listOf(CatalogItem(Store.XBOX, "owned", "Uninstalled Xbox", null, owned = true))
        LibraryView.source = Store.XBOX.id
        try {
            show()
            compose.onNodeWithContentDescription("Filter · All").performClick()
            compose.mainClock.advanceTimeBy(2_000)
            compose.onNodeWithText("Installed only").assertDoesNotExist()
            compose.onNodeWithText("Game Pass").assertIsDisplayed().performClick()
            compose.mainClock.advanceTimeBy(1_000)
            assertEquals(XboxLibraryFilter.GAME_PASS, XboxLibraryFilter.current)
            assertFalse(SessionPrefs.libraryShowUninstalled(ctx))
        } finally {
            StoreAccounts.clear(ctx, Store.XBOX)
        }
    }

    @Test fun aSearchWithOnlyUninstalledMatchesShowsTheFoldedRowToRevealThem() {
        LibraryView.query = "Uninstalled GOG"
        show()
        compose.onNodeWithText("Uninstalled GOG").assertDoesNotExist()
        compose.onNodeWithText("No installed games match these filters", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("library-not-installed").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Uninstalled GOG").assertExists()
        assertEquals("Uninstalled GOG", LibraryView.query)
        compose.onNodeWithTag("library-not-installed").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Uninstalled GOG").assertDoesNotExist()
        compose.onNodeWithTag("library-not-installed").assertExists()
    }

    @Test fun aSwitchedOffStoreLeavesTheChipsButItsGamesStayUnderAll() {
        SessionPrefs.setStoresTabOrder(ctx, listOf("epic", "gog"))
        SessionPrefs.setStoresTabHidden(ctx, setOf("gog"))
        show()
        val steam = compose.onNodeWithTag("library-source-steam").fetchSemanticsNode().boundsInRoot.left
        val epic = compose.onNodeWithTag("library-source-epic").fetchSemanticsNode().boundsInRoot.left
        assertTrue(steam < epic)
        compose.onNodeWithTag("library-source-gog").assertDoesNotExist()
        compose.onNodeWithTag("library-not-installed").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Uninstalled GOG").assertExists()
    }

    @Test fun anEmptyLibraryStillShowsItsChipsSoCustomGamesAndSignInAreReachable() {
        for (store in listOf(Store.GOG, Store.EPIC)) StoreAccounts.clear(ctx, store)
        StoresState.library.clear()
        StoresState.accounts.clear()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            DroidDeckTheme {
                CompositionLocalProvider(LocalFrontFocus provides FrontFocus()) {
                    FocusGlideHost { Box(Modifier.fillMaxSize()) {
                        LibraryPage(state(emptyList()), actions(), "games", {}, Modifier.fillMaxSize())
                    } }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithTag("library-source-added").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("library-custom-empty").assertExists()
    }

    @Test fun theCustomGamesTabIsAlwaysThereAndOffersToAddWhenEmpty() {
        show()
        compose.onNodeWithTag("library-source-added").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("library-custom-empty").assertExists()
        compose.onNodeWithTag("library-custom-add").performClick()
        assertTrue(GamesDialogState.adding)
        GamesDialogState.adding = false
    }

    @Test fun theStoresOwnedGamesLinkRevealsOwnedGamesDespiteTheSavedInstalledOnlyView() {
        assertFalse(SessionPrefs.libraryShowUninstalled(ctx))
        LibraryView.showOwned(ctx, Store.GOG)
        show()
        compose.onNodeWithText("Uninstalled GOG").assertExists()
        compose.onNodeWithText("Installed Steam game").assertDoesNotExist()
    }

    @Test fun theStoresOwnedGamesLinkUpdatesALibraryPageThatIsStillComposed() {
        LibraryView.source = Store.GOG.id
        show()
        compose.onNodeWithText("Uninstalled GOG").assertDoesNotExist()
        compose.runOnIdle { LibraryView.showOwned(ctx, Store.GOG); Snapshot.sendApplyNotifications() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Uninstalled GOG").assertExists()
    }

    @Test fun battleNetHasAnOpenClientActionEvenWithoutInstalledGames() {
        var opened = 0
        show(actions(onBattleNet = { opened++ }))
        compose.onNodeWithTag("library-battlenet-open").assertDoesNotExist()
        compose.onNodeWithTag("library-source-battlenet").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("library-battlenet-open").assertIsDisplayed().performClick()
        assertEquals(1, opened)
        compose.onNodeWithTag("library-source-steam").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("library-battlenet-open").assertDoesNotExist()
    }

    @Test fun battleNetOpenIsDisabledWhileBusy() {
        LibraryView.source = Store.BATTLENET.id
        show(frontState = state(busy = true))
        compose.onNodeWithTag("library-battlenet-open").assertIsNotEnabled()
    }

    @Test fun randomGameUsesOnlyTheInstalledEntriesWhenOwnedGamesAreFolded() {
        var opened: String? = null
        var launched = 0
        show(frontActions = actions(onSteamGame = { launched++ }), onSelect = { opened = it })
        compose.onNodeWithContentDescription("Random game").assertIsDisplayed().performClick()
        assertEquals("app:440", opened)
        assertEquals(0, launched)
    }

    @Test fun randomGameOpensAnUninstalledGameFromTheCurrentStoreAndSearch() {
        SessionPrefs.setLibraryShowUninstalled(ctx, true)
        LibraryView.source = Store.GOG.id
        LibraryView.query = "Uninstalled GOG"
        var opened: String? = null
        show(onSelect = { opened = it })
        compose.onNodeWithContentDescription("Random game").performClick()
        assertEquals("app:gog:owned", opened)
    }

    @Test fun randomGameUpdatesWhenTheStoreFilterChanges() {
        SessionPrefs.setLibraryShowUninstalled(ctx, true)
        var opened: String? = null
        show(onSelect = { opened = it })
        compose.onNodeWithTag("library-source-epic").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("Random game").performClick()
        assertEquals("app:epic:owned", opened)
    }

    @Test fun randomGameIsDisabledWhenTheSearchMatchesNothing() {
        LibraryView.query = "No such game"
        var opened: String? = null
        show(onSelect = { opened = it })
        compose.onNodeWithContentDescription("Random game").assertIsNotEnabled().performClick()
        assertEquals(null, opened)
    }

    @Test fun randomGameIsDisabledForAnEmptyLibrary() {
        for (store in listOf(Store.GOG, Store.EPIC)) StoreAccounts.clear(ctx, store)
        StoresState.library.clear()
        StoresState.accounts.clear()
        show(frontState = state(emptyList()))
        compose.onNodeWithContentDescription("Random game").assertIsNotEnabled()
    }

    @Test fun randomGameNeverPicksAHiddenInstalledGame() {
        SessionPrefs.setLibraryHidden(ctx, setOf("app:440"))
        show()
        compose.onNodeWithContentDescription("Random game").assertIsNotEnabled()
    }

    @Test fun randomGameCanBeFocusedAndActivatedWithTheController() {
        var opened: String? = null
        show(onSelect = { opened = it })
        compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
        compose.onNodeWithContentDescription("Random game").requestFocus().assertIsFocused()
            .performKeyInput { pressKey(Key.ButtonA) }
        assertEquals("app:440", opened)
    }

    @Test fun randomGameIsAbsentFromTheShortcutPicker() {
        show(frontState = state(shortcutPicker = true))
        compose.onNodeWithContentDescription("Random game").assertDoesNotExist()
    }

    @Test fun randomGameIsAbsentFromSoundtracks() {
        show(selected = "soundtracks")
        compose.onNodeWithContentDescription("Random game").assertDoesNotExist()
    }

    @Test fun randomGameIsAbsentFromReadOnlyLibraryPreviews() {
        DevPreview.library = LibraryPreview.NOTHING_INSTALLED
        show()
        compose.onNodeWithContentDescription("Random game").assertDoesNotExist()
    }

    @Test fun pullingDownOnAllGamesForceSyncsSignedInStoresAndRevealsNewlyAddedGames() {
        val prevGog = StoresState.backend(Store.GOG)
        val prevEpic = StoresState.backend(Store.EPIC)
        val synced = java.util.Collections.synchronizedList(ArrayList<Pair<Store, Boolean>>())
        var localRefreshes = 0
        fun recordingBackend(store: Store, addedTitle: String? = null) = object : StoreBackend {
            override val store = store
            override fun signIn(context: android.content.Context) {}
            override fun signOut(context: android.content.Context) {}
            override fun syncLibrary(context: android.content.Context, force: Boolean) {
                StoresState.launchLibrarySync(store, force, "test-${store.id}") { runForce ->
                    synced += store to runForce
                    if (runForce && addedTitle != null) {
                        StoresState.post {
                            StoresState.library[store] = StoresState.library[store].orEmpty() +
                                CatalogItem(store, "freebie", addedTitle, null, owned = true, sizeBytes = 2048)
                        }
                    }
                }
            }
            override fun loadShelves(context: android.content.Context, force: Boolean) {}
            override fun install(context: android.content.Context, item: CatalogItem, root: java.io.File) {}
            override fun uninstall(context: android.content.Context, game: InstalledStoreGame) {}
        }
        try {
            StoresState.register(recordingBackend(Store.GOG))
            StoresState.register(recordingBackend(Store.EPIC, addedTitle = "Another Crab's Treasure"))
            show(frontActions = actions(onRefreshLibrary = { localRefreshes++ }))
            synced.clear()

            compose.onNodeWithTag("library-grid").performTouchInput {
                swipeDown(startY = top + 120f, endY = bottom - 80f, durationMillis = 200)
            }
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.mainClock.advanceTimeBy(50)
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                synced.contains(Store.EPIC to true) && synced.contains(Store.GOG to true) && !StoresState.isRefreshingLibrary(null)
            }
            compose.mainClock.advanceTimeBy(1_000)
            assertEquals(1, localRefreshes)
            compose.onNodeWithTag("library-pull-refresh").assertDoesNotExist()
            compose.onNodeWithText("NOT INSTALLED  ·  3").assertExists()
            toggleNotInstalled(true)
            compose.onNodeWithText("Another Crab's Treasure").assertExists()
        } finally {
            StoresState.restoreBackendForTest(Store.GOG, prevGog)
            StoresState.restoreBackendForTest(Store.EPIC, prevEpic)
        }
    }

    @Test fun pullingDownOnASingleStoreTabOnlyForceSyncsThatStoreEvenWithoutInstalledGames() {
        val prevGog = StoresState.backend(Store.GOG)
        val prevEpic = StoresState.backend(Store.EPIC)
        val synced = java.util.Collections.synchronizedList(ArrayList<Pair<Store, Boolean>>())
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        fun recordingBackend(store: Store, hold: Boolean = false) = object : StoreBackend {
            override val store = store
            override fun signIn(context: android.content.Context) {}
            override fun signOut(context: android.content.Context) {}
            override fun syncLibrary(context: android.content.Context, force: Boolean) {
                StoresState.launchLibrarySync(store, force, "test-${store.id}") { runForce ->
                    synced += store to runForce
                    if (runForce && hold) {
                        started.countDown()
                        release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    }
                }
            }
            override fun loadShelves(context: android.content.Context, force: Boolean) {}
            override fun install(context: android.content.Context, item: CatalogItem, root: java.io.File) {}
            override fun uninstall(context: android.content.Context, game: InstalledStoreGame) {}
        }
        try {
            StoresState.register(recordingBackend(Store.GOG))
            StoresState.register(recordingBackend(Store.EPIC, hold = true))
            LibraryView.source = Store.EPIC.id
            show()
            synced.clear()

            compose.onNodeWithTag("library-grid").performTouchInput {
                swipeDown(startY = top + 120f, endY = bottom - 80f, durationMillis = 200)
            }
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.mainClock.advanceTimeBy(50)
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                started.count == 0L
            }
            compose.mainClock.advanceTimeBy(200)
            compose.onNodeWithTag("library-pull-refresh").assertExists()
            assertEquals(listOf(Store.EPIC to true), synced.toList())

            release.countDown()
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.mainClock.advanceTimeBy(50)
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
                !StoresState.isRefreshingLibrary(Store.EPIC)
            }
            compose.mainClock.advanceTimeBy(1_000)
            compose.onNodeWithTag("library-pull-refresh").assertDoesNotExist()
            assertEquals(listOf(Store.EPIC to true), synced.toList())
        } finally {
            release.countDown()
            StoresState.restoreBackendForTest(Store.GOG, prevGog)
            StoresState.restoreBackendForTest(Store.EPIC, prevEpic)
        }
    }

    @Test fun pullingDownIsDisabledInSoundtracksAndShortcutPicker() {
        var refreshes = 0
        show(frontActions = actions(onRefreshLibrary = { refreshes++ }), selected = "soundtracks")
        compose.onNodeWithTag("library-grid").performTouchInput {
            swipeDown(startY = top + 120f, endY = bottom - 80f, durationMillis = 200)
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag("library-pull-refresh").assertDoesNotExist()
        assertEquals(0, refreshes)
    }

    private fun show(frontActions: FrontEndActions = actions(), frontState: FrontEndState = state(), selected: String = "games", onSelect: (String) -> Unit = {}) {
        compose.mainClock.autoAdvance = false
        compose.setContent { key(generation) {
            DroidDeckTheme {
                inputMode = LocalInputModeManager.current
                CompositionLocalProvider(LocalFrontFocus provides FrontFocus()) {
                    FocusGlideHost { Box(Modifier.fillMaxSize()) {
                        LibraryPage(frontState, frontActions, selected, onSelect, Modifier.fillMaxSize())
                        StepsLayer(Offset.Zero)
                    } }
                }
            }
        } }
        compose.mainClock.advanceTimeBy(2_000)
    }

    private fun toggleNotInstalled(show: Boolean) {
        compose.onNodeWithTag("library-not-installed").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(show, SessionPrefs.libraryShowUninstalled(ctx))
    }

    private fun state(games: List<Library.SteamGame> = listOf(Library.SteamGame(440, "Installed Steam game", null, "internal")), busy: Boolean = false, shortcutPicker: Boolean = false) = FrontEndState(
        installed = "r9", ready = true, available = null, busy = busy, stage = "", percent = -1,
        desktopInstalled = true, offlineAccount = null, frameGenLabel = "",
        romsDir = null, logsEnabled = false,
        steamGames = games,
        emulators = emptyList(), running = null, shortcutPicker = shortcutPicker,
    )

    private fun actions(onBattleNet: () -> Unit = {}, onSteamGame: (Library.SteamGame) -> Unit = {}, onRefreshLibrary: () -> Unit = {}) = FrontEndActions(
        onBattleNet = onBattleNet,
        onRefreshLibrary = onRefreshLibrary,
        onPlay = {}, onPlayDesktopUi = {}, onSteamGame = onSteamGame, onDesktop = {}, onEmulator = {},
        onRom = {}, onResume = {}, onSteamSettings = {}, onDesktopSettings = {},
        onInstallPackage = {}, onRemovePackage = {}, onRuntime = {}, onFrameGenPick = {},
        onProtons = {}, onComponents = {}, onPerformance = {},
        onRoms = {}, onFiles = {}, onLogs = {},
        
        onSetPhantomProcessLimit = { _, _ -> },
    )
}
