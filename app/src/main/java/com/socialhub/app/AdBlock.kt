package com.socialhub.app

import android.content.Context
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Network-level ad/tracker blocking for the WebViews.
 *
 * - Works only on the device: no server, nothing is sent anywhere.
 * - Blocks sub-requests (scripts, images, frames, XHR) to domains on a list.
 *   It never blocks the main page itself, and never injects code into pages.
 * - The big list (assets/blocklist.txt) is downloaded at build time by the GitHub workflow
 *   from StevenBlack/hosts (MIT license). If it is missing, a small built-in list is used.
 * - It cannot remove "first-party" ads served from the site's own domain
 *   (for example promoted posts inside Reddit's own feed).
 */
object AdBlock {
    @Volatile
    var enabled: Boolean = true

    /** Number of requests blocked since the app started (shown in Settings). */
    val blocked = AtomicInteger(0)

    private val builtin: Set<String> = setOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "google-analytics.com",
        "adnxs.com",
        "taboola.com",
        "outbrain.com",
        "criteo.com",
        "criteo.net",
        "scorecardresearch.com",
        "amazon-adsystem.com",
        "moatads.com",
        "adsrvr.org",
        "rubiconproject.com",
        "pubmatic.com",
        "openx.net",
        "casalemedia.com",
        "smartadserver.com",
        "ads.twitter.com",
        "ads-api.twitter.com",
        "ads.tiktok.com",
        "analytics.tiktok.com",
        "an.facebook.com",
        "ads.reddit.com",
        "events.redditmedia.com",
        "ads.youtube.com",
    )

    @Volatile
    private var hosts: Set<String> = builtin

    /** Loads the big list from assets in the background. Safe to call more than once. */
    suspend fun load(context: Context) {
        val loaded = withContext(Dispatchers.IO) { readList(context) }
        if (loaded != null) hosts = loaded
    }

    private fun readList(context: Context): Set<String>? = try {
        val set = HashSet<String>(builtin)
        context.assets.open("blocklist.txt").bufferedReader().useLines { lines ->
            lines.forEach { line ->
                val h = line.trim().lowercase()
                if (h.isNotEmpty() && !h.startsWith("#")) set.add(h)
            }
        }
        set
    } catch (e: Exception) {
        null
    }

    /**
     * True if [host] or any parent domain (down to the second-level domain) is on the list.
     * "a.b.example.com" is checked as a.b.example.com, b.example.com, example.com.
     */
    fun shouldBlock(host: String?): Boolean {
        if (!enabled || host == null) return false
        val list = hosts
        var h = host.lowercase()
        while (true) {
            if (list.contains(h)) {
                blocked.incrementAndGet()
                return true
            }
            val dot = h.indexOf('.')
            // stop before the bare top-level domain ("com")
            if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false
            h = h.substring(dot + 1)
        }
    }

    fun blockedResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
}
