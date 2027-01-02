package com.droiddeck.launcher

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.ResolveInfo
import android.os.Handler
import android.os.Looper
import com.droiddeck.launcher.core.Downloader
import com.droiddeck.launcher.session.SessionState
import com.droiddeck.launcher.update.AppUpdates
import com.droiddeck.launcher.update.AppUpdates.Channel
import com.droiddeck.launcher.update.AppUpdates.Follow
import com.droiddeck.launcher.update.SelfInstaller
import com.droiddeck.launcher.update.UpdateLink
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
class UpdatesMenuTest {
    private val lookups = ArrayList<Runnable>()
    private val checkTasks = ArrayList<Runnable>()
    private val downloadTasks = ArrayList<Runnable>()
    private val clearedApks = CopyOnWriteArrayList<AppUpdates.Apk>()
    private val installedFiles = CopyOnWriteArrayList<File>()
    private var installLatch = CountDownLatch(1)
    private var refreshHandler: () -> AppUpdates.Catalog = { AppUpdates.Catalog(null, null, emptyList(), 0L) }
    private var canInstallFlag = true
    private var downloadHandler: (AppUpdates.Apk, Downloader.Cancellation, (Int) -> Unit) -> File = { apk, _, _ ->
        File(activity.cacheDir, apk.name)
    }
    private lateinit var activity: Activity
    private lateinit var menu: UpdatesMenu

    @Before
    fun setUp() {
        SelfInstaller.clearProtectedApksForTest()
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        AppUpdates.setFollow(activity, Follow(Channel.STABLE))
        installLatch = CountDownLatch(1)
        menu = UpdatesMenu(
            activity = activity,
            ui = Handler(Looper.getMainLooper()),
            lookUpLink = lookups::add,
            refresh = { refreshHandler() },
            runCheck = checkTasks::add,
            runDownload = downloadTasks::add,
            runInstall = { task ->
                Thread({
                    try {
                        task.run()
                    } finally {
                        installLatch.countDown()
                    }
                }, "test-update-install").start()
            },
            downloadApk = { _, apk, cancel, progress -> downloadHandler(apk, cancel, progress) },
            clearApk = { _, apk -> clearedApks += apk },
            installApk = { _, file, onSession ->
                installedFiles += file
                onSession(1)
            },
            canInstall = { canInstallFlag },
        )
        menu.start()
    }

    @After
    fun tearDown() {
        menu.unregister()
        SelfInstaller.clearProtectedApksForTest()
    }

    private fun sampleRelease(
        name: String = "droiddeck-0.9.1.apk",
        pr: Int = 0,
        url: String = "https://example.invalid/$name",
        commit: String = "0123456789abcdef0123456789abcdef01234567",
        title: String = "DroidDeck 0.9.1",
        tag: String = if (pr > 0) "pr-$pr" else "v0.9.1",
    ): AppUpdates.Release {
        val apk = AppUpdates.Apk(
            name = name,
            url = url,
            size = 42_000_000L,
            sha256 = "a".repeat(64),
            packageName = activity.packageName,
            versionCode = BuildConfig.VERSION_CODE + 1,
            signerSha256 = BuildConfig.RELEASE_SIGNER,
        )
        return AppUpdates.Release(
            tag = tag,
            title = title,
            summary = "Fixes",
            commit = commit,
            pr = pr,
            version = if (pr > 0) null else "0.9.1",
            versionCode = apk.versionCode,
            publishedAt = 1_700_000_000_000L,
            url = "https://github.com/Droid-Deck/DroidDeck/releases/tag/$tag",
            apk = apk,
        )
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun registerSystemInstaller(): Intent {
        val pkg = "com.android.packageinstaller"
        val cls = "com.android.packageinstaller.InstallStart"
        val pm = shadowOf(activity.packageManager)
        val appInfo = ApplicationInfo().apply {
            packageName = pkg
            flags = ApplicationInfo.FLAG_SYSTEM
        }
        val actInfo = ActivityInfo().apply {
            packageName = pkg
            name = cls
            applicationInfo = appInfo
        }
        val confirm = Intent("android.content.pm.action.CONFIRM_INSTALL").setComponent(ComponentName(pkg, cls))
        pm.addResolveInfoForIntent(confirm, ResolveInfo().apply { activityInfo = actInfo })
        pm.installPackage(android.content.pm.PackageInfo().apply {
            packageName = pkg
            applicationInfo = appInfo
        })
        return confirm
    }

    private fun sendInstallStatus(sessionId: Int, status: Int, confirm: Intent? = null) {
        val broadcast = Intent(SelfInstaller.ACTION_STATUS).apply {
            setPackage(activity.packageName)
            putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
            putExtra(PackageInstaller.EXTRA_STATUS, status)
            if (confirm != null) putExtra(Intent.EXTRA_INTENT, confirm)
        }
        activity.sendBroadcast(broadcast)
        idle()
    }

    @Test
    fun aLinkThatWaitsForAnInstallOpensAfterAnOlderLookupEnds() {
        menu.open(UpdateLink.Test(1))
        menu.stage = "downloading"
        menu.open(UpdateLink.Test(2))

        lookups.removeAt(0).run()
        idle()
        assertNotEquals(Follow(Channel.TEST, 1), menu.follow)

        menu.stage = null
        idle()
        lookups.single().run()
        idle()
        assertEquals(Follow(Channel.TEST, 2), menu.follow)
    }

    @Test
    fun aChannelPickedWhileALinkWaitsWins() {
        menu.stage = "downloading"
        menu.open(UpdateLink.Test(1))
        menu.actions().onFollow(Follow(Channel.STABLE))

        menu.stage = null
        idle()
        assertTrue(lookups.isEmpty())
        assertEquals(Follow(Channel.STABLE), menu.follow)
    }

    @Test
    fun confirmationPromptWhilePausedIsDeferredUntilResume() {
        val confirm = registerSystemInstaller()
        ReflectionHelpers.setField(menu, "session", 7)
        menu.onResume()
        menu.onPause()

        sendInstallStatus(7, PackageInstaller.STATUS_PENDING_USER_ACTION, confirm)

        assertEquals(activity.getString(R.string.upd_stage_confirm), menu.stage)
        assertNull(shadowOf(activity).nextStartedActivity)

        menu.onResume()
        val launched = shadowOf(activity).nextStartedActivity
        assertNotNull(launched)
        assertEquals(confirm.component, launched.component)

        menu.onResume()
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun confirmationPromptWhileResumedStartsImmediately() {
        val confirm = registerSystemInstaller()
        ReflectionHelpers.setField(menu, "session", 9)
        menu.onResume()

        sendInstallStatus(9, PackageInstaller.STATUS_PENDING_USER_ACTION, confirm)

        val launched = shadowOf(activity).nextStartedActivity
        assertNotNull(launched)
        assertEquals(confirm.component, launched.component)
    }

    @Test
    fun failureWhileDeferredClearsPendingConfirm() {
        val confirm = registerSystemInstaller()
        ReflectionHelpers.setField(menu, "session", 11)
        menu.onPause()

        sendInstallStatus(11, PackageInstaller.STATUS_PENDING_USER_ACTION, confirm)
        assertNull(shadowOf(activity).nextStartedActivity)

        sendInstallStatus(11, PackageInstaller.STATUS_FAILURE_ABORTED)
        assertNull(menu.stage)

        menu.onResume()
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun pauseDuringDownloadPreservesPartialAndIgnoresStaleWorkerUpdates() {
        val release = sampleRelease()
        var capturedCancel: Downloader.Cancellation? = null
        var capturedProgress: ((Int) -> Unit)? = null
        downloadHandler = { _, cancel, progress ->
            capturedCancel = cancel
            capturedProgress = progress
            progress(42)
            idle()
            menu.actions().onPauseDownload()
            progress(77)
            throw IOException("socket closed")
        }

        menu.actions().onInstall(release)
        assertEquals(activity.getString(R.string.upd_stage_downloading), menu.stage)
        assertTrue(menu.state().downloading)
        assertFalse(menu.state().paused)

        downloadTasks.removeAt(0).run()
        idle()

        assertTrue(capturedCancel!!.asBoolean)
        assertNotNull(capturedProgress)
        assertEquals(activity.getString(R.string.upd_stage_paused), menu.stage)
        assertFalse(menu.state().downloading)
        assertTrue(menu.state().paused)
        assertEquals(42, menu.percent)
        assertNull(menu.error)
        assertTrue(clearedApks.isEmpty())
        assertTrue(installedFiles.isEmpty())
    }

    @Test
    fun staleWorkerCompletionAfterPauseDoesNotInstall() {
        val release = sampleRelease()
        val downloaded = File(activity.cacheDir, release.apk!!.name)
        downloadHandler = { _, _, progress ->
            progress(60)
            idle()
            menu.actions().onPauseDownload()
            downloaded
        }

        menu.actions().onInstall(release)
        downloadTasks.removeAt(0).run()
        idle()

        assertEquals(activity.getString(R.string.upd_stage_paused), menu.stage)
        assertTrue(menu.state().paused)
        assertEquals(60, menu.percent)
        assertTrue(installedFiles.isEmpty())
    }

    @Test
    fun resumeFromPausedDownloadsAndInstalls() {
        val release = sampleRelease()
        val downloaded = File(activity.cacheDir, release.apk!!.name)
        var attempt = 0
        downloadHandler = { _, _, progress ->
            attempt++
            if (attempt == 1) {
                progress(35)
                idle()
                menu.actions().onPauseDownload()
                throw CancellationException()
            }
            progress(100)
            downloaded
        }

        menu.actions().onInstall(release)
        downloadTasks.removeAt(0).run()
        idle()
        assertTrue(menu.state().paused)
        assertEquals(35, menu.percent)

        menu.actions().onResumeDownload()
        assertEquals(activity.getString(R.string.upd_stage_downloading), menu.stage)
        assertTrue(menu.state().downloading)
        assertFalse(menu.state().paused)
        assertEquals(35, menu.percent)

        downloadTasks.removeAt(0).run()
        idle()

        assertEquals(activity.getString(R.string.upd_stage_installing), menu.stage)
        assertFalse(menu.state().downloading)
        assertFalse(menu.state().paused)
        assertNull(menu.error)
        assertTrue(installLatch.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(downloaded), installedFiles.toList())
    }

    @Test
    fun cancelDuringDownloadQueuesCleanupAfterWorkerExitsAndOpensWaitingLink() {
        val release = sampleRelease()
        var capturedCancel: Downloader.Cancellation? = null
        var clearedBeforeExit = false
        downloadHandler = { _, cancel, progress ->
            capturedCancel = cancel
            progress(25)
            idle()
            menu.open(UpdateLink.Test(42))
            menu.actions().onCancelDownload()
            clearedBeforeExit = clearedApks.isNotEmpty()
            throw CancellationException()
        }

        menu.actions().onInstall(release)
        downloadTasks.removeAt(0).run()
        assertFalse(clearedBeforeExit)
        assertEquals(1, downloadTasks.size)
        downloadTasks.removeAt(0).run()
        idle()

        assertTrue(capturedCancel!!.asBoolean)
        assertEquals(listOf(release.apk!!), clearedApks.toList())
        assertNull(menu.stage)
        assertFalse(menu.state().downloading)
        assertFalse(menu.state().paused)
        assertEquals(-1, menu.percent)
        assertNull(menu.error)
        assertEquals(1, lookups.size)
    }

    @Test
    fun cancelAfterWorkerFinishesBeforeLooperDrainsDeletesApkAndSkipsInstall() {
        val release = sampleRelease()
        val downloaded = File(activity.cacheDir, release.apk!!.name)
        downloadHandler = { _, _, progress ->
            progress(100)
            downloaded
        }

        menu.actions().onInstall(release)
        downloadTasks.removeAt(0).run()

        menu.actions().onCancelDownload()
        assertEquals(1, downloadTasks.size)
        downloadTasks.removeAt(0).run()
        idle()

        assertEquals(listOf(release.apk!!), clearedApks.toList())
        assertTrue(installedFiles.isEmpty())
        assertNull(menu.stage)
        assertFalse(menu.state().downloading)
        assertFalse(menu.state().paused)
        assertNull(menu.error)
    }

    @Test
    fun checkStillRunsWhileADownloadIsPaused() {
        downloadHandler = { _, _, progress ->
            progress(50)
            idle()
            menu.actions().onPauseDownload()
            throw CancellationException()
        }
        menu.actions().onInstall(sampleRelease())
        downloadTasks.removeAt(0).run()
        idle()
        checkTasks.clear()
        val fresh = AppUpdates.Catalog(null, null, emptyList(), 1L)
        refreshHandler = { fresh }

        menu.check(force = true)
        checkTasks.removeAt(0).run()
        idle()

        assertEquals(fresh, menu.catalog)
        assertTrue(menu.state().paused)
    }

    @Test
    fun checkWhilePausedKeepsFollowAlignedWithPausedTarget() {
        val stable = sampleRelease()
        downloadHandler = { _, _, progress ->
            progress(50)
            idle()
            menu.actions().onPauseDownload()
            throw CancellationException()
        }
        menu.actions().onInstall(stable)
        downloadTasks.removeAt(0).run()
        idle()
        checkTasks.clear()
        AppUpdates.setFollow(activity, AppUpdates.Follow(AppUpdates.Channel.NIGHTLY))
        val fresh = AppUpdates.Catalog(stable, null, emptyList(), 1L)
        refreshHandler = { fresh }

        menu.check(force = true)
        checkTasks.removeAt(0).run()
        idle()

        assertEquals(fresh, menu.catalog)
        assertEquals(AppUpdates.Follow(AppUpdates.Channel.STABLE), menu.follow)
        assertTrue(menu.state().paused)

        menu.actions().onFollow(AppUpdates.Follow(AppUpdates.Channel.NIGHTLY))
        idle()
        assertEquals(AppUpdates.Follow(AppUpdates.Channel.NIGHTLY), menu.follow)
        assertFalse(menu.state().paused)
        assertEquals(1, downloadTasks.size)
        downloadTasks.removeAt(0).run()
        assertEquals(listOf(stable.apk!!), clearedApks.toList())
    }

    @Test
    fun cancelWhilePausedCleansPartialAndOpensWaitingLink() {
        val release = sampleRelease()
        downloadHandler = { _, _, progress ->
            progress(50)
            idle()
            menu.actions().onPauseDownload()
            throw CancellationException()
        }

        menu.actions().onInstall(release)
        downloadTasks.removeAt(0).run()
        idle()
        assertTrue(menu.state().paused)

        menu.open(UpdateLink.Test(99))
        assertTrue(lookups.isEmpty())

        menu.actions().onCancelDownload()
        idle()

        assertNull(menu.stage)
        assertFalse(menu.state().paused)
        assertEquals(-1, menu.percent)
        assertNull(menu.error)
        assertEquals(1, downloadTasks.size)
        downloadTasks.removeAt(0).run()
        assertEquals(listOf(release.apk!!), clearedApks)
        assertEquals(1, lookups.size)
    }

    @Test
    fun switchingChannelWhilePausedClearsPausedDownload() {
        val release = sampleRelease()
        downloadHandler = { _, _, progress ->
            progress(40)
            idle()
            menu.actions().onPauseDownload()
            throw CancellationException()
        }

        menu.actions().onInstall(release)
        downloadTasks.removeAt(0).run()
        idle()
        assertTrue(menu.state().paused)

        menu.actions().onFollow(Follow(Channel.STABLE))
        assertTrue(menu.state().paused)
        assertTrue(downloadTasks.isEmpty())

        menu.actions().onFollow(Follow(Channel.NIGHTLY))
        idle()

        assertEquals(Follow(Channel.NIGHTLY), menu.follow)
        assertNull(menu.stage)
        assertFalse(menu.state().paused)
        assertEquals(-1, menu.percent)
        assertNull(menu.error)
        assertEquals(1, downloadTasks.size)
        downloadTasks.removeAt(0).run()
        assertEquals(listOf(release.apk!!), clearedApks)
    }

    @Test
    fun pauseAndCancelAreIgnoredDuringInstallingStage() {
        val release = sampleRelease()
        val downloaded = File(activity.cacheDir, release.apk!!.name)
        downloadHandler = { _, _, _ -> downloaded }

        menu.actions().onInstall(release)
        downloadTasks.removeAt(0).run()
        idle()

        assertEquals(activity.getString(R.string.upd_stage_installing), menu.stage)
        assertFalse(menu.state().downloading)
        assertFalse(menu.state().paused)

        menu.actions().onPauseDownload()
        menu.actions().onCancelDownload()
        idle()

        assertEquals(activity.getString(R.string.upd_stage_installing), menu.stage)
        assertNull(menu.error)
        assertTrue(clearedApks.isEmpty())
        assertTrue(installLatch.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun resumeWhileSessionRunningStaysPausedWithError() {
        val release = sampleRelease()
        downloadHandler = { _, _, progress ->
            progress(20)
            idle()
            menu.actions().onPauseDownload()
            throw CancellationException()
        }

        menu.actions().onInstall(release)
        downloadTasks.removeAt(0).run()
        idle()

        val previousRunning = SessionState.running
        SessionState.running = true
        try {
            menu.actions().onResumeDownload()
            assertTrue(menu.state().paused)
            assertEquals(activity.getString(R.string.upd_stage_paused), menu.stage)
            assertEquals(activity.getString(R.string.upd_stop_first), menu.error)
            assertTrue(downloadTasks.isEmpty())
        } finally {
            SessionState.running = previousRunning
        }
    }

    @Test
    fun resumeRequestsInstallPermissionAndContinuesOnReturn() {
        val release = sampleRelease()
        downloadHandler = { _, _, progress ->
            progress(30)
            idle()
            menu.actions().onPauseDownload()
            throw CancellationException()
        }

        menu.actions().onInstall(release)
        downloadTasks.removeAt(0).run()
        idle()

        canInstallFlag = false
        menu.actions().onResumeDownload()
        assertTrue(menu.askPermission)
        assertTrue(menu.state().paused)
        assertTrue(downloadTasks.isEmpty())

        canInstallFlag = true
        menu.onResume()
        assertEquals(activity.getString(R.string.upd_stage_downloading), menu.stage)
        assertTrue(menu.state().downloading)
        assertFalse(menu.state().paused)
        assertEquals(1, downloadTasks.size)
    }

    @Test
    fun unregisterCancelsActiveDownloadWithoutDeletingPartial() {
        val release = sampleRelease()
        var capturedCancel: Downloader.Cancellation? = null
        downloadHandler = { _, cancel, _ ->
            capturedCancel = cancel
            menu.unregister()
            throw IOException("disconnected")
        }

        menu.actions().onInstall(release)
        downloadTasks.removeAt(0).run()
        idle()

        assertTrue(capturedCancel!!.asBoolean)
        assertTrue(clearedApks.isEmpty())
        assertTrue(installedFiles.isEmpty())
        assertNull(menu.error)
    }

    @Test
    fun switchingChannelDuringActiveDownloadKeepsFollowAlignedWithDownload() {
        val release = sampleRelease()
        val followDuringDownload = AtomicReference<Follow>()
        downloadHandler = { _, _, progress ->
            progress(45)
            idle()
            menu.actions().onFollow(Follow(Channel.NIGHTLY))
            followDuringDownload.set(menu.follow)
            menu.actions().onPauseDownload()
            throw CancellationException()
        }

        menu.actions().onInstall(release)
        downloadTasks.removeAt(0).run()
        idle()

        assertEquals(Follow(Channel.STABLE), followDuringDownload.get())
        assertEquals(Follow(Channel.STABLE), menu.follow)
        assertTrue(menu.state().paused)
        assertEquals(release, menu.state().downloadRelease)
        assertEquals(45, menu.percent)

        menu.actions().onFollow(Follow(Channel.NIGHTLY))
        idle()
        assertEquals(Follow(Channel.NIGHTLY), menu.follow)
        assertFalse(menu.state().paused)
        assertNull(menu.state().downloadRelease)
        assertNull(menu.stage)
        downloadTasks.removeAt(0).run()
        assertEquals(listOf(release.apk!!), clearedApks.toList())
    }

    @Test
    fun rapidPauseResumeCancelSequenceEndsIdleAndCleansPartial() {
        val release = sampleRelease()
        var attempt = 0
        val cancelStates = CopyOnWriteArrayList<Boolean>()
        downloadHandler = { _, cancel, progress ->
            attempt++
            if (attempt == 1) {
                progress(20)
                idle()
                menu.actions().onPauseDownload()
                menu.actions().onResumeDownload()
                menu.actions().onCancelDownload()
                cancelStates += cancel.asBoolean
                throw CancellationException()
            }
            cancelStates += cancel.asBoolean
            throw CancellationException()
        }

        menu.actions().onInstall(release)
        while (downloadTasks.isNotEmpty()) downloadTasks.removeAt(0).run()
        idle()

        assertEquals(listOf(true, true), cancelStates.toList())
        assertNull(menu.stage)
        assertFalse(menu.state().downloading)
        assertFalse(menu.state().paused)
        assertNull(menu.state().downloadRelease)
        assertEquals(-1, menu.percent)
        assertNull(menu.error)
        assertEquals(listOf(release.apk!!), clearedApks.toList())
        assertTrue(installedFiles.isEmpty())
    }

    @Test
    fun prBuildRetriesRotatedApkOnIoErrorAndCleansBothOnCancel() {
        val oldRelease = sampleRelease(name = "pr-4092-old.apk", pr = 4092, url = "https://example.invalid/old.apk")
        val newRelease = sampleRelease(name = "pr-4092-new.apk", pr = 4092, url = "https://example.invalid/new.apk")
        var refreshes = 0
        refreshHandler = {
            refreshes++
            AppUpdates.Catalog(null, null, listOf(newRelease), 0L)
        }
        val downloaded = File(activity.cacheDir, newRelease.apk!!.name)
        downloadHandler = { apk, _, progress ->
            if (apk.url == oldRelease.apk!!.url) throw IOException("404")
            progress(100)
            downloaded
        }

        menu.actions().onInstall(oldRelease)
        downloadTasks.removeAt(0).run()
        idle()

        assertEquals(1, refreshes)
        assertTrue(installLatch.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(downloaded), installedFiles.toList())

        lateinit var menu2: UpdatesMenu
        menu2 = UpdatesMenu(
            activity = activity,
            ui = Handler(Looper.getMainLooper()),
            lookUpLink = lookups::add,
            refresh = { AppUpdates.Catalog(null, null, listOf(newRelease), 0L) },
            runDownload = downloadTasks::add,
            downloadApk = { _, apk, _, _ ->
                if (apk.url == oldRelease.apk!!.url) throw IOException("404")
                menu2.actions().onCancelDownload()
                throw CancellationException()
            },
            clearApk = { _, apk -> clearedApks += apk },
            installApk = { _, _, _ -> },
            canInstall = { true },
        )
        menu2.start()
        menu2.actions().onInstall(oldRelease)
        while (downloadTasks.isNotEmpty()) downloadTasks.removeAt(0).run()
        idle()

        assertEquals(listOf(oldRelease.apk!!, newRelease.apk!!), clearedApks.toList())
    }

    @Test
    fun prBuildDoesNotRefreshOrRetryWhenCancelledWithIoError() {
        val prRelease = sampleRelease(name = "pr-4092-old.apk", pr = 4092, url = "https://example.invalid/old.apk")
        var refreshes = 0
        refreshHandler = {
            refreshes++
            AppUpdates.Catalog(null, null, emptyList(), 0L)
        }
        downloadHandler = { _, _, _ ->
            menu.actions().onPauseDownload()
            throw IOException("aborted")
        }

        menu.actions().onInstall(prRelease)
        downloadTasks.removeAt(0).run()
        idle()

        assertEquals(0, refreshes)
        assertTrue(menu.state().paused)
        assertNull(menu.error)
    }

    @Test
    fun defaultDownloadExecutorIsSharedAcrossActivityInstances() {
        val first = UpdatesMenu(activity, Handler(Looper.getMainLooper()))
        val second = UpdatesMenu(activity, Handler(Looper.getMainLooper()))
        val firstRun = ReflectionHelpers.getField<Any>(first, "runDownload")
        val secondRun = ReflectionHelpers.getField<Any>(second, "runDownload")
        assertEquals(firstRun, secondRun)
        assertSame(UpdatesMenu.downloadExecutor, UpdatesMenu.downloadExecutor)
    }

    @Test
    fun inFlightCheckFinishingDuringDownloadOrPauseDoesNotOverwriteFollowOrTarget() {
        val stableRelease = sampleRelease(name = "stable-0.9.1.apk")
        val previewRelease = sampleRelease(
            name = "preview-new.apk",
            commit = "fedcba9876543210fedcba9876543210fedcba98",
            title = "Latest Preview",
            tag = "preview-latest",
        )
        refreshHandler = { AppUpdates.Catalog(stable = null, preview = previewRelease, tests = emptyList(), checkedAt = 100L) }

        menu.check(force = true)
        assertTrue(menu.checking)
        assertEquals(1, checkTasks.size)

        downloadHandler = { _, _, progress ->
            progress(30)
            idle()
            checkTasks.removeAt(0).run()
            idle()
            menu.actions().onPauseDownload()
            throw CancellationException()
        }

        menu.actions().onInstall(stableRelease)
        assertFalse(menu.checking)
        downloadTasks.removeAt(0).run()
        idle()

        assertEquals(Follow(Channel.STABLE), menu.follow)
        assertNull(menu.catalog)
        assertTrue(menu.state().paused)
        assertEquals(stableRelease, menu.state().downloadRelease)
        assertNull(menu.error)
    }

    @Test
    fun historicalPreviewBuildDownloadExposesThatHistoricalReleaseInState() {
        val latest = sampleRelease(
            name = "preview-latest.apk",
            commit = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            title = "Latest Preview",
            tag = "preview-2",
        )
        val older = sampleRelease(
            name = "preview-older.apk",
            commit = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            title = "Older Preview Rollback",
            tag = "preview-1",
        )
        menu.catalog = AppUpdates.Catalog(
            stable = null,
            preview = latest,
            tests = emptyList(),
            checkedAt = 100L,
            previews = listOf(latest, older),
        )
        menu.actions().onFollow(Follow(Channel.NIGHTLY))

        val releaseDuringDownload = AtomicReference<AppUpdates.Release?>()
        downloadHandler = { _, _, progress ->
            progress(55)
            idle()
            releaseDuringDownload.set(menu.state().downloadRelease)
            menu.actions().onPauseDownload()
            throw CancellationException()
        }

        menu.actions().onInstall(older)
        downloadTasks.removeAt(0).run()
        idle()

        assertEquals(older, releaseDuringDownload.get())
        assertTrue(menu.state().paused)
        assertEquals(older, menu.state().downloadRelease)
    }

    @Test
    fun prRotationThenPauseCapturesConsistentRotatedReleaseAndApkOnResume() {
        val oldRelease = sampleRelease(name = "pr-4092-old.apk", pr = 4092, url = "https://example.invalid/old.apk")
        val newRelease = sampleRelease(
            name = "pr-4092-new.apk",
            pr = 4092,
            url = "https://example.invalid/new.apk",
            commit = "9999999999999999999999999999999999999999",
            title = "PR 4092 updated",
        )
        refreshHandler = { AppUpdates.Catalog(null, null, listOf(newRelease), 0L) }
        val requestedApks = CopyOnWriteArrayList<AppUpdates.Apk>()
        var rotatedAttempt = 0
        val downloaded = File(activity.cacheDir, newRelease.apk!!.name)
        downloadHandler = { apk, _, progress ->
            requestedApks += apk
            if (apk.url == oldRelease.apk!!.url) throw IOException("404")
            rotatedAttempt++
            if (rotatedAttempt == 1) {
                progress(33)
                idle()
                menu.actions().onPauseDownload()
                throw CancellationException()
            }
            progress(100)
            downloaded
        }

        menu.actions().onInstall(oldRelease)
        downloadTasks.removeAt(0).run()
        idle()

        assertTrue(menu.state().paused)
        assertEquals(newRelease, menu.state().downloadRelease)

        menu.actions().onResumeDownload()
        downloadTasks.removeAt(0).run()
        idle()

        assertEquals(listOf(oldRelease.apk!!, newRelease.apk!!, newRelease.apk!!), requestedApks.toList())
        assertTrue(installLatch.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(downloaded), installedFiles.toList())
    }

    @Test
    fun checkCompletingWhileSaveStateWarningIsOpenClearsCheckingWithoutApplyingCatalog() {
        val originalCatalog = AppUpdates.Catalog(sampleRelease(name = "old.apk"), null, emptyList(), 100L)
        val refreshedCatalog = AppUpdates.Catalog(sampleRelease(name = "new.apk"), null, emptyList(), 200L)
        menu.catalog = originalCatalog
        refreshHandler = { refreshedCatalog }

        menu.check(force = true)
        assertTrue(menu.checking)
        assertEquals(1, checkTasks.size)

        val warningClass = UpdatesMenu::class.java.declaredClasses.first { it.simpleName == "SaveStateWarning" }
        val ctor = warningClass.getDeclaredConstructor(File::class.java, String::class.java, Set::class.java)
        ctor.isAccessible = true
        val warning = ctor.newInstance(File(activity.cacheDir, "old.apk"), "0123456789abcdef0123456789abcdef01234567", setOf("slot-1"))
        val warningSetter = UpdatesMenu::class.java.getDeclaredMethod("setSaveStateWarning", warningClass)
        warningSetter.isAccessible = true
        warningSetter.invoke(menu, warning)

        checkTasks.removeAt(0).run()
        idle()

        assertFalse(menu.checking)
        assertEquals(originalCatalog, menu.catalog)
        menu.actions().onDismissSaveStateWarning()
        assertFalse(menu.checking)
        menu.check(force = true)
        assertTrue(menu.checking)
        assertEquals(1, checkTasks.size)
    }

    @Test
    fun cancellingPausedMenuDoesNotDeleteSharedApkOwnedByAnotherMenusHandoffOrInstall() {
        val sharedRelease = sampleRelease(name = "shared-0.9.1.apk")
        val sharedApk = sharedRelease.apk!!
        val downloaded = File(activity.cacheDir, sharedApk.name)
        val sharedDownloadQueue = ArrayList<Runnable>()
        val installQueue = ArrayList<Runnable>()
        val cleared = CopyOnWriteArrayList<AppUpdates.Apk>()
        val installed = CopyOnWriteArrayList<File>()

        lateinit var menuA: UpdatesMenu
        menuA = UpdatesMenu(
            activity = activity,
            ui = Handler(Looper.getMainLooper()),
            runDownload = sharedDownloadQueue::add,
            runInstall = installQueue::add,
            downloadApk = { _, _, _, progress ->
                progress(30)
                idle()
                menuA.actions().onPauseDownload()
                throw CancellationException()
            },
            clearApk = { _, apk -> cleared += apk },
            installApk = { _, file, _ -> installed += file },
            canInstall = { true },
        )
        val menuB = UpdatesMenu(
            activity = activity,
            ui = Handler(Looper.getMainLooper()),
            runDownload = sharedDownloadQueue::add,
            runInstall = installQueue::add,
            downloadApk = { _, _, _, progress ->
                progress(100)
                downloaded
            },
            clearApk = { _, apk -> cleared += apk },
            installApk = { _, file, _ -> installed += file },
            canInstall = { true },
        )
        menuA.start()
        menuB.start()
        try {
            menuA.actions().onInstall(sharedRelease)
            sharedDownloadQueue.removeAt(0).run()
            idle()
            assertTrue(menuA.state().paused)
            assertTrue(SelfInstaller.isApkProtected(sharedApk.name))

            menuB.actions().onInstall(sharedRelease)
            sharedDownloadQueue.removeAt(0).run()

            menuA.actions().onCancelDownload()
            assertEquals(1, sharedDownloadQueue.size)
            sharedDownloadQueue.removeAt(0).run()
            assertTrue("Expected shared APK cleanup to be skipped during B handoff", cleared.isEmpty())
            assertTrue(SelfInstaller.isApkProtected(sharedApk.name))

            idle()
            assertEquals(1, installQueue.size)
            assertTrue("Expected shared APK to stay protected until installer consumes it", SelfInstaller.isApkProtected(sharedApk.name))

            installQueue.removeAt(0).run()
            assertEquals(listOf(downloaded), installed.toList())
            assertFalse(SelfInstaller.isApkProtected(sharedApk.name))
        } finally {
            menuA.unregister()
            menuB.unregister()
        }
    }

    @Test
    fun pauseAfterPrRotationBeforeUiResetDoesNotCarryOldPercentAndCleansSupersededApk() {
        val oldRelease = sampleRelease(name = "pr-4092-old.apk", pr = 4092, url = "https://example.invalid/old.apk")
        val newRelease = sampleRelease(
            name = "pr-4092-new.apk",
            pr = 4092,
            url = "https://example.invalid/new.apk",
            commit = "9999999999999999999999999999999999999999",
            title = "PR 4092 updated",
        )
        refreshHandler = { AppUpdates.Catalog(null, null, listOf(newRelease), 0L) }
        downloadHandler = { apk, _, progress ->
            if (apk.url == oldRelease.apk!!.url) {
                progress(42)
                idle()
                throw IOException("404")
            }
            assertFalse("Expected superseded APK lease released before retry download", SelfInstaller.isApkProtected(oldRelease.apk!!.name))
            menu.actions().onPauseDownload()
            throw CancellationException()
        }

        menu.actions().onInstall(oldRelease)
        downloadTasks.removeAt(0).run()
        idle()

        assertTrue(menu.state().paused)
        assertEquals(newRelease, menu.state().downloadRelease)
        assertEquals(0, menu.percent)
        assertTrue(downloadTasks.isEmpty())
        assertEquals(listOf(oldRelease.apk!!), clearedApks.toList())
        assertTrue(SelfInstaller.isApkProtected(newRelease.apk!!.name))

        menu.actions().onCancelDownload()
        downloadTasks.removeAt(0).run()
        assertEquals(listOf(oldRelease.apk!!, newRelease.apk!!), clearedApks.toList())
        assertFalse(SelfInstaller.isApkProtected(newRelease.apk!!.name))
    }
}
