package com.droiddeck.launcher.ui

import android.content.Intent
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.droiddeck.launcher.R
import com.droiddeck.launcher.stores.CatalogItem
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.StoresState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1200dp-h752dp-land", application = android.app.Application::class)
class ItchSearchUiTest {
    @get:Rule val compose = createRobolectricComposeRule()
    private val ctx get() = RuntimeEnvironment.getApplication()

    @After fun clear() {
        StoresState.accounts.clear()
        StoresState.library.clear()
        StoresState.found.clear()
        StoresState.shelves.clear()
    }

    @Test fun itchSearchShowsFullSearchActionAndOpensItchSearchUrl() {
        StoresState.accounts[Store.ITCH] = "indiefan"
        StoresState.found[Store.ITCH] = listOf(
            CatalogItem(
                store = Store.ITCH,
                id = "maddy.itch.io/celeste-classic",
                title = "Celeste Classic",
                imageUrl = null,
                isFree = true,
                storeUrl = "https://maddy.itch.io/celeste-classic",
            ),
        )
        compose.setContent {
            DroidDeckTheme {
                StoreTheme(Store.ITCH) {
                    Storefront(
                        store = Store.ITCH,
                        query = "celeste classic",
                        s = state(),
                        a = actions(),
                        grid = remember { LazyGridState() },
                        clearSearchFocus = true,
                        onQuery = {},
                        onOpen = {},
                    )
                }
            }
        }
        compose.onNodeWithTag("itch-full-search").assertIsDisplayed()
        compose.onNodeWithText(ctx.getString(R.string.stores_itch_full_search)).assertIsDisplayed().performClick()

        val started = shadowOf(ctx).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https://itch.io/search?q=celeste+classic", started.dataString)
    }

    @Test fun itchEmptyOrBlankQueryDoesNotShowFullSearchAction() {
        StoresState.accounts[Store.ITCH] = "indiefan"
        compose.setContent {
            DroidDeckTheme {
                StoreTheme(Store.ITCH) {
                    Storefront(
                        store = Store.ITCH,
                        query = "   ",
                        s = state(),
                        a = actions(),
                        grid = remember { LazyGridState() },
                        clearSearchFocus = true,
                        onQuery = {},
                        onOpen = {},
                    )
                }
            }
        }
        compose.onNodeWithTag("itch-full-search").assertDoesNotExist()
        compose.onNodeWithText(ctx.getString(R.string.stores_itch_tag_add)).assertIsDisplayed()
    }

    @Test fun itchSearchShowsFullSearchActionWhenNoInAppResultsMatch() {
        StoresState.accounts[Store.ITCH] = "indiefan"
        compose.setContent {
            DroidDeckTheme {
                StoreTheme(Store.ITCH) {
                    Storefront(
                        store = Store.ITCH,
                        query = "obscure indie game",
                        s = state(),
                        a = actions(),
                        grid = remember { LazyGridState() },
                        clearSearchFocus = true,
                        onQuery = {},
                        onOpen = {},
                    )
                }
            }
        }
        compose.onNodeWithTag("itch-full-search").assertIsDisplayed().performClick()

        val started = shadowOf(ctx).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https://itch.io/search?q=obscure+indie+game", started.dataString)
    }

    @Test fun otherStoreSearchDoesNotShowItchFullSearchAction() {
        StoresState.accounts[Store.GOG] = "gogplayer"
        compose.setContent {
            DroidDeckTheme {
                StoreTheme(Store.GOG) {
                    Storefront(
                        store = Store.GOG,
                        query = "celeste",
                        s = state(),
                        a = actions(),
                        grid = remember { LazyGridState() },
                        clearSearchFocus = true,
                        onQuery = {},
                        onOpen = {},
                    )
                }
            }
        }
        compose.onNodeWithTag("itch-full-search").assertDoesNotExist()
    }

    private fun state() = FrontEndState(
        installed = "r9", ready = true, available = null, busy = false, stage = "", percent = -1,
        desktopInstalled = true, offlineAccount = null, frameGenLabel = "",
        romsDir = null, logsEnabled = false, steamGames = emptyList(), emulators = emptyList(), running = null,
        pageKey = null, navigate = "stores",
    )

    private fun actions() = FrontEndActions(
        onPlay = {}, onPlayDesktopUi = {}, onSteamGame = {}, onDesktop = {}, onEmulator = {},
        onRom = {}, onResume = {}, onSteamSettings = {}, onDesktopSettings = {},
        onInstallPackage = {}, onRemovePackage = {}, onRuntime = {}, onFrameGenPick = {},
        onProtons = {}, onComponents = {}, onPerformance = {},
        onRoms = {}, onFiles = {}, onLogs = {},
        onSetPhantomProcessLimit = { _, _ -> },
    )
}
