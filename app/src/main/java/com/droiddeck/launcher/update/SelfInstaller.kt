package com.droiddeck.launcher.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.droiddeck.launcher.BuildConfig
import com.droiddeck.launcher.R
import com.droiddeck.launcher.core.Downloader
import com.droiddeck.launcher.core.FileUtils
import com.droiddeck.launcher.core.Hashes
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.function.BooleanSupplier

object SelfInstaller {
    const val ACTION_STATUS = "com.droiddeck.launcher.update.INSTALL_STATUS"

    private val protectedLock = Any()
    private val protectedApks = HashMap<String, Int>()

    internal fun retainApk(apkName: String) {
        synchronized(protectedLock) {
            protectedApks[apkName] = (protectedApks[apkName] ?: 0) + 1
        }
    }

    internal fun releaseApk(apkName: String) {
        synchronized(protectedLock) {
            val next = (protectedApks[apkName] ?: 0) - 1
            if (next <= 0) protectedApks.remove(apkName) else protectedApks[apkName] = next
        }
    }

    internal fun isApkProtected(apkName: String): Boolean = synchronized(protectedLock) {
        (protectedApks[apkName] ?: 0) > 0
    }

    internal fun clearProtectedApksForTest() {
        synchronized(protectedLock) { protectedApks.clear() }
    }

    private fun protectedFileNamesLocked(extraApkName: String? = null): Set<String> {
        val names = HashSet<String>((protectedApks.size + 1) * 3)
        fun add(apkName: String) {
            names.add(apkName)
            names.add("$apkName.resume.properties")
            names.add("$apkName.resume.properties.tmp")
        }
        for (name in protectedApks.keys) add(name)
        if (extraApkName != null) add(extraApkName)
        return names
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun permissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    fun download(context: Context, apk: AppUpdates.Apk, progress: (Int) -> Unit): File =
        download(context, apk, null, progress)

    fun download(
        context: Context,
        apk: AppUpdates.Apk,
        cancelled: BooleanSupplier?,
        progress: (Int) -> Unit,
    ): File = download(context, apk, cancelled, progress, ::validateDownloaded)

    private fun safeApkFile(dir: File, name: String): File? {
        if (name.isBlank() || name == "." || name == ".." || name.contains('/') || name.contains('\\') || name.contains('\u0000')) {
            return null
        }
        val file = File(dir, name)
        return if (file.parentFile == dir) file else null
    }

    private fun deleteUpdateFile(file: File) {
        val path = file.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return
        runCatching { Files.deleteIfExists(path) }
    }

    fun clearDownload(context: Context, apk: AppUpdates.Apk) {
        if (isApkProtected(apk.name)) return
        val dir = File(context.cacheDir, "updates")
        val target = safeApkFile(dir, apk.name) ?: return
        deleteUpdateFile(target)
        deleteUpdateFile(File(dir, "${apk.name}.resume.properties"))
        deleteUpdateFile(File(dir, "${apk.name}.resume.properties.tmp"))
    }

    internal fun download(
        context: Context,
        apk: AppUpdates.Apk,
        progress: (Int) -> Unit,
        validate: (Context, File, AppUpdates.Apk) -> Unit,
    ): File = download(context, apk, null, progress, validate)

    internal fun download(
        context: Context,
        apk: AppUpdates.Apk,
        cancelled: BooleanSupplier?,
        progress: (Int) -> Unit,
        validate: (Context, File, AppUpdates.Apk) -> Unit,
    ): File {
        if (cancelled?.asBoolean == true) throw CancellationException()
        val dir = File(context.cacheDir, "updates")
        val keep = synchronized(protectedLock) { protectedFileNamesLocked(apk.name) }
        dir.listFiles()?.forEach {
            if (it.name !in keep) FileUtils.delete(it)
        }
        dir.mkdirs()
        val target = safeApkFile(dir, apk.name) ?: throw IOException(context.getString(R.string.selfinst_download_failed))
        if (cachedDownloadValid(context, target, apk, validate)) {
            if (cancelled?.asBoolean == true) throw CancellationException()
            progress(100)
            return target
        }
        val ok = Downloader.downloadFile(apk.url, target, true, apk.sha256, cancelled) { f ->
            progress(if (f < 0) -1 else (f * 100).toInt())
        }
        if (cancelled?.asBoolean == true) throw CancellationException()
        if (!ok) throw IOException(context.getString(R.string.selfinst_download_failed))
        try {
            if (apk.size > 0 && target.length() != apk.size) {
                throw IOException(context.getString(R.string.selfinst_size_mismatch))
            }
            if (!apk.sha256.equals(Hashes.sha256(target), ignoreCase = true)) {
                throw IOException(context.getString(R.string.selfinst_checksum_mismatch))
            }
            validate(context, target, apk)
        } catch (e: Exception) {
            FileUtils.delete(target)
            throw e
        }
        if (cancelled?.asBoolean == true) throw CancellationException()
        return target
    }

    private fun cachedDownloadValid(
        context: Context,
        target: File,
        apk: AppUpdates.Apk,
        validate: (Context, File, AppUpdates.Apk) -> Unit,
    ): Boolean {
        if (!target.isFile || apk.sha256.isBlank()) return false
        if (apk.size > 0 && target.length() != apk.size) return false
        val actual = runCatching { Hashes.sha256(target) }
            .onFailure { FileUtils.delete(target) }
            .getOrNull() ?: return false
        if (!apk.sha256.equals(actual, ignoreCase = true)) return false
        return runCatching { validate(context, target, apk) }
            .onFailure { FileUtils.delete(target) }
            .isSuccess
    }

    private fun validateDownloaded(context: Context, file: File, apk: AppUpdates.Apk) {
        if (apk.packageName != context.packageName) {
            throw IOException(context.getString(R.string.selfinst_wrong_package, apk.packageName, context.packageName))
        }
        if (!apk.signerSha256.equals(BuildConfig.RELEASE_SIGNER, ignoreCase = true)) {
            throw IOException(context.getString(R.string.selfinst_metadata_signer))
        }
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: throw IOException(context.getString(R.string.selfinst_unreadable))
        if (info.packageName != context.packageName) {
            throw IOException(context.getString(R.string.selfinst_apk_wrong_package, info.packageName, context.packageName))
        }
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        if (code != apk.versionCode.toLong()) {
            throw IOException(context.getString(R.string.selfinst_version_mismatch, code, apk.versionCode))
        }
        if (code < BuildConfig.VERSION_CODE.toLong()) {
            throw IOException(context.getString(R.string.selfinst_downgrade, code, BuildConfig.VERSION_CODE))
        }

        val digests = archiveSignerDigests(info)
        if (digests.isEmpty()) throw IOException(context.getString(R.string.selfinst_no_signing))
        if (digests.none { it.equals(BuildConfig.RELEASE_SIGNER, ignoreCase = true) }) {
            throw IOException(context.getString(R.string.selfinst_wrong_signer))
        }
    }

    @Suppress("DEPRECATION")
    internal fun archiveSignerDigests(info: android.content.pm.PackageInfo): List<String> {
        val certs = (if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else null) ?: info.signatures
        return certs.orEmpty().map { cert ->
            MessageDigest.getInstance("SHA-256").digest(cert.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }

    fun install(context: Context, apk: File, packageName: String = context.packageName, action: String = ACTION_STATUS,
                onSession: (Int) -> Unit = {}) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            // A session that fails before commit is abandoned, so a retry doesn't leave a staged install behind.
            try {
                apk.inputStream().use { input ->
                    session.openWrite("base.apk", 0, apk.length()).use { out ->
                        input.copyTo(out, 1 shl 16)
                        session.fsync(out)
                    }
                }
            } catch (e: Exception) {
                runCatching { session.abandon() }
                throw e
            }
            val status = Intent(action).setPackage(context.packageName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            onSession(id)
            session.commit(PendingIntent.getBroadcast(context, id, status, flags).intentSender)
        }
    }

    fun safeConfirmIntent(context: Context, confirm: Intent): Intent? {
        val target = confirm.resolveActivity(context.packageManager) ?: return null
        val info = runCatching { context.packageManager.getApplicationInfo(target.packageName, 0) }.getOrNull() ?: return null
        if (info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM == 0) return null
        return Intent(confirm).setComponent(target).apply {
            flags = flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION).inv()
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun describeFailure(context: Context, status: Int, message: String?): String = when {
        message?.contains("VERSION_DOWNGRADE") == true -> context.getString(R.string.upd_fail_downgrade)
        status == PackageInstaller.STATUS_FAILURE_CONFLICT || message?.contains("UPDATE_INCOMPATIBLE") == true ->
            context.getString(R.string.upd_fail_signature)
        status == PackageInstaller.STATUS_FAILURE_STORAGE -> context.getString(R.string.upd_fail_storage)
        status == PackageInstaller.STATUS_FAILURE_ABORTED -> context.getString(R.string.upd_fail_aborted)
        else -> message?.let { context.getString(R.string.upd_fail_with_message, it) } ?: context.getString(R.string.upd_fail_generic)
    }
}
