package com.droiddeck.launcher.ui

import android.app.Application
import android.content.Context
import android.view.WindowManager
import com.droiddeck.launcher.R
import com.droiddeck.launcher.agent.AgentSettings
import com.droiddeck.launcher.session.SessionDisplay
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.session.SessionService
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class GameFitSearchTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clear() {
        context.getSharedPreferences("session", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun setPanel(width: Int, height: Int) {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION")
        val shadow = Shadows.shadowOf(wm.defaultDisplay)
        shadow.setRealWidth(width)
        shadow.setRealHeight(height)
    }

    @Test
    fun hidesGameFitFromSearchOn16x9PanelWith16x9Output() {
        setPanel(1920, 1080)
        SessionPrefs.setResolutionChoice(context, SessionService.MODE_STEAM, SessionDisplay.MATCH_SCREEN)
        assertFalse(SessionDisplay.gameFitAvailable(context))
        val hits = SettingsIndex.search(context, "16:9 game fit", frost = false)
        assertTrue(hits.none { it.title == R.string.display_game_fit })
        assertFalse(agentBlankListTitles().contains(context.getString(R.string.display_game_fit)))
    }

    private fun agentBlankListTitles(): Set<String> {
        val settings = AgentSettings.handle(context, JSONObject().put("op", "list")).getJSONArray("settings")
        return (0 until settings.length()).map { settings.getJSONObject(it).getString("title") }.toSet()
    }

    @Test
    fun showsGameFitInSearchOn16x9PanelWithNon16x9CustomOutput() {
        setPanel(1920, 1080)
        SessionPrefs.setResolutionChoice(context, SessionService.MODE_STEAM, "1280x800")
        assertTrue(SessionDisplay.gameFitAvailable(context))
        val entry = SettingsIndex.search(context, "16:9 game fit", frost = false)
            .single { it.title == R.string.display_game_fit }
        assertEquals(SettingsPlace.STEAM_SHEET, entry.place)
        assertTrue(agentBlankListTitles().contains(context.getString(R.string.display_game_fit)))
    }

    @Test
    fun showsGameFitInSearchOnNon16x9Panel() {
        setPanel(2400, 1080)
        SessionPrefs.setResolutionChoice(context, SessionService.MODE_STEAM, SessionDisplay.MATCH_SCREEN)
        assertTrue(SessionDisplay.gameFitAvailable(context))
        val entry = SettingsIndex.search(context, "16:9 game fit", frost = false)
            .single { it.title == R.string.display_game_fit }
        assertEquals(SettingsPlace.STEAM_SHEET, entry.place)
        assertTrue(agentBlankListTitles().contains(context.getString(R.string.display_game_fit)))
    }
}
