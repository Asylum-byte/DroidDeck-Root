package com.droiddeck.launcher.ui

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.droiddeck.launcher.R
import com.droiddeck.launcher.mods.ModDownloads
import com.droiddeck.launcher.mods.ModsSettings
import com.droiddeck.launcher.mods.SiteProfiles
import com.droiddeck.launcher.mods.OwnSite
import com.droiddeck.launcher.mods.OwnSites
import com.droiddeck.launcher.mods.PageSession
import com.droiddeck.launcher.stores.StoreLoginActivity
import java.io.File

/** The Mods tab's key for the form that adds a site. */
internal const val ADD_SITE = "add-site"

/** The Mods tab's key for the form's own page for NSFW sites, which opens only with adult content on. */
internal const val ADD_NSFW_SITE = "add-nsfw-site"

/**
 * A form for a name and an address. Adding opens the new site's section. Sites with adult content have their own
 * page ([nsfw]), with an example that fills both in, and the main page offers it only while adult content is on.
 */
@Composable
internal fun AddModSite(modifier: Modifier, nsfw: Boolean = false) {
    val context = LocalContext.current
    val view = LocalView.current
    var name by remember(nsfw) { mutableStateOf("") }
    var typed by remember(nsfw) { mutableStateOf("") }
    val toAddress = remember { FocusRequester() }
    val address = OwnSites.address(typed)
    val host = address?.let { runCatching { java.net.URI(it).host.lowercase().removePrefix("www.") }.getOrNull() }
    val label = name.trim().ifEmpty { host ?: stringResource(R.string.mods_site_name) }
    val blocked = address != null && !ModsSettings.nsfw && (OwnSites.knownNsfw(address) || OwnSites.saved(address)?.nsfw == true)
    if (nsfw) BackHandler { ModsView.show(ADD_SITE) }
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp).testTag(if (nsfw) "mods-add-nsfw-site" else "mods-add-site")) {
        if (nsfw) Box(Modifier.testTag("mods-add-back")) { BackLink(stringResource(R.string.mods_add_site)) { ModsView.show(ADD_SITE) } }
        PageHeader(stringResource(if (nsfw) R.string.mods_add_nsfw_site else R.string.mods_add_site))
        val folder = File(ModDownloads.shownRoot(), ModDownloads.safe(label)).path
        Note(stringResource(if (nsfw) R.string.mods_add_nsfw_site_about else R.string.mods_add_site_about, folder))
        Column(Modifier.widthIn(max = 560.dp).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (nsfw) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())) {
                Text(stringResource(R.string.mods_site_example), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (preset in OwnSites.NSFW_PRESETS) TabChip(preset.name, address == preset.home, Modifier.testTag("mods-preset-${preset.id}")) {
                    name = preset.name
                    typed = preset.home
                }
            }
            AdbTextField(
                name, { name = it.take(OwnSites.NAME_MAX) }, stringResource(R.string.mods_site_name), KeyboardType.Text, ImeAction.Next,
                compact = true, modifier = Modifier.testTag("mods-site-name"), onNext = { runCatching { toAddress.requestFocus() } },
            )
            AdbTextField(
                typed, { typed = it.take(500) }, stringResource(R.string.mods_site_address), KeyboardType.Uri, ImeAction.Done,
                placeholder = "https://", compact = true, modifier = Modifier.focusRequester(toAddress).testTag("mods-site-address"), onDone = { hideKeyboard(view) },
            )
            if (typed.isNotBlank() && address == null) Small(stringResource(R.string.mods_site_address_bad), error = true)
            if (blocked) Small(stringResource(R.string.mods_site_nsfw_off), error = true)
            else if (host == "loverslab.com") Small(stringResource(R.string.mods_site_loverslab))
            Row {
                PrimaryButton(stringResource(R.string.mods_site_add), enabled = address != null && !blocked, modifier = Modifier.testTag("mods-site-add")) {
                    hideKeyboard(view)
                    OwnSites.add(context, name, typed, nsfw)?.let { ModsView.show(it.key) }
                }
            }
            if (!nsfw && ModsSettings.nsfw) SettingsRow(stringResource(R.string.mods_add_nsfw_site), stringResource(R.string.mods_add_nsfw_site_hint)) {
                SecondaryButton(stringResource(R.string.mods_add_nsfw_site), compact = true, modifier = Modifier.testTag("mods-add-nsfw")) { ModsView.show(ADD_NSFW_SITE) }
            }
        }
    }
}

private fun hideKeyboard(view: android.view.View) {
    (view.context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(view.windowToken, 0)
}

/** Name and address fields for [site]; [onDone] gets the site as saved, or null when the edit is cancelled. */
@Composable
internal fun EditOwnSite(site: OwnSite, onDone: (OwnSite?) -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    var name by remember(site.id) { mutableStateOf(site.name) }
    var typed by remember(site.id) { mutableStateOf(site.home) }
    val toAddress = remember { FocusRequester() }
    val nsfw = ModsSettings.nsfw
    val problem = OwnSites.problem(site, typed, nsfw)
    Column(Modifier.widthIn(max = 560.dp).padding(top = 8.dp, bottom = 4.dp).testTag("mods-edit-${site.id}"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AdbTextField(
            name, { name = it.take(OwnSites.NAME_MAX) }, stringResource(R.string.mods_site_name), KeyboardType.Text, ImeAction.Next,
            compact = true, modifier = Modifier.testTag("mods-edit-name"), onNext = { runCatching { toAddress.requestFocus() } },
        )
        AdbTextField(
            typed, { typed = it.take(500) }, stringResource(R.string.mods_site_address), KeyboardType.Uri, ImeAction.Done,
            placeholder = "https://", compact = true, modifier = Modifier.focusRequester(toAddress).testTag("mods-edit-address"), onDone = { hideKeyboard(view) },
        )
        when (problem) {
            OwnSites.Problem.BAD_ADDRESS -> Small(stringResource(R.string.mods_site_address_bad), error = true)
            OwnSites.Problem.TAKEN -> Small(stringResource(R.string.mods_site_taken, OwnSites.saved(typed)?.name.orEmpty()), error = true)
            OwnSites.Problem.NSFW_OFF -> Small(stringResource(R.string.mods_site_nsfw_off), error = true)
            null -> {}
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(stringResource(R.string.mods_site_save), enabled = problem == null, modifier = Modifier.testTag("mods-edit-save")) {
                hideKeyboard(view)
                onDone(OwnSites.edit(context, site, name, typed, nsfw) ?: return@PrimaryButton)
            }
            SecondaryButton(stringResource(R.string.common_cancel), modifier = Modifier.testTag("mods-edit-cancel")) { onDone(null) }
        }
    }
}

/** One of the user's own sites in a web view. Its downloads go through [ModDownloads], signed in as the page is. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun OwnSiteSection(site: OwnSite, modifier: Modifier) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    // The web view outlives a rename, so its downloads go to the folder of the site as it is now.
    val now by rememberUpdatedState(site)
    var editing by remember(site.id) { mutableStateOf(false) }
    var web by remember(site.id) { mutableStateOf<WebView?>(null) }
    var canGoBack by remember(site.id) { mutableStateOf(false) }
    var stopped by remember(site.id) { mutableStateOf(false) }
    var generation by remember(site.id) { mutableIntStateOf(0) }
    var loaded by remember(site.id) { mutableFloatStateOf(1f) }
    BackHandler(enabled = canGoBack && !stopped) { web?.goBack() }
    Column(modifier.testTag("mods-own-${site.id}")) {
        Row(
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        ) {
            Text(site.name, fontSize = if (LocalNarrowPane.current) 20.sp else 24.sp, fontWeight = FontWeight.Bold, color = colors.onBackground,
                maxLines = 1, modifier = Modifier.padding(end = 4.dp))
            if (canGoBack && !stopped) SecondaryButton(stringResource(R.string.mods_site_back), compact = true, modifier = Modifier.testTag("mods-site-back")) { web?.goBack() }
            SecondaryButton(stringResource(R.string.mods_site_home), compact = true, modifier = Modifier.testTag("mods-site-home")) {
                if (stopped) {
                    ModsView.pages[site.id] = site.home
                    stopped = false
                    generation++
                } else web?.loadUrl(site.home)
            }
            SecondaryButton(stringResource(R.string.mods_site_reload), compact = true, modifier = Modifier.testTag("mods-site-reload")) {
                if (stopped) {
                    stopped = false
                    generation++
                } else web?.reload()
            }
            SecondaryButton(stringResource(R.string.mods_site_browser), compact = true, modifier = Modifier.testTag("mods-site-browser")) {
                openUrl(context, web?.url ?: ModsView.pages[site.id] ?: site.home)
            }
            SecondaryButton(stringResource(R.string.mods_site_edit), compact = true, modifier = Modifier.testTag("mods-site-edit")) { editing = !editing }
            key(site.id) {
                ConfirmButton(stringResource(R.string.mods_site_remove), stringResource(R.string.mods_site_remove_confirm), compact = true) {
                    ModsView.pages.remove(site.id)
                    OwnSites.remove(context, site)
                    ModsView.show(ModsSection.listed().first())
                }
            }
        }
        if (editing) EditOwnSite(site) { edited ->
            editing = false
            if (edited != null && !OwnSites.sameHost(edited.home, site.home)) {
                ModsView.pages[site.id] = edited.home
                if (!stopped) web?.loadUrl(edited.home)
            }
        }
        DownloadStatus(stringResource(R.string.mods_site_where, OwnSites.folder(ModDownloads.shownRoot(), site).path), bounded = true)
        if (loaded < 1f && !stopped) LinearProgressIndicator(progress = { loaded }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp))
        Box(Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp)) {
            val background = colors.background.toArgb()
            if (stopped) Note(stringResource(R.string.mods_site_stopped))
            else key(site.id, generation) {
                AndroidView(factory = { ctx ->
                    WebView(ctx).apply {
                        // A profile has to be set before the web view does anything else.
                        val cookies = runCatching { SiteProfiles.attach(this, site) }.getOrElse { CookieManager.getInstance() }
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        setBackgroundColor(background)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.setSupportMultipleWindows(false)
                        // Some sign-in pages turn away Android's web view by its user agent; DroidDeck's store sign-ins send Chrome's.
                        settings.userAgentString = StoreLoginActivity.chromeUserAgent(settings.userAgentString)
                        cookies.setAcceptCookie(true)
                        cookies.setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            // Only web pages open here; other schemes, such as intent: and market:, would reach other apps.
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                request.url.scheme?.lowercase() !in setOf("http", "https")

                            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                                canGoBack = view.canGoBack()
                                if (url.startsWith("http")) ModsView.pages[site.id] = url
                            }

                            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                // Returning false would end DroidDeck along with the page.
                                stopped = true
                                return true
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView, newProgress: Int) {
                                loaded = newProgress / 100f
                            }
                        }
                        setDownloadListener { url, agent, disposition, mime, _ ->
                            if (!URLUtil.isNetworkUrl(url)) {
                                ModDownloads.tell(ctx.getString(R.string.mods_site_cannot_save))
                                return@setDownloadListener
                            }
                            val file = URLUtil.guessFileName(url, disposition, mime)
                            val started = ModDownloads.startFromPage(ctx, now, url, file, PageSession(agent ?: settings.userAgentString, this.url) { cookies.getCookie(it) })
                            if (!started) Toast.makeText(ctx, ctx.getString(R.string.mods_already_queued, file), Toast.LENGTH_LONG).show()
                        }
                        web = this
                        loadUrl(ModsView.pages[site.id] ?: site.home)
                    }
                }, modifier = Modifier.fillMaxSize(), onRelease = { view ->
                    runCatching { SiteProfiles.cookies(view).flush() }
                    if (web === view) web = null
                    view.destroy()
                })
            }
        }
    }
}
