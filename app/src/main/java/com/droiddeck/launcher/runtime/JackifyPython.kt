package com.droiddeck.launcher.runtime

import android.content.Context
import com.droiddeck.launcher.R
import com.droiddeck.launcher.core.Downloader
import com.droiddeck.launcher.core.FileUtils
import com.droiddeck.launcher.core.TarZst
import java.io.File

/**
 * The x86-64 Python that Jackify runs on. Its AppImage has the packages but not Python itself, for which it takes the
 * system's, and they need 3.10 or later; the x86-64 system files FEX uses have 3.9. `droiddeck-jackify` puts this one
 * first on Jackify's PATH.
 */
internal object JackifyPython {
    private const val GUEST_DIR = "opt/jackify-python"
    private const val ASSET = "cpython-3.12.16%2B20261215-x86_64-unknown-linux-gnu-install_only_stripped.tar.gz"
    private const val URL = "https://github.com/astral-sh/python-build-standalone/releases/download/20261215/$ASSET"
    private const val SHA256 = "482ab7e324d42b0701f9ae88a8a86e9591b84a9a89d69e91d760796474609aad"

    private fun dir(context: Context) = File(LinuxRuntime.rootDir(context), GUEST_DIR)

    internal fun ready(dir: File): Boolean = FileUtils.readString(File(dir, "sha256"))?.trim() == SHA256

    /** Downloads and unpacks it unless it is there. Returns a problem to show, or null. */
    @Synchronized
    fun ensure(context: Context, onProgress: (String, Int) -> Unit = { _, _ -> }): String? {
        val dir = dir(context)
        if (ready(dir)) return null
        val download = File(File(context.cacheDir, "user-apps").apply { mkdirs() }, "jackify-python.tar.gz")
        val label = context.getString(R.string.user_apps_downloading, "Python")
        // The partial file stays for the next try; its checksum is known.
        if (!Downloader.downloadFile(URL, download, true, SHA256) { f -> onProgress(label, if (f < 0) -1 else Math.round(f * 100f)) }) {
            return context.getString(R.string.user_apps_download_failed)
        }
        try {
            return if (unpack(download, dir)) null else context.getString(R.string.jackify_python_failed)
        } finally {
            download.delete()
        }
    }

    internal fun unpack(archive: File, dir: File): Boolean {
        val staged = File(dir.parentFile, dir.name + ".new")
        FileUtils.delete(staged)
        if (!archive.inputStream().use { TarZst.extractGzip(it, staged) } || !File(staged, "python/bin/python3.12").isFile) {
            FileUtils.delete(staged)
            return false
        }
        File(staged, "sha256").writeText(SHA256)
        FileUtils.delete(dir)
        return staged.renameTo(dir)
    }

    fun remove(context: Context) {
        FileUtils.delete(dir(context))
    }
}
