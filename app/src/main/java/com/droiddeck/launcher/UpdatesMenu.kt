package com.droiddeck.launcher

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.core.Downloader
import com.droiddeck.launcher.session.SessionSnapshots
import com.droiddeck.launcher.session.SessionState
import com.droiddeck.launcher.ui.UpdatesActions
import com.droiddeck.launcher.ui.UpdatesState
import com.droiddeck.launcher.update.AppUpdates
import com.droiddeck.launcher.update.SelfInstaller
import com.droiddeck.launcher.update.UpdateLink
import com.droiddeck.launcher.update.UpdateWatch
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal class UpdatesMenu(
    private val activity: Activity,
    private val ui: Handler,
    private val lookUpLink: (Runnable) -> Unit = { Thread(it, "app-update-link").start() },
    private val refresh: (Context) -> AppUpdates.Catalog = AppUpdates::refresh,
    private val runCheck: (Runnable) -> Unit = { Thread(it, "app-updates").start() },
    private val runDownload: (Runnable) -> Unit = downloadExecutor::execute,
    private val runInstall: (Runnable) -> Unit = { Thread(it, "app-update-install").start() },
    private val downloadApk: (Context, AppUpdates.Apk, Downloader.Cancellation, (Int) -> Unit) -> File = SelfInstaller::download,
    private val clearApk: (Context, AppUpdates.Apk) -> Unit = SelfInstaller::clearDownload,
    private val installApk: (Context, File, (Int) -> Unit) -> Unit = { context, file, onSession ->
        SelfInstaller.install(context, file, onSession = onSession)
    },
    private val canInstall: (Context) -> Boolean = SelfInstaller::canInstall,
) {
    private data class DownloadTarget(val release: AppUpdates.Release, val apk: AppUpdates.Apk)

    private class ApkLease(val name: String) {
        private var released = false

        init {
            SelfInstaller.retainApk(name)
        }

        fun release() {
            synchronized(this) {
                if (released) return
                released = true
            }
            SelfInstaller.releaseApk(name)
        }
    }

    private class ActiveDownload(
        val initialApk: AppUpdates.Apk,
        @Volatile var target: DownloadTarget,
        val cancellation: Downloader.Cancellation = Downloader.Cancellation(),
    ) {
        @Volatile var cleanupQueued = false
        private val leaseLock = Any()
        private val workerLeases = ArrayList<ApkLease>(2)
        private var handoffLease: ApkLease? = null
        private var handoffDisabled = false

        init {
            workerLeases.add(ApkLease(initialApk.name))
        }

        fun rotateTarget(next: DownloadTarget): Boolean {
            val superseded = synchronized(leaseLock) {
                if (cancellation.asBoolean) return false
                if (workerLeases.none { it.name == next.apk.name }) workerLeases.add(ApkLease(next.apk.name))
                val toRelease = if (next.apk.name != initialApk.name) {
                    val found = workerLeases.filter { it.name == initialApk.name }
                    workerLeases.removeAll { it.name == initialApk.name }
                    found
                } else emptyList()
                target = next
                toRelease
            }
            superseded.forEach { it.release() }
            return true
        }

        fun pauseAndLease(): Pair<DownloadTarget, ApkLease> {
            val (snapshot, lease, oldHandoff) = synchronized(leaseLock) {
                cancellation.cancel()
                handoffDisabled = true
                val currentHandoff = handoffLease
                handoffLease = null
                val current = target
                Triple(current, ApkLease(current.apk.name), currentHandoff)
            }
            oldHandoff?.release()
            return snapshot to lease
        }

        fun acquireHandoff(fileName: String): ApkLease? = synchronized(leaseLock) {
            if (handoffDisabled) return null
            val lease = ApkLease(fileName)
            handoffLease = lease
            lease
        }

        fun disableAndReleaseHandoff() {
            val lease = synchronized(leaseLock) {
                handoffDisabled = true
                val current = handoffLease
                handoffLease = null
                current
            }
            lease?.release()
        }

        fun releaseWorkerLeases() {
            val copy = synchronized(leaseLock) {
                val list = workerLeases.toList()
                workerLeases.clear()
                list
            }
            copy.forEach { it.release() }
        }
    }

    private data class PausedDownload(val target: DownloadTarget, val percent: Int, val lease: ApkLease)

    var catalog by mutableStateOf<AppUpdates.Catalog?>(null)
    var follow by mutableStateOf(AppUpdates.Follow(AppUpdates.Channel.STABLE))
    var checking by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    private val stageState = mutableStateOf<String?>(null)
    var stage: String?
        get() = stageState.value
        set(value) { stageState.value = value; if (value == null) ui.post(::openWaitingLink) }
    var percent by mutableIntStateOf(-1)
    private var percentApkName: String? = null
    var askPermission by mutableStateOf(false)
    private var activeDownload by mutableStateOf<ActiveDownload?>(null)
    private var pausedDownload by mutableStateOf<PausedDownload?>(null)
    private var downloadRelease by mutableStateOf<AppUpdates.Release?>(null)
    private var pending: AppUpdates.Release? = null
    private data class SaveStateWarning(val file: File, val commit: String, val slots: Set<String>)
    private val saveStateWarningState = mutableStateOf<SaveStateWarning?>(null)
    private var saveStateWarningLease: ApkLease? = null
    private var saveStateWarning: SaveStateWarning?
        get() = saveStateWarningState.value
        set(value) { saveStateWarningState.value = value; if (value == null) ui.post(::openWaitingLink) }
    private var lastCheck = 0L
    private var started = false
    private var resumed = false
    private var pendingConfirm: Intent? = null
    private var linked: UpdateLink? = null
    private var request = 0
    private var downloadToken = 0
    @Volatile private var session = -1

    fun state() = UpdatesState(
        catalog, follow, checking, error, stage, percent, askPermission,
        saveStatesAtRisk = saveStateWarning?.slots?.size ?: 0,
        downloading = activeDownload != null,
        paused = pausedDownload != null,
        downloadRelease = downloadRelease,
    )

    fun actions() = UpdatesActions(
        onCheck = { check(force = true) },
        onFollow = ::pick,
        onInstall = ::install,
        onPauseDownload = ::pauseDownload,
        onResumeDownload = ::resumeDownload,
        onCancelDownload = ::cancelDownload,
        onAllowInstalls = {
            askPermission = false
            runCatching { activity.startActivity(SelfInstaller.permissionIntent(activity)) }
                .onFailure { error = activity.getString(R.string.upd_unknown_apps_failed); pending = null }
        },
        onDismissPermission = { askPermission = false; pending = null },
        onConfirmSaveStateLoss = {
            saveStateWarning?.let { warning ->
                val lease = saveStateWarningLease
                saveStateWarningLease = null
                saveStateWarning = null
                try {
                    installDownloaded(warning.file, warning.commit, warning.slots)
                } finally {
                    lease?.release()
                }
            }
        },
        onDismissSaveStateWarning = {
            saveStateWarningLease?.release()
            saveStateWarningLease = null
            saveStateWarning = null
        },
        onSeen = { r -> UpdateWatch.seen(activity, r) },
    )

    val hasUpdate: Boolean get() = AppUpdates.hasUpdate(catalog, follow)

    fun onResume() {
        resumed = true
        pendingConfirm?.let { confirm ->
            pendingConfirm = null
            launchConfirm(confirm)
            return
        }
        pending?.let { r ->
            if (canInstall(activity)) {
                pending = null
                if (pausedDownload != null) resumeDownload() else install(r)
            }
        }
        if (!SessionState.running) check(force = false)
    }

    fun onPause() {
        resumed = false
    }

    private fun launchConfirm(safe: Intent) {
        if (runCatching { activity.startActivity(safe) }.isFailure) {
            stage = null
            error = activity.getString(R.string.upd_not_offered)
        }
    }

    fun check(force: Boolean) {
        if (checking || (stage != null && pausedDownload == null) || saveStateWarning != null) return
        val now = System.currentTimeMillis()
        if (!force && now - lastCheck < 60_000) return
        lastCheck = now
        val id = ++request
        checking = true
        runCheck {
            val result = runCatching { refresh(activity) }
            ui.post {
                if (id != request) return@post
                checking = false
                if ((stage != null && pausedDownload == null) || saveStateWarning != null) return@post
                result.onSuccess {
                    catalog = it
                    if (pausedDownload == null) follow = AppUpdates.follow(activity, it)
                    error = null
                }.onFailure { if (force) error = activity.getString(R.string.upd_couldnt_check, it.message ?: it.javaClass.simpleName) }
            }
        }
    }

    /** Follows the linked build and installs it, after reading the newest catalog so a test link gets the PR's latest push. */
    fun open(link: UpdateLink) {
        // A link that arrives during an install waits for it, so an install the user started is never replaced.
        request++
        checking = false
        if (started && saveStateWarning == null && pausedDownload != null) clearPausedDownload()
        if (!started || stage != null || saveStateWarning != null) { linked = link; return }
        linked = null
        pending = null
        askPermission = false
        val id = request
        checking = true
        error = null
        lookUpLink {
            val result = runCatching { refresh(activity) }
            ui.post {
                if (id != request || activity.isFinishing || activity.isDestroyed) return@post
                checking = false
                val fresh = result.getOrElse {
                    error = activity.getString(R.string.upd_couldnt_check, it.message ?: it.javaClass.simpleName)
                    return@post
                }
                catalog = fresh
                lastCheck = System.currentTimeMillis()
                if (stage != null || saveStateWarning != null) { linked = link; return@post }
                val target = link.find(fresh)
                if (target == null) {
                    // An ended test keeps its own page in the Updates tab.
                    if (link is UpdateLink.Test) choose(link.follow())
                    else error = activity.getString(R.string.upd_link_missing, link.build)
                    return@post
                }
                choose(link.follow())
                when {
                    AppUpdates.isRunning(target) -> Unit
                    !AppUpdates.installed().updatable -> error = activity.getString(R.string.upd_signed_detail)
                    else -> install(target)
                }
            }
        }
    }

    private fun openWaitingLink() {
        if (stage == null && saveStateWarning == null) linked?.let { linked = null; open(it) }
    }

    /** A channel the user picks ends a link still being looked up, so the link cannot override it. */
    private fun pick(f: AppUpdates.Follow) {
        request++
        checking = false
        linked = null
        if (activeDownload != null && f != follow) return
        if (f != follow && pausedDownload != null) clearPausedDownload()
        choose(f)
    }

    private fun choose(f: AppUpdates.Follow) {
        AppUpdates.setFollow(activity, f)
        UpdateWatch.sync(activity, f, catalog?.let { AppUpdates.release(it, f) })
        follow = f
        error = null
    }

    private fun install(r: AppUpdates.Release) {
        if (stage != null || saveStateWarning != null) return
        val apk = r.apk ?: run { error = activity.getString(R.string.upd_no_download); return }
        AppUpdates.installBlock(r)?.let { error = it.message(activity); return }
        if (sessionBlocksInstall()) return
        if (!canInstall(activity)) { pending = r; askPermission = true; return }
        startDownload(r, apk, initialPercent = 0)
    }

    private fun pauseDownload() {
        val active = activeDownload ?: return
        downloadToken++
        val (snapshot, pausedLease) = active.pauseAndLease()
        val pausedPercent = if (percentApkName == snapshot.apk.name) percent else 0
        percent = pausedPercent
        percentApkName = snapshot.apk.name
        activeDownload = null
        pausedDownload = PausedDownload(snapshot, pausedPercent, pausedLease)
        downloadRelease = snapshot.release
        error = null
        stage = activity.getString(R.string.upd_stage_paused)
    }

    private fun resumeDownload() {
        val paused = pausedDownload ?: return
        if (activeDownload != null || saveStateWarning != null) return
        AppUpdates.installBlock(paused.target.release)?.let {
            clearPausedDownload()
            error = it.message(activity)
            return
        }
        if (SessionState.running || SessionState.savingSnapshot) {
            error = activity.getString(R.string.upd_stop_first)
            return
        }
        if (!canInstall(activity)) {
            pending = paused.target.release
            askPermission = true
            return
        }
        startDownload(paused.target.release, paused.target.apk, initialPercent = paused.percent.coerceAtLeast(0))
    }

    private fun clearIfUnprotected(apk: AppUpdates.Apk) {
        if (SelfInstaller.isApkProtected(apk.name)) return
        runCatching { clearApk(activity, apk) }
    }

    private fun cancelDownload() {
        val active = activeDownload
        val paused = pausedDownload
        if (active == null && paused == null) return
        downloadToken++
        activeDownload = null
        pausedDownload = null
        downloadRelease = null
        percentApkName = null
        pending = null
        askPermission = false
        error = null
        percent = -1
        percentApkName = null
        if (active != null) {
            active.cleanupQueued = true
            active.cancellation.cancel()
            active.disableAndReleaseHandoff()
            // Queue cleanup behind the active task so it runs after unwind or late completion without racing Downloader.
            runDownload {
                val currentApk = active.target.apk
                clearIfUnprotected(active.initialApk)
                if (currentApk.name != active.initialApk.name) clearIfUnprotected(currentApk)
            }
        } else if (paused != null) {
            paused.lease.release()
            runDownload { clearIfUnprotected(paused.target.apk) }
        }
        stage = null
    }

    private fun clearPausedDownload() {
        val paused = pausedDownload ?: return
        downloadToken++
        pausedDownload = null
        downloadRelease = null
        percentApkName = null
        pending = null
        askPermission = false
        percent = -1
        percentApkName = null
        paused.lease.release()
        stage = null
        runDownload { clearIfUnprotected(paused.target.apk) }
    }

    private fun startDownload(r: AppUpdates.Release, apk: AppUpdates.Apk, initialPercent: Int) {
        request++
        checking = false
        val id = ++downloadToken
        val previousPaused = pausedDownload
        val active = ActiveDownload(apk, DownloadTarget(r, apk))
        activeDownload = active
        pausedDownload = null
        previousPaused?.lease?.release()
        downloadRelease = r
        error = null
        pendingConfirm = null
        session = -1
        percent = initialPercent
        percentApkName = apk.name
        stage = activity.getString(R.string.upd_stage_downloading)
        runDownload {
            val initialApk = active.initialApk
            try {
                val (file, commit) = try {
                    downloadApk(activity, initialApk, active.cancellation) { pct ->
                        ui.post {
                            if (id == downloadToken) {
                                percent = pct
                                percentApkName = initialApk.name
                            }
                        }
                    } to r.commit
                } catch (e: IOException) {
                    if (active.cancellation.asBoolean) throw CancellationException()
                    // Each push replaces a test build's APK, so a list read before the push names a file that is gone.
                    if (r.pr <= 0) throw e
                    val fresh = runCatching { refresh(activity) }.getOrNull() ?: throw e
                    val newer = fresh.tests.firstOrNull { it.tag == r.tag && it.apk?.url != initialApk.url } ?: throw e
                    val newerApk = newer.apk ?: throw e
                    if (!active.rotateTarget(DownloadTarget(newer, newerApk))) throw CancellationException()
                    ui.post {
                        if (id == downloadToken) {
                            catalog = fresh
                            downloadRelease = newer
                            percent = 0
                            percentApkName = newerApk.name
                        }
                    }
                    downloadApk(activity, newerApk, active.cancellation) { pct ->
                        ui.post {
                            if (id == downloadToken) {
                                percent = pct
                                percentApkName = newerApk.name
                            }
                        }
                    } to newer.commit
                }
                val handoffLease = active.acquireHandoff(file.name) ?: return@runDownload
                val posted = ui.post {
                    try {
                        if (id != downloadToken) return@post
                        activeDownload = null
                        downloadRelease = null
                        installDownloaded(file, commit)
                    } finally {
                        handoffLease.release()
                    }
                }
                if (!posted) handoffLease.release()
            } catch (_: CancellationException) {
            } catch (e: Throwable) {
                ui.post {
                    if (id != downloadToken) return@post
                    activeDownload = null
                    downloadRelease = null
                    percent = -1
                    percentApkName = null
                    stage = null
                    error = e.message ?: activity.getString(R.string.upd_failed)
                }
            } finally {
                active.releaseWorkerLeases()
                if (active.target.apk.name != initialApk.name && active.cancellation.asBoolean && !active.cleanupQueued) {
                    clearIfUnprotected(initialApk)
                }
            }
        }
    }

    private fun sessionBlocksInstall(): Boolean {
        if (!SessionState.running && !SessionState.savingSnapshot) return false
        stage = null
        error = activity.getString(R.string.upd_stop_first)
        return true
    }

    private fun installDownloaded(file: File, commit: String, confirmedSlots: Set<String> = emptySet()) {
        if (activity.isFinishing || activity.isDestroyed || sessionBlocksInstall()) return
        val slots = AppUpdates.saveStatesNeedingConfirmation(commit, confirmedSlots) {
            SessionSnapshots.all(activity).map { it.id }.toSet()
        }
        if (slots.isNotEmpty()) {
            val previousLease = saveStateWarningLease
            saveStateWarningLease = ApkLease(file.name)
            previousLease?.release()
            stage = null
            saveStateWarning = SaveStateWarning(file, commit, slots)
            return
        }
        val installLease = ApkLease(file.name)
        pendingConfirm = null
        stage = activity.getString(R.string.upd_stage_installing)
        percent = -1
        percentApkName = null
        runInstall {
            try {
                runCatching { installApk(activity, file) { id -> session = id } }
                    .onFailure { e -> ui.post { stage = null; error = e.message ?: activity.getString(R.string.upd_failed) } }
            } finally {
                installLease.release()
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1).let { it < 0 || it != session }) return
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    val safe = confirm?.let { SelfInstaller.safeConfirmIntent(activity, it) }
                    if (safe == null) { pendingConfirm = null; stage = null; error = activity.getString(R.string.upd_not_offered); return }
                    if (activity.isFinishing || activity.isDestroyed) { pendingConfirm = null; stage = null; return }
                    stage = activity.getString(R.string.upd_stage_confirm)
                    // Background activity launches are silently dropped on Android 10+; defer until resumed.
                    if (resumed) launchConfirm(safe) else pendingConfirm = safe
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    pendingConfirm = null
                    stage = null
                }
                else -> {
                    pendingConfirm = null
                    stage = null
                    error = SelfInstaller.describeFailure(activity, status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
                }
            }
        }
    }

    fun start() {
        catalog = AppUpdates.cached(activity)
        follow = AppUpdates.follow(activity, catalog)
        val filter = IntentFilter(SelfInstaller.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= 33) activity.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else activity.registerReceiver(receiver, filter)
        started = true
        linked?.let { linked = null; open(it) }
    }

    fun unregister() {
        request++
        downloadToken++
        activeDownload?.let {
            it.cancellation.cancel()
            it.disableAndReleaseHandoff()
        }
        activeDownload = null
        pausedDownload?.lease?.release()
        pausedDownload = null
        saveStateWarningLease?.release()
        saveStateWarningLease = null
        saveStateWarning = null
        downloadRelease = null
        percentApkName = null
        pending = null
        askPermission = false
        resumed = false
        pendingConfirm = null
        runCatching { activity.unregisterReceiver(receiver) }
    }

    companion object {
        // Shared single-threaded worker serializes download unwind, partial cleanup, and rapid pause/resume across activity instances.
        internal val downloadExecutor: ThreadPoolExecutor = ThreadPoolExecutor(
            1, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(),
        ) { runnable -> Thread(runnable, "app-update-download").apply { isDaemon = true } }.apply {
            allowCoreThreadTimeOut(true)
        }
    }
}
