package com.droiddeck.launcher.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.droiddeck.launcher.mods.ModList
import com.droiddeck.launcher.mods.ModDetail
import com.droiddeck.launcher.mods.ModDownloads
import com.droiddeck.launcher.mods.ModSite
import com.droiddeck.launcher.mods.ModSort
import com.droiddeck.launcher.mods.ModSites
import com.droiddeck.launcher.mods.OwnSite
import com.droiddeck.launcher.mods.OwnSites
import com.droiddeck.launcher.mods.SiteFile
import com.droiddeck.launcher.mods.SiteGame
import com.droiddeck.launcher.mods.SiteMod
import com.droiddeck.launcher.nexus.NexusPrefs
import java.io.File

/** A GameBanana section with made-up mods, so the browser renders without the network. */
private object SampleBanana : ModSite {
    override val key = "gamebanana"
    override val name = "GameBanana"
    override val home = "https://gamebanana.com"
    override val fixed = listOf(SiteGame("1", "Hades"), SiteGame("2", "Stardew Valley"), SiteGame("3", "Terraria"))
    @Volatile var served = false

    override fun findGame(name: String): SiteGame? = null

    override fun mods(game: SiteGame, query: String, page: Int, nsfw: Boolean, sort: ModSort): ModList = ModList(
        listOf("Brighter Underworld", "Boon Icons Redone", "Zagreus Recolor", "Quiet Menus", "Larger Text", "Chaos Gates Marked")
            .mapIndexed { i, n -> SiteMod("$i", n, "Sample author", "", null, 12_000L - i * 1_500L, "https://gamebanana.com/mods/$i") },
        more = true,
    ).also { served = true }

    override fun files(game: SiteGame, mod: SiteMod): List<SiteFile> = listOf(SiteFile("sample.zip", "https://gamebanana.com/dl/1", 2_400_000))

    @Volatile var described = false

    override fun detail(game: SiteGame, mod: SiteMod, picked: Map<String, String>): ModDetail = ModDetail(
        files(game, mod),
        about = "Makes the underworld's rooms brighter, so the paths through them are easier to see.\n\nWorks with the current version of the game.",
    ).also { described = true }
}

/** A site that finds games by name, as GameBanana does, for the Find a game page. */
private object SampleSearch : ModSite {
    override val key = "gamebanana"
    override val name = "GameBanana"
    override val home = "https://gamebanana.com"
    override val fixed: List<SiteGame>? = null

    override fun findGame(name: String): SiteGame? = null

    override fun searchGames(query: String): List<SiteGame> = listOf(SiteGame("1", "Hades"), SiteGame("2", "Hades II"))

    override fun mods(game: SiteGame, query: String, page: Int, nsfw: Boolean, sort: ModSort): ModList = ModList(emptyList(), more = false)

    override fun files(game: SiteGame, mod: SiteMod): List<SiteFile> = emptyList()
}

private val SampleMod = SiteMod("0", "Brighter Underworld", "Sample author", "", null, 12_000L, "https://gamebanana.com/mods/0")

@Composable
private fun ModsOn(section: ModsSection, site: ModSite? = null) = ModsOn(section.key, site)

/**
 * The Mods tab on the section [key], with [own] as the user's own sites in place of saved ones and adult content
 * [nsfw]; [open] shows a mod's page, [finding] the Find a game page and [saved] a finished download.
 */
@Composable
private fun ModsOn(
    key: String, site: ModSite? = null, own: List<OwnSite> = emptyList(), nsfw: Boolean = false, open: SiteMod? = null, finding: Boolean = false,
    saved: ModDownloads.Saved? = null,
) {
    val context = LocalContext.current
    remember(key) {
        ModsView.sites = { k -> site?.takeIf { it.key == k } ?: ModSites.of(k) }
        OwnSites.use(own)
        NexusPrefs.load(context)
        NexusPrefs.showAdult.value = nsfw
        ModsView.section = key
        ModsView.open = open?.let { ModsView.OpenMod(it, SampleBanana.fixed.first()) }
        ModsView.finding = if (finding) key else null
        ModDownloads.saved = saved
    }
    DisposableEffect(key) {
        onDispose {
            NexusPrefs.showAdult.value = false
            ModDownloads.saved = null
        }
    }
    Launcher(MODS_TAB)
}

private val SampleOwn = OwnSite("modhaven", "Mod Haven", "https://mods.example.com/")

@DroidDeckPreviews @Composable private fun ModsBrowserPreview() = ModsOn(ModsSection.GAMEBANANA, SampleBanana)
@DroidDeckPreviews @Composable private fun ModsJackifyPreview() = ModsOn(ModsSection.JACKIFY)
@DroidDeckPreviews @Composable private fun ModsCurseForgePreview() = ModsOn(ModsSection.CURSEFORGE)
@DroidDeckPreviews @Composable private fun ModsAddSitePreview() = ModsOn(ADD_SITE, own = listOf(SampleOwn))
@DroidDeckPreviews @Composable private fun ModsOwnSitePreview() = ModsOn(SampleOwn.key, own = listOf(SampleOwn))
@DroidDeckPreviews @Composable private fun ModsSettingsPreview() = ModsOn(MODS_SETTINGS, own = listOf(SampleOwn))
@DroidDeckPreviews @Composable private fun ModsAddNsfwSitePreview() = ModsOn(ADD_NSFW_SITE, nsfw = true)
@DroidDeckPreviews @Composable private fun ModsModPreview() = ModsOn(ModsSection.GAMEBANANA.key, SampleBanana, open = SampleMod)
@DroidDeckPreviews @Composable private fun ModsFindGamePreview() = ModsOn(ModsSection.GAMEBANANA.key, SampleSearch, finding = true)
@DroidDeckPreviews @Composable private fun ModsInstallPreview() = ModsOn(ModsSection.GAMEBANANA.key, SampleBanana, open = SampleMod, saved = SampleSaved)

private val SampleSaved = ModDownloads.Saved(
    File("Download/DroidDeck/Mods/GameBanana/Hades/sample.zip"), ModDownloads.From("gamebanana", true, SiteGame("1", "Hades"), "0", "Brighter Underworld"), "sample.zip",
)

internal val modsPreviewCases = listOf(
    PreviewCase("mods-tab", ready = { SampleBanana.served }) { ModsOn(ModsSection.GAMEBANANA, SampleBanana) },
    PreviewCase("mods-jackify") { ModsOn(ModsSection.JACKIFY) },
    PreviewCase("mods-curseforge") { ModsOn(ModsSection.CURSEFORGE) },
    PreviewCase("mods-add-site") { ModsOn(ADD_SITE, own = listOf(SampleOwn)) },
    PreviewCase("mods-own-site") { ModsOn(SampleOwn.key, own = listOf(SampleOwn)) },
    PreviewCase("mods-settings") { ModsOn(MODS_SETTINGS, own = listOf(SampleOwn)) },
    PreviewCase("mods-add-nsfw-site") { ModsOn(ADD_NSFW_SITE, nsfw = true) },
    PreviewCase("mods-mod", ready = { SampleBanana.described }) { ModsOn(ModsSection.GAMEBANANA.key, SampleBanana, open = SampleMod) },
    PreviewCase("mods-find-game") { ModsOn(ModsSection.GAMEBANANA.key, SampleSearch, finding = true) },
    PreviewCase("mods-install", ready = { SampleBanana.described }) { ModsOn(ModsSection.GAMEBANANA.key, SampleBanana, open = SampleMod, saved = SampleSaved) },
)
