package com.droiddeck.launcher.gpu

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.core.DownloadSource
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class TurnipReleasesCarryOverTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val a644 = GpuInfo("Adreno 644", 644, GpuInfo.familyOf(true, 644), "", false)

    private fun asset(source: String, tag: String, name: String, pair: String, linux: Boolean = false, bundle: Boolean = false) =
        JSONObject().put("source", source).put("tag", tag).put("name", name).put("url", "https://example/$name").put("size", 1L)
            .put("linux", linux).put("label", "label").put("sha256", "0".repeat(64)).put("pair", pair).put("bundle", bundle)

    private val dd = asset("DroidDeck", "v0.4.0", "DD-Turnip-v0.4.0.zip", DriverPairs.ddTurnip("v0.4.0"), bundle = true)
    private fun banner(tag: String) = listOf(asset("Banners-Turnip", tag, "Turnip-$tag.zip", DriverPairs.BANNER),
        asset("Banners-Turnip", tag, "Turnip-$tag-Linux.zip", DriverPairs.BANNER, linux = true))

    private fun previous() = JSONObject().put("assets", JSONArray().put(dd).apply { banner("r5").forEach(::put) })
        .put("latest", JSONArray().put(JSONObject().put("source", "DroidDeck").put("tag", "v0.4.0"))
            .put(JSONObject().put("source", "Banners-Turnip").put("tag", "r5")))

    private fun pick(assets: JSONArray, latest: JSONArray, failed: List<String>): String? {
        val stored = JSONObject().put("assets", assets).put("latest", latest).put("failed", JSONArray(failed)).put("checkedAt", 1L)
        context.getSharedPreferences("turnip_releases", Context.MODE_PRIVATE).edit().putString("latest", stored.toString()).commit()
        return DriverPairs.recommendedKey(a644, DriverPairs.from(TurnipReleases.cached(context)))
    }

    @Test fun aRepoThatFailedToAnswerKeepsItsDriversFromTheLastCheck() {
        val assets = JSONArray().apply { banner("r6").forEach(::put) }
        val latest = JSONArray().put(JSONObject().put("source", "Banners-Turnip").put("tag", "r6"))
        TurnipReleases.carryOver(listOf("DroidDeck"), previous(), assets, latest)
        assertEquals(DriverPairs.ddTurnip("v0.4.0"), pick(assets, latest, listOf("DroidDeck")))
        assertEquals(listOf("r6", "r6", "v0.4.0"), (0 until assets.length()).map { assets.getJSONObject(it).getString("tag") })
        assertEquals(listOf("Banners-Turnip" to "r6", "DroidDeck" to "v0.4.0"),
            (0 until latest.length()).map { latest.getJSONObject(it).let { l -> l.getString("source") to l.getString("tag") } })
    }

    @Test fun reposThatAnsweredAreNotDuplicatedOrRevived() {
        val assets = JSONArray().apply { banner("r6").forEach(::put) }
        val latest = JSONArray()
        TurnipReleases.carryOver(emptyList(), previous(), assets, latest)
        assertEquals(2, assets.length())
        assertEquals(DriverPairs.DD_TURNIP, pick(assets, latest, emptyList()))
    }

    private fun sourcesAfter(problem: Exception): List<String> {
        val original = TurnipReleases.fetch
        context.getSharedPreferences("turnip_releases", Context.MODE_PRIVATE).edit().putString("latest", previous().toString()).commit()
        return try {
            TurnipReleases.fetch = { _, _, url -> if ("The412Banner/Banners-Turnip" in url) throw problem else "[]" }
            TurnipReleases.refresh(context).assets.map { it.source }.distinct()
        } finally {
            TurnipReleases.fetch = original
        }
    }

    @Test fun aRepoThatNoLongerExistsStopsOfferingItsFiles() {
        assertEquals(listOf("Banners-Turnip"), sourcesAfter(java.io.IOException("offline")))
        assertEquals(emptyList<String>(), sourcesAfter(java.io.FileNotFoundException("GitHub answered HTTP 404")))
    }

    @Test fun withNoEarlierCheckAFailedRepoContributesNothing() {
        val assets = JSONArray().apply { banner("r6").forEach(::put) }
        val latest = JSONArray()
        TurnipReleases.carryOver(listOf("DroidDeck"), null, assets, latest)
        assertEquals(2, assets.length())
        assertEquals(0, latest.length())
    }

    @Test fun refreshKeepsTheDriversOfARepoThatFailedToAnswer() {
        context.getSharedPreferences("turnip_releases", Context.MODE_PRIVATE).edit().putString("latest", previous().toString()).commit()
        val release = JSONObject().put("tag_name", "r6").put("assets", JSONArray().apply {
            for (name in listOf("Turnip-r6.zip", "Turnip-r6-Linux.zip")) put(JSONObject().put("name", name)
                .put("browser_download_url", "https://example/$name").put("size", 1L).put("digest", "sha256:" + "0".repeat(64)))
        })
        val original = TurnipReleases.fetch
        TurnipReleases.fetch = { _, _, url ->
            if ("Banners-Turnip" in url) JSONArray().put(release).toString() else throw java.io.IOException("rate limited")
        }
        try {
            val check = TurnipReleases.refresh(context)
            assertEquals(listOf("r6", "r6", "v0.4.0"), check.assets.map { it.tag })
            assertEquals(listOf("Banners-Turnip" to "r6", "DroidDeck" to "v0.4.0"), check.latest)
            assertEquals(true, "DroidDeck" in check.failed)
            assertEquals(DriverPairs.ddTurnip("v0.4.0"), DriverPairs.recommendedKey(a644, DriverPairs.from(check)))
        } finally { TurnipReleases.fetch = original }
    }

    @Test fun aRepoWhoseAnswerBreaksHalfwayKeepsOnlyItsDriversFromTheLastCheck() {
        context.getSharedPreferences("turnip_releases", Context.MODE_PRIVATE).edit().putString("latest", previous().toString()).commit()
        val release = JSONObject().put("tag_name", "r6").put("assets", JSONArray().apply {
            for (name in listOf("Turnip-r6.zip", "Turnip-r6-Linux.zip")) put(JSONObject().put("name", name)
                .put("browser_download_url", "https://example/$name").put("size", 1L).put("digest", "sha256:" + "0".repeat(64)))
        })
        val original = TurnipReleases.fetch
        TurnipReleases.fetch = { _, _, url ->
            when {
                "Banners-Turnip" in url -> JSONArray().put(release).put(JSONObject().put("assets", JSONArray())).toString()
                "api.github.com" in url -> "[]"
                else -> throw java.io.IOException("offline")
            }
        }
        try {
            val check = TurnipReleases.refresh(context)
            assertEquals(true, "Banners-Turnip" in check.failed)
            assertEquals(listOf("r5", "r5"), check.assets.map { it.tag })
            assertEquals(listOf("Banners-Turnip" to "r5"), check.latest)
        } finally { TurnipReleases.fetch = original }
    }

    private fun ddRelease(tag: String) = JSONArray().put(JSONObject().put("tag_name", tag).put("assets", JSONArray().put(
        JSONObject().put("name", "$tag.zip").put("browser_download_url", "https://github.com/Droid-Deck/Drivers-CI/releases/download/$tag/$tag.zip")
            .put("size", 1L).put("digest", "sha256:" + "0".repeat(64))))).toString()

    private fun asked(answer: (String) -> String): Pair<List<String>, TurnipReleases.Check> {
        val asked = ArrayList<String>()
        val original = TurnipReleases.fetch
        DownloadSource.useDefaultBackups()
        TurnipReleases.fetch = { _, source, url ->
            if ("Drivers-CI" in url) { asked.add(source); answer(source) } else "[]"
        }
        try { return TurnipReleases.refresh(context).let { asked to it } } finally { TurnipReleases.fetch = original }
    }

    @Test fun ddTurnipIsReadFromGitLabWithoutAskingGitHub() {
        val (asked, check) = asked { ddRelease("DD-Turnip-v1.9.0") }
        assertEquals(listOf("https://gitlab.com/droiddeck/DroidDeck-CI/-/raw/main/releases/Drivers-CI/all.json"), asked)
        assertEquals(listOf("DD-Turnip-v1.9.0"), check.assets.map { it.tag })
        assertEquals(DriverPairs.ddTurnip("DD-Turnip-v1.9.0"), DriverPairs.recommendedKey(a644, DriverPairs.from(check)))
    }

    @Test fun gitHubIsAskedWhenGitLabFailsOrAnswersWithoutAList() {
        for (broken in listOf<() -> String>({ throw java.io.IOException("offline") }, { "<!DOCTYPE html>" }, { "" })) {
            val (asked, check) = asked { if ("gitlab.com" in it) broken() else ddRelease("DD-Turnip-v1.9.0") }
            assertEquals(listOf("gitlab.com", "api.github.com"), asked.map { java.net.URI(it).host })
            assertEquals(emptyList<String>(), check.failed)
            assertEquals(listOf("DD-Turnip-v1.9.0"), check.assets.map { it.tag })
        }
    }
}
