package com.droiddeck.launcher.mods

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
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
     * Deletes what [site] keeps: its profile, or without profiles the cookies its address is sent and the data it
     * stored. A profile that a web view still holds is deleted by [retry] once the view is gone, at the latest when
     * DroidDeck next opens the Mods tab.
     */
    fun forget(context: Context, site: OwnSite) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            pending(context, pending(context) + site.id)
            retry(context)
        } else {
            clearShared(site.home)
        }
    }

    /** Deletes the profiles of removed sites that a web view held. */
    fun retry(context: Context) {
        val ids = pending(context)
        if (ids.isEmpty() || !WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        // deleteProfile throws while a web view still uses the profile.
        pending(context, ids.filterTo(mutableSetOf()) { runCatching { ProfileStore.getInstance().deleteProfile(name(it)) }.isFailure })
    }

    /** Ids of removed sites whose profile is not deleted yet, which a new site must not take. */
    fun pending(context: Context): Set<String> = prefs(context).getStringSet(PENDING, null).orEmpty()

    private fun pending(context: Context, ids: Set<String>) {
        prefs(context).edit().putStringSet(PENDING, ids.toSet()).apply()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("mod_sites", Context.MODE_PRIVATE)

    private const val PENDING = "profiles_to_delete"

    /** The shared cookie store has no per-site delete: each cookie the home page is sent is set again as expired. */
    private fun clearShared(home: String) {
        val uri = URI(home)
        val host = uri.host ?: return
        val origin = "${uri.scheme}://${uri.authority}"
        val cookies = CookieManager.getInstance()
        for (url in setOf("$origin/", home)) {
            val names = cookies.getCookie(url)?.split(';')?.map { it.substringBefore('=').trim() }?.filter { it.isNotEmpty() }.orEmpty()
            for (n in names.toSet()) {
                cookies.setCookie(url, "$n=; Max-Age=0; Path=/")
                cookies.setCookie(url, "$n=; Max-Age=0; Path=/; Domain=${host.removePrefix("www.")}")
            }
        }
        cookies.flush()
        WebStorage.getInstance().deleteOrigin(origin)
    }
}
