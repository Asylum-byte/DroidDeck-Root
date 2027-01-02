package com.droiddeck.launcher.ui

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.requestFocus
import com.droiddeck.launcher.R
import com.droiddeck.launcher.update.AppUpdates
import com.droiddeck.launcher.update.AppUpdates.Channel
import com.droiddeck.launcher.update.AppUpdates.Follow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land", application = android.app.Application::class)
class UpdatesPageTest {
    @get:Rule val compose = createRobolectricComposeRule()

    private fun sampleRelease(
        tag: String = "v0.9.1",
        title: String = "DroidDeck 0.9.1",
        summary: String = "Update download controls",
        commit: String = "abcdef1234567890abcdef1234567890abcdef12",
        version: String? = "0.9.1",
        versionCode: Int = 901,
        now: Long = System.currentTimeMillis(),
    ) = AppUpdates.Release(
        tag = tag,
        title = title,
        summary = summary,
        commit = commit,
        pr = 0,
        version = version,
        versionCode = versionCode,
        publishedAt = now - 3_600_000L,
        url = "https://github.com/Droid-Deck/DroidDeck/releases/tag/$tag",
        apk = AppUpdates.Apk(
            name = "droiddeck-$tag.apk",
            url = "https://example.invalid/droiddeck-$tag.apk",
            size = 50L * 1_048_576L,
            sha256 = "0".repeat(64),
            packageName = "com.droiddeck.launcher",
            versionCode = versionCode,
            signerSha256 = "0".repeat(64),
        ),
    )

    private fun sampleCatalog(): Pair<AppUpdates.Installed, AppUpdates.Catalog> {
        val now = System.currentTimeMillis()
        val installed = AppUpdates.Installed(
            commit = "1234567890abcdef1234567890abcdef12345678",
            pr = 0,
            version = "0.9.0",
            versionCode = 900,
            updatable = true,
            committedAt = now - 5L * 86_400_000L,
        )
        val release = sampleRelease(now = now)
        return installed to AppUpdates.Catalog(stable = release, preview = release, tests = emptyList(), checkedAt = now)
    }

    private fun renderUpdates(
        updates: UpdatesState,
        actions: UpdatesActions = UpdatesActions(),
        sessionRunning: Boolean = false,
        installedOverride: AppUpdates.Installed? = null,
    ) {
        val (defaultInstalled, _) = sampleCatalog()
        val installed = installedOverride ?: defaultInstalled
        val state = FrontEndState(
            installed = "ubuntu-r1", ready = true, available = "ubuntu-r1", busy = false, stage = "", percent = 0,
            desktopInstalled = true, offlineAccount = null, frameGenLabel = "Off", romsDir = null, logsEnabled = false,
            steamGames = emptyList(), emulators = emptyList(), running = null, sessionRunning = sessionRunning,
            updates = updates,
        )
        val frontActions = FrontEndActions(
            onPlay = {}, onPlayDesktopUi = {}, onSteamGame = {}, onDesktop = {}, onEmulator = {}, onRom = {},
            onResume = {}, onSteamSettings = {}, onDesktopSettings = {}, onInstallPackage = {}, onRemovePackage = {},
            onRuntime = {}, onFrameGenPick = {}, onProtons = {}, onComponents = {}, onPerformance = {}, onRoms = {},
            onFiles = {}, onLogs = {}, onSetPhantomProcessLimit = { _, _ -> }, updates = actions,
        )
        compose.setContent {
            DroidDeckTheme {
                CompositionLocalProvider(LocalFrontFocus provides FrontFocus()) {
                    FocusGlideHost {
                        UpdatesPage(state, frontActions, Modifier.fillMaxSize(), me = installed)
                    }
                }
            }
        }
    }

    private fun sendKeyToFocused(keyCode: Int) {
        compose.onRoot().performKeyPress(KeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, keyCode)))
        compose.onRoot().performKeyPress(KeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, keyCode)))
    }

    @Test
    fun downloadingControlsConfirmWithGamepadAAndLockOtherChannels() {
        val context = RuntimeEnvironment.getApplication()
        val (_, catalog) = sampleCatalog()
        var pauses = 0
        var cancels = 0
        renderUpdates(
            updates = UpdatesState(
                catalog = catalog,
                follow = Follow(Channel.STABLE),
                stage = context.getString(R.string.upd_stage_downloading),
                percent = 42,
                downloading = true,
                downloadRelease = catalog.stable,
            ),
            actions = UpdatesActions(
                onPauseDownload = { pauses++ },
                onCancelDownload = { cancels++ },
            ),
        )

        compose.onNodeWithText(context.getString(R.string.upd_preview)).assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.upd_stable)).assertIsEnabled()

        compose.onNodeWithText(context.getString(R.string.stores_dl_pause)).requestFocus()
        sendKeyToFocused(AndroidKeyEvent.KEYCODE_BUTTON_A)
        compose.onNodeWithText(context.getString(R.string.common_cancel)).requestFocus()
        sendKeyToFocused(AndroidKeyEvent.KEYCODE_BUTTON_A)
        assertEquals(1, pauses)
        assertEquals(1, cancels)
    }

    @Test
    fun pauseResumePreservesControllerFocusAcrossButtonAEnterDpadCenterAndClick() {
        val context = RuntimeEnvironment.getApplication()
        val (installed, catalog) = sampleCatalog()
        var paused by mutableStateOf(false)
        var pauses = 0
        var resumes = 0
        val frontActions = FrontEndActions(
            onPlay = {}, onPlayDesktopUi = {}, onSteamGame = {}, onDesktop = {}, onEmulator = {}, onRom = {},
            onResume = {}, onSteamSettings = {}, onDesktopSettings = {}, onInstallPackage = {}, onRemovePackage = {},
            onRuntime = {}, onFrameGenPick = {}, onProtons = {}, onComponents = {}, onPerformance = {}, onRoms = {},
            onFiles = {}, onLogs = {}, onSetPhantomProcessLimit = { _, _ -> },
            updates = UpdatesActions(
                onPauseDownload = { pauses++; paused = true },
                onResumeDownload = { resumes++; paused = false },
            ),
        )
        compose.setContent {
            val updates = UpdatesState(
                catalog = catalog,
                follow = Follow(Channel.STABLE),
                stage = context.getString(if (paused) R.string.upd_stage_paused else R.string.upd_stage_downloading),
                percent = 42,
                downloading = !paused,
                paused = paused,
                downloadRelease = catalog.stable,
            )
            val state = FrontEndState(
                installed = "ubuntu-r1", ready = true, available = "ubuntu-r1", busy = false, stage = "", percent = 0,
                desktopInstalled = true, offlineAccount = null, frameGenLabel = "Off", romsDir = null, logsEnabled = false,
                steamGames = emptyList(), emulators = emptyList(), running = null, sessionRunning = false,
                updates = updates,
            )
            DroidDeckTheme {
                CompositionLocalProvider(LocalFrontFocus provides FrontFocus()) {
                    FocusGlideHost {
                        UpdatesPage(state, frontActions, Modifier.fillMaxSize(), me = installed)
                    }
                }
            }
        }

        val pauseLabel = context.getString(R.string.stores_dl_pause)
        val resumeLabel = context.getString(R.string.stores_dl_resume)

        compose.onNodeWithText(pauseLabel).requestFocus()
        compose.onNodeWithText(pauseLabel).assertIsFocused()

        sendKeyToFocused(AndroidKeyEvent.KEYCODE_BUTTON_A)
        compose.waitForIdle()
        assertEquals(1, pauses)
        assertEquals(0, resumes)
        compose.onNodeWithText(resumeLabel).assertIsDisplayed().assertIsFocused()

        sendKeyToFocused(AndroidKeyEvent.KEYCODE_BUTTON_A)
        compose.waitForIdle()
        assertEquals(1, resumes)
        assertEquals(1, pauses)
        compose.onNodeWithText(pauseLabel).assertIsDisplayed().assertIsFocused()

        sendKeyToFocused(AndroidKeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitForIdle()
        assertEquals(2, pauses)
        compose.onNodeWithText(resumeLabel).assertIsDisplayed().assertIsFocused()

        sendKeyToFocused(AndroidKeyEvent.KEYCODE_ENTER)
        compose.waitForIdle()
        assertEquals(2, resumes)
        compose.onNodeWithText(pauseLabel).assertIsDisplayed().assertIsFocused()

        compose.onNodeWithText(pauseLabel).performClick()
        compose.waitForIdle()
        assertEquals(3, pauses)
        compose.onNodeWithText(resumeLabel).performClick()
        compose.waitForIdle()
        assertEquals(3, resumes)
    }

    @Test
    fun pausedResumeIsDisabledWhileSessionIsRunning() {
        val context = RuntimeEnvironment.getApplication()
        val (_, catalog) = sampleCatalog()
        var resumes = 0
        renderUpdates(
            updates = UpdatesState(
                catalog = catalog,
                follow = Follow(Channel.STABLE),
                stage = context.getString(R.string.upd_stage_paused),
                percent = 42,
                paused = true,
                downloadRelease = catalog.stable,
            ),
            actions = UpdatesActions(onResumeDownload = { resumes++ }),
            sessionRunning = true,
        )

        compose.onNodeWithText(context.getString(R.string.stores_dl_resume)).assertIsNotEnabled()
        assertEquals(0, resumes)
    }

    @Test
    fun historicalPreviewDownloadDisplaysActiveReleaseMetadataInsteadOfLatest() {
        val context = RuntimeEnvironment.getApplication()
        val now = System.currentTimeMillis()
        val latest = sampleRelease(
            tag = "preview-latest",
            title = "Latest preview feature",
            summary = "Newest changes",
            commit = "1111111111111111111111111111111111111111",
            version = null,
            versionCode = 905,
            now = now,
        )
        val older = sampleRelease(
            tag = "preview-older",
            title = "Historical rollback build",
            summary = "Specific older build notes",
            commit = "2222222222222222222222222222222222222222",
            version = null,
            versionCode = 902,
            now = now - 86_400_000L,
        )
        val installed = AppUpdates.Installed(
            commit = latest.commit,
            pr = 0,
            version = "0.9.0",
            versionCode = 901,
            updatable = true,
            committedAt = now,
        )
        val catalog = AppUpdates.Catalog(
            stable = null,
            preview = latest,
            tests = emptyList(),
            checkedAt = now,
            previews = listOf(latest, older),
        )
        renderUpdates(
            updates = UpdatesState(
                catalog = catalog,
                follow = Follow(Channel.NIGHTLY),
                stage = context.getString(R.string.upd_stage_paused),
                percent = 55,
                paused = true,
                downloadRelease = older,
            ),
            installedOverride = installed,
        )

        compose.onAllNodesWithText("Historical rollback build").assertCountEquals(2)
        compose.onNodeWithText("Specific older build notes").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.upd_link_commit, "2222222")).assertIsDisplayed()
    }

    @Test
    fun unfocusedTouchPauseDoesNotStealFocusAndDisabledResumeDoesNotDeferFocus() {
        val context = RuntimeEnvironment.getApplication()
        val (installed, catalog) = sampleCatalog()
        var paused by mutableStateOf(false)
        var sessionRunning by mutableStateOf(false)
        val frontActions = FrontEndActions(
            onPlay = {}, onPlayDesktopUi = {}, onSteamGame = {}, onDesktop = {}, onEmulator = {}, onRom = {},
            onResume = {}, onSteamSettings = {}, onDesktopSettings = {}, onInstallPackage = {}, onRemovePackage = {},
            onRuntime = {}, onFrameGenPick = {}, onProtons = {}, onComponents = {}, onPerformance = {}, onRoms = {},
            onFiles = {}, onLogs = {}, onSetPhantomProcessLimit = { _, _ -> },
            updates = UpdatesActions(
                onPauseDownload = { paused = true },
                onResumeDownload = { paused = false },
            ),
        )
        compose.setContent {
            val updates = UpdatesState(
                catalog = catalog,
                follow = Follow(Channel.STABLE),
                stage = context.getString(if (paused) R.string.upd_stage_paused else R.string.upd_stage_downloading),
                percent = 42,
                downloading = !paused,
                paused = paused,
                downloadRelease = catalog.stable,
            )
            val state = FrontEndState(
                installed = "ubuntu-r1", ready = true, available = "ubuntu-r1", busy = false, stage = "", percent = 0,
                desktopInstalled = true, offlineAccount = null, frameGenLabel = "Off", romsDir = null, logsEnabled = false,
                steamGames = emptyList(), emulators = emptyList(), running = null, sessionRunning = sessionRunning,
                updates = updates,
            )
            DroidDeckTheme {
                CompositionLocalProvider(LocalFrontFocus provides FrontFocus()) {
                    FocusGlideHost {
                        UpdatesPage(state, frontActions, Modifier.fillMaxSize(), me = installed)
                    }
                }
            }
        }

        val pauseLabel = context.getString(R.string.stores_dl_pause)
        val resumeLabel = context.getString(R.string.stores_dl_resume)
        val cancelLabel = context.getString(R.string.common_cancel)

        compose.onNodeWithText(cancelLabel).requestFocus()
        compose.onNodeWithText(cancelLabel).assertIsFocused()
        compose.onNodeWithText(pauseLabel).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(resumeLabel).assertIsNotFocused()
        compose.onNodeWithText(cancelLabel).assertIsFocused()

        compose.onNodeWithText(resumeLabel).performClick()
        compose.waitForIdle()
        sessionRunning = true
        compose.waitForIdle()
        compose.onNodeWithText(pauseLabel).requestFocus()
        compose.onNodeWithText(pauseLabel).assertIsFocused()
        sendKeyToFocused(AndroidKeyEvent.KEYCODE_BUTTON_A)
        compose.waitForIdle()
        compose.onNodeWithText(resumeLabel).assertIsNotEnabled()

        compose.onNodeWithText(cancelLabel).requestFocus()
        compose.onNodeWithText(cancelLabel).assertIsFocused()
        sessionRunning = false
        compose.waitForIdle()
        compose.onNodeWithText(resumeLabel).assertIsEnabled().assertIsNotFocused()
        compose.onNodeWithText(cancelLabel).assertIsFocused()
    }
}
