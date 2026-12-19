package app.focusfilter.core

/**
 * `require extension firefox-nightly`: that browser may only be used while the Focus Filter extension is running in it and
 * allowed in private windows, shown by heartbeats the extension sends to this app (over the phone's own loopback address).
 * Pure rules here; the server and the block screen are in the Android layer.
 */
object ExtGuard {
    /**
     * Short names for the protected browsers (SUITE-SPEC §10: on the Pixel, Firefox and Edge, the browsers that run the
     * extension). Anything else is taken as a package name. `quetta` still loads, but it is no longer checked: its
     * heartbeat can't be told apart from any other Chromium browser's, so it is treated like an unprotected browser.
     */
    val aliases = mapOf(
        "firefox-nightly" to "org.mozilla.fenix", "nightly" to "org.mozilla.fenix",
        "firefox" to "org.mozilla.firefox", "firefox-beta" to "org.mozilla.firefox_beta",
        "edge" to "com.microsoft.emmx", "edge-beta" to "com.microsoft.emmx.beta", "edge-dev" to "com.microsoft.emmx.dev",
        "edge-canary" to "com.microsoft.emmx.canary", "quetta" to "net.quetta.browser"
    )

    /** A browser the extension is known to run in on Android, for the browser picker. */
    data class Known(val label: String, val alias: String, val pkg: String, val chromium: Boolean)
    val known = listOf(
        Known("Firefox Nightly", "firefox-nightly", "org.mozilla.fenix", false),
        Known("Firefox Beta", "firefox-beta", "org.mozilla.firefox_beta", false),
        Known("Firefox", "firefox", "org.mozilla.firefox", false),
        Known("Microsoft Edge", "edge", "com.microsoft.emmx", true),
        Known("Microsoft Edge Beta", "edge-beta", "com.microsoft.emmx.beta", true),
        Known("Microsoft Edge Dev", "edge-dev", "com.microsoft.emmx.dev", true),
        Known("Microsoft Edge Canary", "edge-canary", "com.microsoft.emmx.canary", true)
    )

    /** Chrome on Android: it can't run extensions, so it is never a protected browser (SUITE-SPEC §10). */
    const val CHROME = "com.android.chrome"
    val chromePkgs = setOf(CHROME, "com.chrome.beta", "com.chrome.dev", "com.chrome.canary")

    /** The browsers the Pixel checks: Firefox and Edge (every channel). Every other browser is unprotected. */
    fun isProtected(pkg: String): Boolean = known.any { it.pkg == pkg }

    /**
     * Other installed protected browsers whose heartbeat looks the same as [pkg]'s (Edge and Edge Beta both say "EdgA"):
     * a heartbeat can't say which of them sent it, so while one of these is installed, [pkg] can't be shown to be running
     * the extension and stays blocked. Otherwise an Edge Beta with the extension would let an Edge without it through.
     */
    fun sharesHeartbeatWith(pkg: String, installed: Set<String>): List<String> {
        val ch = channelFor(pkg) ?: return emptyList()
        return installed.filter { it != pkg && channelFor(it) == ch }.sorted()
    }
    fun knownFor(pkg: String): Known? = known.firstOrNull { it.pkg == pkg }

    /** Apps that show web pages for other apps' sign-in, payment and store flows: never treated as "web content" by `require browser`. */
    val webExempt = setOf(
        "com.google.android.gms", "com.android.vending", "com.google.android.packageinstaller", "com.android.packageinstaller",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.android.settings", "com.android.systemui", "android"
    )

    /** Whether a window or view class is a web view or a custom tab (a page shown inside another app). */
    fun isWebClass(cls: String?): Boolean {
        val c = (cls ?: "").lowercase()
        return c == "android.webkit.webview" || c.endsWith(".webview") && c.contains("webkit") || c.contains("customtab") || c.contains("externalappbrowser")
    }

    /** True when a visible web view is somewhere in the screen's node tree (looks at no more than [limit] nodes). */
    fun hasWebView(root: NodeView, limit: Int = 600): Boolean {
        var seen = 0
        fun walk(n: NodeView, depth: Int): Boolean {
            if (seen++ > limit || depth > 40) return false
            if (isWebClass(n.className)) return true
            for (i in 0 until n.childCount) { val c = n.child(i) ?: continue; if (walk(c, depth + 1)) return true }
            return false
        }
        return walk(root, 0)
    }
    const val STALE_MS = 45_000L
    /** Chromium service workers sleep between alarms, so their heartbeat may be older before it counts as missing. */
    const val STALE_CHROMIUM_MS = 90_000L
    fun staleFor(channel: String?): Long = if (channel == "edge" || channel == "chromium") STALE_CHROMIUM_MS else STALE_MS
    const val GRACE_MS = 6_000L
    const val GRACE_WINDOW_MS = 3 * 60_000L

    data class Beat(val at: Long, val privateAllowed: Boolean, val extVersion: String = "")

    const val FIX_MS = 60_000L
    const val FIX_COOLDOWN_MS = 10 * 60_000L

    /**
     * The one way back in when the extension is missing, turned off, not responding or not allowed in private windows:
     * every one of those is fixed inside the blocked browser, so the browser gets [FIX_MS] to open Add-ons and put it
     * right, then no more than once every [FIX_COOLDOWN_MS].
     */
    class FixWindow {
        private var pkg: String? = null
        private var start = 0L
        private var last = Long.MIN_VALUE / 2
        fun allow(pkg: String, now: Long): Boolean {
            if (this.pkg == pkg && now - start in 0 until FIX_MS) return true
            if (now - last < FIX_COOLDOWN_MS) return false
            this.pkg = pkg; start = now; last = now
            return true
        }
    }

    /** The Firefox channel a package belongs to, or null for any other package. */
    fun channelFor(pkg: String): String? = when (pkg) {
        "org.mozilla.fenix" -> "nightly"
        "org.mozilla.firefox_beta" -> "beta"
        "org.mozilla.firefox" -> "release"
        "com.microsoft.emmx", "com.microsoft.emmx.beta", "com.microsoft.emmx.dev", "com.microsoft.emmx.canary" -> "edge"
        else -> null
    }

    /** The channel from the browser's version string ("136.0a1" nightly, "135.0b3" beta, "134.0" release). */
    fun channelOf(browserVersion: String, userAgent: String = ""): String {
        val v = browserVersion.trim().lowercase()
        val ua = userAgent.lowercase()
        return when {
            ua.contains("edga/") || ua.contains("edg/") -> "edge"
            v.isEmpty() && ua.contains("chrome/") && !ua.contains("firefox/") -> "chromium"
            Regex("\\da\\d").containsMatchIn(v) -> "nightly"
            Regex("\\db\\d").containsMatchIn(v) -> "beta"
            else -> "release"
        }
    }

    /**
     * Whether [pkg] may be used now. [beats] holds the latest heartbeat per channel; [fgSince] is when this browser came to
     * the front. A heartbeat must be recent and say the extension is allowed in private windows. A browser that was just
     * woken gets a few seconds to catch up, but only if the extension was seen in the last few minutes.
     * Only Firefox and Edge can pass: any other package (Chrome, Quetta, a package name) never does, as no heartbeat can be
     * shown to come from it. [installed] is the protected browsers installed now; one that shares [pkg]'s heartbeat also
     * stops it passing (see [sharesHeartbeatWith]).
     */
    fun ok(beats: Map<String, Beat>, pkg: String, now: Long, fgSince: Long, installed: Set<String> = emptySet()): Boolean {
        val ch = channelFor(pkg) ?: return false
        if (sharesHeartbeatWith(pkg, installed).isNotEmpty()) return false
        val b = beats[ch]
        if (b == null || !b.privateAllowed) return false
        val age = now - b.at
        val stale = staleFor(ch)
        if (age in -stale..stale) return true
        return age in 0..GRACE_WINDOW_MS && now - fgSince in 0 until GRACE_MS
    }
}
