package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.stores.CatalogItem
import com.droiddeck.launcher.stores.GameFacts
import com.droiddeck.launcher.stores.GameInfo
import com.droiddeck.launcher.stores.Store
import com.droiddeck.launcher.stores.StoresState
import java.io.File

private const val SAMPLE_APP = 900_100
private const val SUMMARY = "You inherit your grandfather's old farm plot. Armed with hand-me-down tools and a few coins, you set out to begin your new life."

private val sampleInfo = GameInfo.Info(
    summary = SUMMARY,
    about = "$SUMMARY\n\nTurn overgrown fields into a lively farm. Raise animals, grow crops and craft machines. " +
        "Become part of the local community, fish in the river and explore a vast, mysterious cave.\n\n" +
        "Four seasons, dozens of people to meet and more than a hundred recipes to learn.",
    developer = "Example Barn", publisher = "Example Barn", released = "26 Feb, 2016",
    genres = listOf("Indie", "RPG", "Simulation"), modes = listOf("Single-player", "Online Co-op"), pad = GameInfo.Pad.FULL, steamAppId = SAMPLE_APP.toLong(),
)

private fun seedScores() = GameFacts.seed("Willow Creek Farm", GameFacts.Metacritic(89, "https://www.metacritic.com/"), GameFacts.Hltb(191_000, 340_000, 560_000, "https://howlongtobeat.com/"))

/** When the page's pictures, which load on Coil's own threads, have had time to arrive. */
private var drawnAt = 0L
private val picturesLoaded = { drawnAt > 0L && System.nanoTime() - drawnAt > 2_500_000_000L }

@Composable
private fun Page(key: String, games: List<Library.SteamGame>, tab: GameTab? = null) = PreviewHost {
    LaunchedEffect(Unit) { drawnAt = System.nanoTime() }
    val lead = remember { androidx.compose.ui.focus.FocusRequester() }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState())) {
        CompositionLocalProvider(LocalDetailInset provides DetailInset(16.dp, 12.dp)) {
            GameDetail(key, sampleState(games = games), sampleActions, lead, "Library", hopRail = null, onBack = {}, startTab = tab)
        }
    }
}

private fun pictures(dir: File): List<String> = (0 until 4).map { i ->
    val file = File(dir, "preview-shot-$i.png")
    if (!file.exists()) file.outputStream().use { pagePicture(i).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    file.path
}

/** A game with everything a store and Steam's own files can say about it. */
@Composable
private fun FullPage(tab: GameTab? = null) {
    val ctx = LocalContext.current
    val game = remember {
        val shots = pictures(ctx.cacheDir)
        val folder = File(ctx.filesDir, "preview-game").apply { mkdirs() }
        val prefix = File(ctx.filesDir, "preview-prefix").apply { mkdirs() }
        GameInfo.seed(
            infoKey(null, Store.STEAM, "$SAMPLE_APP", "Willow Creek Farm")!!,
            sampleInfo.copy(shots = shots.map { path -> File(path).toURI().toString().let { GameInfo.Shot(it, it) } }), GameInfo.Compat(GameInfo.Deck.VERIFIED, "platinum"),
        )
        seedScores()
        Library.SteamGame(
            SAMPLE_APP, "Willow Creek Farm", art = null, library = "internal", hero = File(shots[0]), lastPlayed = System.currentTimeMillis() / 1000 - 7_200,
            gameFiles = folder, protonPrefix = prefix,
        )
    }
    Page("app:$SAMPLE_APP", listOf(game), tab)
}

/** A game the user added, about which no store knows anything. */
@Composable
private fun BarePage() {
    val ctx = LocalContext.current
    val game = remember {
        val folder = File(ctx.filesDir, "preview-added").apply { mkdirs() }
        Library.SteamGame(900_200, "My Homebrew Game", art = null, library = Library.ADDED, source = Library.ADDED, gameFiles = folder)
    }
    Page("app:900200", listOf(game))
}

/** A game that is owned but not installed. */
@Composable
private fun NotInstalledPage() {
    val ctx = LocalContext.current
    remember {
        val shots = pictures(ctx.cacheDir)
        val item = CatalogItem(Store.GOG, "1900300", "Willow Creek Farm", null, owned = true, sizeBytes = 512_000_000)
        StoresState.found[Store.GOG] = listOf(item)
        GameInfo.seed(infoKey(null, Store.GOG, "1900300", "Willow Creek Farm")!!, sampleInfo.copy(shots = shots.map { path -> File(path).toURI().toString().let { GameInfo.Shot(it, it) } }, viaSteam = false))
        seedScores()
    }
    Page("app:gog:1900300", emptyList())
}

@DroidDeckPreviews @Composable private fun FullPagePreview() = FullPage()
@DroidDeckPreviews @Composable private fun ManagePreview() = FullPage(GameTab.MANAGE)
@DroidDeckPreviews @Composable private fun BarePagePreview() = BarePage()
@DroidDeckPreviews @Composable private fun NotInstalledPagePreview() = NotInstalledPage()

internal val gamePagePreviewCases = listOf(
    PreviewCase("game-page", picturesLoaded) { FullPage() },
    PreviewCase("game-page-manage", picturesLoaded) { FullPage(GameTab.MANAGE) },
    PreviewCase("game-page-added", picturesLoaded) { BarePage() },
    PreviewCase("game-page-not-installed", picturesLoaded) { NotInstalledPage() },
)

private fun pagePicture(i: Int): android.graphics.Bitmap {
    val skies = listOf(0xFF2E6BD6 to 0xFFF2A65A, 0xFF5B2A86 to 0xFFF27A9B, 0xFF0B7A75 to 0xFFD7F2BA, 0xFF14213D to 0xFF6C8EAD)
    val (top, low) = skies[i % skies.size]
    val bitmap = android.graphics.Bitmap.createBitmap(960, 540, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    paint.shader = android.graphics.LinearGradient(0f, 0f, 0f, 540f, top.toInt(), low.toInt(), android.graphics.Shader.TileMode.CLAMP)
    canvas.drawRect(0f, 0f, 960f, 540f, paint)
    paint.shader = null
    paint.color = 0xFFFFE08A.toInt()
    canvas.drawCircle(700f - 120f * i, 170f, 60f, paint)
    paint.color = 0xFF2F8F4E.toInt()
    canvas.drawOval(-200f, 350f, 620f, 760f, paint)
    paint.color = 0xFF1F6B3A.toInt()
    canvas.drawOval(380f, 390f, 1200f, 800f, paint)
    return bitmap
}
