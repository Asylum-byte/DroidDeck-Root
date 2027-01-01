package com.droiddeck.launcher.mods

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.droiddeck.launcher.stores.WebCookies
import java.net.URI

/**
 * Where Android's web view has profiles, each site the user added keeps its sign-in in a profile of its own, so
 * removing the site signs out of it without touching the store sign-ins or the other sites.
 */
object SiteProfiles {
    internal fun name(id: String) = "mods-site-$id"

    /** Whether each site gets a profile of its own, so that removing it signs out of it. */
    fun separate(): Boolean = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)

    /** Puts [view] on [site]'s profile, before it loads anything, and gives the cookies it then uses. */
    fun attach(view: WebView, site: OwnSite): CookieManager {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return CookieManager.getInstance()
        ProfileStore.getInstance().getOrCreateProfile(name(site.id))
        WebViewCompat.setProfile(view, name(site.id))
        return WebViewCompat.getProfile(view).cookieManager
    }

    /** The cookies [view] uses. */
    fun cookies(view: WebView): CookieManager =
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) WebViewCompat.getProfile(view).cookieManager else CookieManager.getInstance()

    /**
     * Deletes what [site] keeps: its profile, or without profiles the cookies its addresses are sent and the data it
     * stored, leaving alone the domains [others], the addresses of the user's other sites, are under. A profile DroidDeck
     * opened since it started cannot be deleted until it restarts, so its cookies and stored data are deleted now and
     * [retry] deletes the profile the first time the Mods tab loads after a restart.
     */
    fun forget(context: Context, site: OwnSite, others: List<String> = emptyList()) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            pending(context, pending(context) + site.id)
            retry(context)
            if (site.id in pending(context)) runCatching { clearProfile(name(site.id)) }
        } else {
            val hosts = others.mapNotNull { runCatching { URI(it).host?.lowercase()?.removeSuffix(".") }.getOrNull() }
            for (home in addresses(site, others)) clearShared(home, hosts)
        }
    }

    /** [site]'s addresses to clear: an earlier one another of the user's sites ([others]) is now at is that site's. */
    internal fun addresses(site: OwnSite, others: List<String>): List<String> =
        (site.before + site.home).distinct().filter { a -> others.none { OwnSites.sameSite(it, a) } }

    /** Deletes the profiles of removed sites. */
    fun retry(context: Context) {
        val ids = pending(context)
        if (ids.isEmpty() || !WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        // ProfileStore.deleteProfile throws for a profile a web view uses or getOrCreateProfile loaded in this process.
        pending(context, ids.filterTo(mutableSetOf()) { runCatching { ProfileStore.getInstance().deleteProfile(name(it)) }.isFailure })
    }

    private fun clearProfile(name: String) {
        val profile = ProfileStore.getInstance().getProfile(name) ?: return
        profile.cookieManager.removeAllCookies(null)
        profile.cookieManager.flush()
        profile.webStorage.deleteAllData()
    }

    /** Ids of removed sites whose profile is not deleted yet, which a new site must not take. */
    fun pending(context: Context): Set<String> = prefs(context).getStringSet(PENDING, null).orEmpty()

    private fun pending(context: Context, ids: Set<String>) {
        prefs(context).edit().putStringSet(PENDING, ids.toSet()).apply()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("mod_sites", Context.MODE_PRIVATE)

    private const val PENDING = "profiles_to_delete"

    /** The shared cookie store has no per-site delete: each cookie the home page is sent is set again as expired. */
    private fun clearShared(home: String, others: List<String>) {
        val uri = URI(home)
        if (uri.host == null) return
        val origin = "${uri.scheme}://${uri.authority}"
        val cookies = CookieManager.getInstance()
        for (url in setOf("$origin/", home)) {
            for (line in expiredShared(cookies.getCookie(url), url, others)) cookies.setCookie(url, line)
        }
        cookies.flush()
        WebStorage.getInstance().deleteOrigin(origin)
    }

    /**
     * Expired copies of the cookies [header] lists for [url]. A cookie is replaced only by one with the same name, domain
     * and path, so each is set at every path from `/` to [url]'s, with and without the closing slash, for the host and for
     * each domain above it, where a site's sign-in may be kept for all its subdomains. That also ends such a sign-in for
     * the domain's other subdomains, so a domain one of [others], the hosts of the user's other sites, is under is left
     * alone, the host's own included: only its host-only cookies, which no other host is sent, are then expired. The web
     * view refuses a cookie for a public suffix such as `co.uk`, so those lines change nothing.
     */
    internal fun expiredShared(header: String?, url: String, others: List<String> = emptyList()): List<String> {
        val host = URI(url).host?.lowercase()?.removeSuffix(".") ?: return emptyList()
        if (host in others) return emptyList()
        val paths = WebCookies.scopes(url, listOf("/")).flatMap { if (it == "/") listOf(it) else listOf(it, "$it/") }
        val shared = others.none { it.endsWith(".$host") }
        val own = WebCookies.expired(header, host, paths).filter { shared || "; Domain=" !in it }
        val above = parents(host).filter { d -> others.none { it == d || it.endsWith(".$d") } }
        return (own + above.flatMap { WebCookies.expired(header, it, paths) }).distinct()
    }

    /** The domains above [host] with at least two labels, none for an IP address. */
    internal fun parents(host: String): List<String> {
        if (':' in host || host.all { it.isDigit() || it == '.' }) return emptyList()
        val labels = host.split('.')
        return (1 until labels.size - 1).map { labels.drop(it).joinToString(".") }
    }
}
