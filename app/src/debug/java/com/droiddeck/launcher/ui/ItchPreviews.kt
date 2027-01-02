package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.stores.CatalogItem
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.StoresState

private val sampleItchResults = listOf(
    CatalogItem(
        store = Store.ITCH, id = "maddymakesgames.itch.io/celeste-classic", title = "Celeste Classic",
        imageUrl = null, tags = "Platformer, Windows, Linux, Web", isFree = true,
        storeUrl = "https://maddymakesgames.itch.io/celeste-classic",
    ),
    CatalogItem(
        store = Store.ITCH, id = "maddymakesgames.itch.io/celeste", title = "Celeste",
        imageUrl = null, tags = "Platformer, Windows, Linux, macOS", hasPrice = true,
        finalPrice = "$4.99", originalPrice = "$19.99", discountPercent = 75,
        storeUrl = "https://maddymakesgames.itch.io/celeste",
    ),
    CatalogItem(
        store = Store.ITCH, id = "studio.itch.io/celeste-fan-mod", title = "Celeste Farewell Mod",
        imageUrl = null, tags = "Platformer, Windows", isFree = true,
        storeUrl = "https://studio.itch.io/celeste-fan-mod",
    ),
    CatalogItem(
        store = Store.ITCH, id = "indie.itch.io/mountain-climb", title = "Celeste Peak Remix",
        imageUrl = null, tags = "Action, Windows, Linux", hasPrice = true,
        finalPrice = "$2.99", storeUrl = "https://indie.itch.io/mountain-climb",
    ),
)

@Composable
private fun ItchSearch() = PreviewHost {
    val previousAccount = remember { StoresState.accounts[Store.ITCH] }
    val previousLibrary = remember { StoresState.library[Store.ITCH] }
    val previousFound = remember { StoresState.found[Store.ITCH] }
    remember {
        StoresState.accounts[Store.ITCH] = "indiefan"
        StoresState.library[Store.ITCH] = listOf(sampleItchResults.first().copy(owned = true))
        StoresState.found[Store.ITCH] = sampleItchResults
    }
    DisposableEffect(Unit) {
        onDispose {
            if (previousAccount == null) StoresState.accounts.remove(Store.ITCH) else StoresState.accounts[Store.ITCH] = previousAccount
            if (previousLibrary == null) StoresState.library.remove(Store.ITCH) else StoresState.library[Store.ITCH] = previousLibrary
            if (previousFound == null) StoresState.found.remove(Store.ITCH) else StoresState.found[Store.ITCH] = previousFound
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val narrow = maxWidth < NarrowPaneWidth
        val padH = if (narrow) 14.dp else 22.dp
        CompositionLocalProvider(LocalNarrowPane provides narrow) {
            StoreTheme(Store.ITCH) {
                Box(Modifier.fillMaxSize().padding(horizontal = padH).padding(top = if (narrow) 10.dp else 14.dp)) {
                    Storefront(
                        store = Store.ITCH,
                        query = "celeste",
                        s = sampleState(navigate = "stores"),
                        a = sampleActions,
                        grid = remember { LazyGridState() },
                        clearSearchFocus = true,
                        onQuery = {},
                        onOpen = {},
                    )
                }
            }
        }
    }
}

@DroidDeckPreviews @Composable private fun ItchSearchPreview() = ItchSearch()

internal val itchPreviewCases = listOf(
    PreviewCase("itch-search") { ItchSearch() },
)
