package com.droiddeck.launcher.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.droiddeck.launcher.mods.ModList
import com.droiddeck.launcher.mods.ModSite
import com.droiddeck.launcher.mods.ModSites
import com.droiddeck.launcher.mods.SiteFile
import com.droiddeck.launcher.mods.SiteGame
import com.droiddeck.launcher.mods.SiteMod

/** A GameBanana section with made-up mods, so the browser renders without the network. */
private object SampleBanana : ModSite {
    override val key = "gamebanana"
    override val name = "GameBanana"
    override val home = "https://gamebanana.com"
    override val fixed = listOf(SiteGame("1", "Hades"), SiteGame("2", "Stardew Valley"), SiteGame("3", "Terraria"))
    @Volatile var served = false

    override fun findGame(name: String): SiteGame? = null

    override fun mods(game: SiteGame, query: String, page: Int): ModList = ModList(
        listOf("Brighter Underworld", "Boon Icons Redone", "Zagreus Recolor", "Quiet Menus", "Larger Text", "Chaos Gates Marked")
            .mapIndexed { i, n -> SiteMod("$i", n, "Sample author", "", null, 12_000L - i * 1_500L, "https://gamebanana.com/mods/$i") },
        more = true,
    ).also { served = true }

    override fun files(game: SiteGame, mod: SiteMod): List<SiteFile> = listOf(SiteFile("sample.zip", "https://gamebanana.com/dl/1", 2_400_000))
}

@Composable
private fun ModsOn(section: ModsSection, site: ModSite? = null) {
    remember(section) {
        ModsView.sites = { key -> site?.takeIf { it.key == key } ?: ModSites.of(key) }
        ModsView.section = section.key
        ModsView.open = null
    }
    Launcher(MODS_TAB)
}

@DroidDeckPreviews @Composable private fun ModsBrowserPreview() = ModsOn(ModsSection.GAMEBANANA, SampleBanana)
@DroidDeckPreviews @Composable private fun ModsJackifyPreview() = ModsOn(ModsSection.JACKIFY)
@DroidDeckPreviews @Composable private fun ModsCurseForgePreview() = ModsOn(ModsSection.CURSEFORGE)

internal val modsPreviewCases = listOf(
    PreviewCase("mods-tab", ready = { SampleBanana.served }) { ModsOn(ModsSection.GAMEBANANA, SampleBanana) },
    PreviewCase("mods-jackify") { ModsOn(ModsSection.JACKIFY) },
    PreviewCase("mods-curseforge") { ModsOn(ModsSection.CURSEFORGE) },
)
