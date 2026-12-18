package app.focusfilter.mobile

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import app.focusfilter.core.AppReview
import app.focusfilter.core.Change
import app.focusfilter.core.Features
import app.focusfilter.core.Json
import app.focusfilter.core.Packages
import app.focusfilter.core.Review
import app.focusfilter.core.Settings
import app.focusfilter.core.aiReady
import app.focusfilter.core.localAi
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * The optional AI app review. When it is switched on and a key is set, the NAME and package name of apps, plus three facts
 * the phone itself knows (Android's category for the app, where it was installed from, whether it is a web browser),
 * are sent to Anthropic's API, and the answer decides whether each app is allowed.
 * The address is fixed in code, so the key can only ever be sent to Anthropic.
 */
object AppReviewer {
    private const val ENDPOINT = "https://api.anthropic.com/v1/messages"
    private const val BACKOFF_MS = 60_000L
    private const val PREFS = "ai_review"

    private val executor = Executors.newSingleThreadExecutor()
    private val inFlight = HashSet<String>()
    private var lastFailAt = -BACKOFF_MS
    private var failCount = 0
    private const val MAX_BACKOFF_MS = 6 * 60 * 60_000L
    /** Automatic AI calls allowed per day; "Check my apps now" is never limited by this. */
    const val AUTO_CAP = 30
    private const val DEBOUNCE_MS = 30_000L
    private val pendingOnly = HashSet<String>()
    private var debounceScheduled = false
    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    /** Waits longer after each failure in a row: 1 min, 2, 4 … up to 6 hours. */
    private fun backoffMs(): Long = minOf(BACKOFF_MS shl minOf(maxOf(failCount - 1, 0), 9), MAX_BACKOFF_MS)
    private fun noteFail() { synchronized(this) { lastFailAt = SystemClock.elapsedRealtime(); failCount++ } }
    private fun noteOk() { synchronized(this) { failCount = 0 } }

    private fun today() = java.time.LocalDate.now().toString()
    fun callsToday(ctx: Context): Int = p(ctx).getInt("calls:" + today(), 0)
    private fun countCall(ctx: Context) {
        val e = p(ctx).edit()
        for (k in p(ctx).all.keys) if (k.startsWith("calls:") && k != "calls:" + today()) e.remove(k)
        e.putInt("calls:" + today(), callsToday(ctx) + 1).apply()
    }
    /** "3 of 30 automatic checks used today" */
    fun budgetText(ctx: Context) = "${callsToday(ctx)} of $AUTO_CAP automatic checks used today"
    fun waitingText(): String? = synchronized(this) {
        if (failCount == 0) null else {
            val left = backoffMs() - (SystemClock.elapsedRealtime() - lastFailAt)
            if (left <= 0) null else "Last check failed; trying again in about ${(left + 59_999) / 60_000} min"
        }
    }
    private val reviewableCache = HashMap<String, Boolean>()

    /** Pre-installed apps the phone needs to stay usable (calls, texts, settings, installers). Never reviewed, never blocked by the review. */
    private val essentialPackages = setOf(
        "com.android.settings", "com.google.android.settings", "com.android.systemui", "android",
        "com.android.phone", "com.android.server.telecom", "com.android.emergency", "com.google.android.dialer", "com.android.dialer",
        "com.google.android.contacts", "com.android.contacts", "com.google.android.apps.messaging", "com.android.mms",
        "com.android.vending", "com.google.android.gms", "com.google.android.gsf",
        "com.google.android.permissioncontroller", "com.android.permissioncontroller",
        "com.google.android.packageinstaller", "com.android.packageinstaller", "com.google.android.apps.nexuslauncher"
    )

    /** Pre-installed apps that are real distractions even if they have never been updated. */
    private val knownPreinstalled = setOf(
        "com.android.chrome", "com.google.android.youtube", "com.google.android.googlequicksearchbox",
        "com.google.android.apps.youtube.music", "com.google.android.videos", "com.google.android.apps.tachyon"
    )

    private fun dynamicEssentials(ctx: Context): Set<String> {
        val set = HashSet<String>()
        try { (ctx.getSystemService(Context.TELECOM_SERVICE) as android.telecom.TelecomManager).defaultDialerPackage?.let { set.add(it) } } catch (e: Exception) {}
        try { android.provider.Telephony.Sms.getDefaultSmsPackage(ctx)?.let { set.add(it) } } catch (e: Exception) {}
        try {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            ctx.packageManager.queryIntentActivities(home, 0).forEach { set.add(it.activityInfo.packageName) }
            ctx.packageManager.queryIntentServices(Intent("android.view.InputMethod"), 0).forEach { set.add(it.serviceInfo.packageName) }
        } catch (e: Exception) {}
        return set
    }

    /**
     * Apps with a launcher icon, other than this one and the essentials above. Ordinary installs are reviewed.
     * Pre-installed apps are reviewed only when they have been updated from the Play Store (Chrome, YouTube, Google
     * and the like) or are on a short list of known distractions; the rest of the phone's own apps are left alone.
     */
    @Synchronized
    fun isReviewable(ctx: Context, pkg: String): Boolean {
        if (pkg == ctx.packageName || pkg == Packages.INSTAGRAM || pkg == Packages.SNAPCHAT || pkg == Packages.INSTAGRAM_LITE) return false
        if (pkg in essentialPackages) return false
        reviewableCache[pkg]?.let { return it }
        val ok = try {
            val ai = ctx.packageManager.getApplicationInfo(pkg, 0)
            val system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val updated = (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            ctx.packageManager.getLaunchIntentForPackage(pkg) != null && pkg !in dynamicEssentials(ctx) &&
                (!system || updated || pkg in knownPreinstalled)
        } catch (e: Exception) {
            return false // not remembered: a lookup that failed once may work next time
        }
        reviewableCache[pkg] = ok
        return ok
    }

    fun firstInstall(ctx: Context, pkg: String): Long = try {
        ctx.packageManager.getPackageInfo(pkg, 0).firstInstallTime
    } catch (e: Exception) {
        0L
    }

    fun label(ctx: Context, pkg: String): String = try {
        ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    /** What the phone itself knows about each app: Android's category, where it came from, and whether it is a browser. */
    private fun hintsFor(ctx: Context, pkgs: List<String>): Map<String, String> {
        val pm = ctx.packageManager
        val browsers: Set<String> = try {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse("http://www.example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
            pm.queryIntentActivities(i, 0).map { it.activityInfo.packageName }.toSet()
        } catch (e: Exception) {
            emptySet()
        }
        return pkgs.associateWith { pkg ->
            val parts = ArrayList<String>()
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    val name = when (pm.getApplicationInfo(pkg, 0).category) {
                        ApplicationInfo.CATEGORY_GAME -> "game"
                        ApplicationInfo.CATEGORY_AUDIO -> "music or audio"
                        ApplicationInfo.CATEGORY_VIDEO -> "video"
                        ApplicationInfo.CATEGORY_IMAGE -> "photos"
                        ApplicationInfo.CATEGORY_SOCIAL -> "social"
                        ApplicationInfo.CATEGORY_NEWS -> "news"
                        ApplicationInfo.CATEGORY_MAPS -> "maps or navigation"
                        ApplicationInfo.CATEGORY_PRODUCTIVITY -> "productivity"
                        else -> null
                    }
                    if (name != null) parts.add("category: $name")
                }
            } catch (e: Exception) {
                // no category known
            }
            if (pkg in browsers) parts.add("web browser")
            try {
                @Suppress("DEPRECATION")
                val installer = if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(pkg).installingPackageName else pm.getInstallerPackageName(pkg)
                parts.add(
                    when (installer) {
                        null -> "installed from an unknown source"
                        "com.android.vending" -> "installed from Google Play"
                        "org.fdroid.fdroid" -> "installed from F-Droid"
                        else -> "installed by $installer"
                    }
                )
            } catch (e: Exception) {
                // unknown
            }
            parts.joinToString("; ")
        }
    }

    private fun allReviewable(ctx: Context): List<Pair<String, String>> {
        val i = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        return ctx.packageManager.queryIntentActivities(i, 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { isReviewable(ctx, it) }
            .map { it to label(ctx, it) }
    }

    /**
     * Reviews apps that have no decision yet: just [only] when given (an app that was opened), otherwise every
     * installed app. Runs in the background; the block screen updates when it finishes.
     */
    fun reviewAsync(ctx: Context, only: Set<String>? = null, force: Boolean = false) {
        val app = ctx.applicationContext
        appContext = app
        val s0 = Store.get(app)
        if (!s0.isOn(Features.AI) || !s0.aiReady) return
        synchronized(this) {
            // A person pressing the button gets an answer now; the automatic checks back off after a failure.
            if (!force && SystemClock.elapsedRealtime() - lastFailAt < backoffMs()) return
        }
        executor.execute {
            try {
                val s = Store.get(app)
                // Automatic checks only look at apps with no decision yet. A manual review ("force") also
                // checks the apps the AI approved earlier, so new rules can catch them. Blocked apps and apps
                // the person approved are left as they are (only the person can loosen those, with the delay).
                val candidates = (if (only != null) only.filter { isReviewable(app, it) }.map { it to label(app, it) } else allReviewable(app))
                    .filter { it.first !in s.userBlocked && it.first !in s.aiManual && (force || (it.first !in s.aiOk && it.first !in s.aiBlocked)) }
                    // An approval already waiting out the delay doesn't need asking about again.
                    .filter { c -> s.pending.none { it.change.kind == Change.AI_CLEAR && it.change.value == c.first } }
                val todo = synchronized(this) { candidates.filter { inFlight.add(it.first) } }
                if (todo.isEmpty()) {
                    if (force) setStatus(app, if (candidates.isEmpty()) "Nothing to review: every app already has a decision" else "A review is already running")
                    return@execute
                }
                try {
                    if (force) setStatus(app, "Reviewing ${todo.size} app" + (if (todo.size == 1) "" else "s") + "…")
                    var done = 0
                    var blocked = 0
                    val hints = hintsFor(app, todo.map { it.first })
                    for (chunk in todo.chunked(AppReview.MAX_BATCH)) {
                        val asked = chunk.map { it.first }.toSet()
                        val reply = call(s, AppReview.requestBody(s.aiRules, chunk, s.aiModel, hints)) { t ->
                            AppReview.parse(t, asked).let { r -> r.size == asked.size && r.none { it.unsure } }
                        }
                        val reviews = AppReview.parse(reply, chunk.map { it.first }.toSet())
                        if (reviews.isEmpty()) throw java.io.IOException("couldn't read the answer")
                        Store.recordReview(app, reviews)
                        saveReasons(app, reviews)
                        done += reviews.size
                        blocked += reviews.count { !it.allow }
                    }
                    setStatus(app, "Reviewed $done app" + (if (done == 1) "" else "s") + ": $blocked blocked, ${done - blocked} approved")
                } finally {
                    synchronized(this) { todo.forEach { inFlight.remove(it.first) } }
                }
            } catch (e: Exception) {
                noteFail()
                setStatus(app, "Failed: " + (e.message ?: e.javaClass.simpleName).take(160))
            } finally {
                GuardService.instance?.poke()
            }
        }
    }

    private fun sureTags(text: String, asked: Set<String>, cats: List<String>): Boolean =
        AppReview.parseTags(text, asked, cats).size == asked.size && AppReview.parseUnsure(text, asked, cats).isEmpty()

    private fun call(s: Settings, cloudBody: String, sure: (String) -> Boolean = { true }): String =
        run {
            var answeredLocally = false
            var askedClaude = false
            val out = AppReview.route(s.aiProvider, s.aiKey.isNotEmpty(), { send(s, cloudBody, true).also { answeredLocally = true } }, { askedClaude = true; send(s, cloudBody, false).also { noteWho("claude") } }, sure)
            // a local answer counts only when it was used: an unsure one is paid for at Claude
            if (answeredLocally && !askedClaude) noteWho("local")
            out
        }

    @Volatile private var appContext: Context? = null

    private fun noteWho(who: String) {
        val ctx = appContext ?: return
        val pr = p(ctx)
        val day = java.time.LocalDate.now().toEpochDay()
        val e = pr.edit().putInt("who.$day.$who", pr.getInt("who.$day.$who", 0) + 1).putString("whoLast", who).putLong("whoLastAt", Clock.now())
        for (old in listOf("local", "claude")) e.remove("who.${day - 8}.$old")
        e.apply()
    }

    /** Checks answered over the last 7 days: local model, then Claude. */
    fun counts(ctx: Context): Pair<Int, Int> {
        val pr = p(ctx)
        val day = java.time.LocalDate.now().toEpochDay()
        fun sum(who: String) = (0L..6L).sumOf { pr.getInt("who.${day - it}.$who", 0) }
        return sum("local") to sum("claude")
    }

    fun lastChecker(ctx: Context): Pair<String, Long>? {
        val who = p(ctx).getString("whoLast", null) ?: return null
        return (if (who == "local") "local model" else "Claude") to p(ctx).getLong("whoLastAt", 0L)
    }

    private fun noteCost(usd: Double) {
        val ctx = appContext ?: return
        val pr = p(ctx)
        pr.edit().putFloat("spentUsd", pr.getFloat("spentUsd", 0f) + usd.toFloat()).putInt("priced", pr.getInt("priced", 0) + 1).apply()
    }

    /** (saved by the local model, spent on Claude) over the last 7 days, in US dollars, both estimates. */
    fun money(ctx: Context, s: app.focusfilter.core.Settings): Pair<Double, Double> {
        val (local, claude) = counts(ctx)
        val spent = p(ctx).getFloat("spentUsd", 0f).toDouble()
        val priced = p(ctx).getInt("priced", 0)
        return AppReview.savedUsd(local, spent, priced, s.aiModel) to (if (priced > 0) claude * spent / priced else 0.0)
    }

    /** Null until the first look. */
    @Volatile var localUp: Boolean? = null
        private set
    @Volatile private var probedAt = 0L

    /** Looks (at most every 15 seconds) whether anything answers at the local address; [changed] runs on the main thread. */
    fun probeLocal(s: Settings, changed: () -> Unit) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (probedAt != 0L && now - probedAt < 15_000L) return
        probedAt = now
        val url = AppReview.localUrl(s.localAi)
        Thread {
            val up = try {
                val base = URL(url)
                val c = URL(base.protocol, base.host, base.port, "/").openConnection() as HttpURLConnection
                c.connectTimeout = 1500; c.readTimeout = 3000
                try { c.responseCode > 0 } finally { c.disconnect() }
            } catch (e: java.net.SocketTimeoutException) {
                true // something is there, just busy answering
            } catch (e: Exception) { false }
            if (up != localUp) { localUp = up; android.os.Handler(android.os.Looper.getMainLooper()).post { changed() } }
        }.start()
    }

    private fun send(s: Settings, cloudBody: String, local: Boolean): String {
        val body = if (local) AppReview.toLocalBody(cloudBody, s.localAi) else cloudBody
        val conn = URL(if (local) AppReview.localUrl(s.localAi) else ENDPOINT).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = if (local) 5_000 else 15_000
            conn.readTimeout = if (local) 300_000 else 60_000 // a small model on a phone can take minutes
            conn.doOutput = true
            if (!local) {
                conn.setRequestProperty("x-api-key", s.aiKey)
                conn.setRequestProperty("anthropic-version", "2023-06-01")
            }
            conn.setRequestProperty("content-type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                // Anthropic explains a refusal in the body, e.g. {"error":{"message":"Your credit balance is too low..."}}.
                val detail = try {
                    val raw = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                    ((Json.parse(raw) as? Map<*, *>)?.get("error") as? Map<*, *>)?.get("message") as? String
                } catch (e: Exception) { null }
                val msg = when (code) {
                    401, 403 -> "the API key was refused (HTTP $code)"
                    429 -> "rate limited (HTTP 429)"
                    else -> "HTTP $code" + (detail?.let { ": " + it.replace(Regex("\\s+"), " ").trim() } ?: "")
                }
                throw java.io.IOException(msg)
            }
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (!local) AppReview.costUsd(text, s.aiModel)?.let { noteCost(it) }
            return (if (local) AppReview.localReplyText(text) else AppReview.replyText(text)) ?: throw java.io.IOException("empty reply")
        } finally {
            conn.disconnect()
        }
    }

    // ---- small bits of state for the screen (not part of the settings that go through the delay engine)
    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun setStatus(ctx: Context, text: String) {
        p(ctx).edit().putString("status", text).putLong("statusAt", Clock.now()).apply()
    }

    fun status(ctx: Context): String = p(ctx).getString("status", null) ?: "No review yet"

    private fun saveReasons(ctx: Context, reviews: List<Review>) {
        val cur = reasons(ctx).toMutableMap()
        reviews.forEach { cur[it.pkg] = it.reason }
        val verdicts = verdictMap(ctx).toMutableMap()
        reviews.forEach { verdicts[it.pkg] = if (it.allow) "allow" else "block" }
        p(ctx).edit()
            .putString("reasons", Json.stringify(cur.entries.toList().takeLast(500).associate { it.key to it.value }))
            .putString("verdicts", Json.stringify(verdicts.entries.toList().takeLast(500).associate { it.key to it.value }))
            .apply()
    }

    private fun reasons(ctx: Context): Map<String, String> = try {
        (Json.parse(p(ctx).getString("reasons", "{}") ?: "{}") as? Map<*, *>)
            ?.entries?.mapNotNull { (k, v) -> if (k is String && v is String) k to v else null }?.toMap() ?: emptyMap()
    } catch (e: Exception) {
        emptyMap()
    }

    private fun verdictMap(ctx: Context): Map<String, String> = try {
        (Json.parse(p(ctx).getString("verdicts", "{}") ?: "{}") as? Map<*, *>)
            ?.entries?.mapNotNull { (k, v) -> if (k is String && v is String) k to v else null }?.toMap() ?: emptyMap()
    } catch (e: Exception) {
        emptyMap()
    }

    /** What the review decided for each app it has looked at, blocked ones first: (package, allowed, reason). */
    fun decisions(ctx: Context): List<Triple<String, Boolean, String>> {
        val r = reasons(ctx)
        return verdictMap(ctx).map { (pkg, v) -> Triple(pkg, v == "allow", r[pkg] ?: "") }
            .sortedWith(compareBy({ it.second }, { label(ctx, it.first).lowercase() }))
    }

    fun reason(ctx: Context, pkg: String): String? = reasons(ctx)[pkg]?.takeIf { it.isNotBlank() }

    // ---- AI check: tags per app for the categories named in the written rules (check / uncheck lines)

    /** The AI's tags with the person's own corrections applied (see Tags). This is what the rules use. */
    fun mergedTags(ctx: Context, s: app.focusfilter.core.Settings = Store.get(ctx)): Map<String, List<String>> =
        app.focusfilter.core.Tags.merge(tags(ctx), s.tags)

    /** Tags the AI gave each app, for the categories asked at the time. Apps never tagged are absent. */
    fun tags(ctx: Context): Map<String, List<String>> = try {
        (Json.parse(p(ctx).getString("tags", "{}") ?: "{}") as? Map<*, *>)?.entries?.mapNotNull { (k, v) ->
            if (k is String && v is List<*>) k to v.filterIsInstance<String>() else null
        }?.toMap() ?: emptyMap()
    } catch (e: Exception) {
        emptyMap()
    }

    private fun taggedFor(ctx: Context): Set<String> = try {
        (Json.parse(p(ctx).getString("taggedFor", "[]") ?: "[]") as? List<*>)?.filterIsInstance<String>()?.map { it.lowercase() }?.toSet() ?: emptySet()
    } catch (e: Exception) {
        emptySet()
    }

    /** Categories the AI wasn't sure about, per app. These never block anything; they are listed so the person can decide. */
    fun unsure(ctx: Context): Map<String, List<String>> = try {
        (Json.parse(p(ctx).getString("unsure", "{}") ?: "{}") as? Map<*, *>)?.entries?.mapNotNull { (k, v) ->
            if (k is String && v is List<*>) k to v.filterIsInstance<String>() else null
        }?.toMap() ?: emptyMap()
    } catch (e: Exception) {
        emptyMap()
    }

    /** Sends one tiny request, so a wrong key, model or network shows up as a plain message instead of nothing happening. */
    fun testConnection(ctx: Context) {
        val app = ctx.applicationContext
        appContext = app
        val s = Store.get(app)
        if (!s.aiReady) { setTestStatus(app, "Add your API key first"); return }
        setTestStatus(app, "Testing the connection…")
        executor.execute {
            try {
                val body = Json.stringify(linkedMapOf(
                    "model" to s.aiModel, "max_tokens" to 20L,
                    "messages" to listOf(linkedMapOf("role" to "user", "content" to "Reply with the single word OK"))
                ))
                // Tests the one that is chosen, without handing over, so a server that is off shows up.
                val local = s.aiProvider != AppReview.ANTHROPIC
                val r = send(s, body, local)
                setTestStatus(app, "Connection works: " + (if (local) AppReview.localModel(s.localAi) else AppReview.modelLabel(s.aiModel)) + " answered \"" + r.trim().take(20) + "\"")
            } catch (e: Exception) {
                setTestStatus(app, "Test failed: " + (e.message ?: e.javaClass.simpleName).take(160))
            } finally {
                GuardService.instance?.poke()
            }
        }
    }

    /**
     * Asks which of the installed apps would fall in [cats] without saving anything, so a new `check` line can be
     * looked at before it exists. [onDone] runs on the main thread with (app name, categories) for the apps that
     * would be caught, or with the error message.
     */
    fun previewTags(ctx: Context, cats: List<String>, onDone: (List<Pair<String, List<String>>>?, String?) -> Unit) {
        val app = ctx.applicationContext
        appContext = app
        val s = Store.get(app)
        executor.execute {
            try {
                if (!s.aiReady) throw java.io.IOException("no API key or local model is set")
                val pool = allReviewable(app)
                val hints = hintsFor(app, pool.map { it.first })
                val names = pool.toMap()
                val found = ArrayList<Pair<String, List<String>>>()
                for (chunk in pool.chunked(AppReview.MAX_BATCH)) {
                    countCall(app)
                    val reply = call(s, AppReview.tagRequestBody(cats, chunk, s.aiModel, hints)) { t -> sureTags(t, chunk.map { it.first }.toSet(), cats) }
                    val got = AppReview.parseTags(reply, chunk.map { it.first }.toSet(), cats)
                    for ((pkg, tagList) in got) if (tagList.isNotEmpty()) found.add((names[pkg] ?: pkg) to tagList)
                }
                mainHandler.post { onDone(found.sortedBy { it.first.lowercase() }, null) }
            } catch (e: Exception) {
                mainHandler.post { onDone(null, (e.message ?: e.javaClass.simpleName).take(160)) }
            }
        }
    }

    fun tagStatus(ctx: Context): String = p(ctx).getString("tagStatus", null) ?: "No apps checked yet"

    /** The result of the last "Test the AI connection", or null if it was never pressed. */
    fun testStatus(ctx: Context): String? = p(ctx).getString("testStatus", null)

    private fun setTestStatus(ctx: Context, text: String) {
        p(ctx).edit().putString("testStatus", text).apply()
    }

    private fun setTagStatus(ctx: Context, text: String) {
        p(ctx).edit().putString("tagStatus", text).apply()
    }

    /** Categories named in the rules that no app has been tagged against yet. */
    fun categoriesToAsk(ctx: Context, wanted: List<String>): List<String> = wanted.filter { it.lowercase() !in taggedFor(ctx) }

    /**
     * Asks the AI which of the rule categories each app belongs to. Without [force] only apps with no tags yet
     * are asked about (and all apps when a new category appeared); [force] asks about every app again.
     */
    fun tagAsync(ctx: Context, only: Set<String>? = null, force: Boolean = false, debounced: Boolean = false) {
        val app = ctx.applicationContext
        appContext = app
        val s0 = Store.get(app)
        val wanted = categoriesOf(s0)
        if (wanted.isEmpty() || !s0.aiReady) {
            if (force) setTagStatus(app, if (wanted.isEmpty()) "No check lines yet, so nothing to tag" else "Add your API key first")
            return
        }
        synchronized(this) {
            if (!force && SystemClock.elapsedRealtime() - lastFailAt < backoffMs()) return
        }
        if (!force && callsToday(app) >= AUTO_CAP) { setTagStatus(app, "Paused for today: ${budgetText(app)}. Press Check my apps now to continue."); return }
        // Several apps installed or opened close together are asked about in one go, half a minute later.
        if (!force && !debounced && only != null) {
            synchronized(this) {
                pendingOnly.addAll(only)
                if (debounceScheduled) return
                debounceScheduled = true
            }
            mainHandler.postDelayed({
                val batch = synchronized(this) { debounceScheduled = false; HashSet(pendingOnly).also { pendingOnly.clear() } }
                if (batch.isNotEmpty()) tagAsync(app, batch, false, debounced = true)
            }, DEBOUNCE_MS)
            return
        }
        executor.execute {
            try {
                val s = Store.get(app)
                val cats0 = categoriesOf(s)
                val newCats = categoriesToAsk(app, cats0)
                val newCat = newCats.isNotEmpty()
                // When only some categories are new, ask about just those instead of everything again.
                val incremental = !force && only == null && newCat && newCats.size < cats0.size && tags(app).isNotEmpty()
                val cats = if (incremental) newCats else cats0
                val known = tags(app)
                val pool = if (only != null) only.filter { isReviewable(app, it) }.map { it to label(app, it) } else allReviewable(app)
                val candidates = pool.filter { force || newCat || it.first !in known }
                val todo = synchronized(this) { candidates.filter { inFlight.add("tag:" + it.first) } }
                if (todo.isEmpty()) {
                    if (force) setTagStatus(app, "Nothing to check")
                    return@execute
                }
                try {
                    if (force) setTagStatus(app, "Checking ${todo.size} app" + (if (todo.size == 1) "" else "s") + "…")
                    val hints = hintsFor(app, todo.map { it.first })
                    val merged = known.toMutableMap()
                    val unsureAll = unsure(app).toMutableMap()
                    var asked = 0
                    for (chunk in todo.chunked(AppReview.MAX_BATCH)) {
                        if (!force && callsToday(app) >= AUTO_CAP) throw java.io.IOException("daily limit of automatic checks reached")
                        countCall(app)
                        val reply = call(s, AppReview.tagRequestBody(cats, chunk, s.aiModel, hints)) { t -> sureTags(t, chunk.map { it.first }.toSet(), cats) }
                        val got = AppReview.parseTags(reply, chunk.map { it.first }.toSet(), cats)
                        if (got.isEmpty()) throw java.io.IOException("couldn't read the answer")
                        if (incremental) for ((k, v) in got) merged[k] = ((merged[k] ?: emptyList()) + v).distinct() else merged.putAll(got)
                        chunk.forEach { unsureAll.remove(it.first) }
                        unsureAll.putAll(AppReview.parseUnsure(reply, chunk.map { it.first }.toSet(), cats))
                        asked += got.size
                    }
                    // Remember the categories only when every app was covered, so a partial run is repeated.
                    val complete = only == null && (force || newCat || todo.size == pool.size)
                    p(app).edit()
                        .putString("tags", Json.stringify(merged.entries.toList().takeLast(600).associate { it.key to it.value }))
                        .putString("unsure", Json.stringify(unsureAll.entries.toList().takeLast(600).associate { it.key to it.value }))
                        .apply()
                    if (complete) p(app).edit().putString("taggedFor", Json.stringify(cats0.map { it.lowercase() })).apply()
                    noteOk()
                    val hit = merged.count { it.value.isNotEmpty() }
                    setTagStatus(app, "Checked $asked app" + (if (asked == 1) "" else "s") + "; $hit in your categories")
                } finally {
                    synchronized(this) { todo.forEach { inFlight.remove("tag:" + it.first) } }
                }
            } catch (e: Exception) {
                noteFail()
                setTagStatus(app, "Failed: " + (e.message ?: e.javaClass.simpleName).take(160))
            } finally {
                GuardService.instance?.poke()
            }
        }
    }

    private fun categoriesOf(s: app.focusfilter.core.Settings): List<String> =
        app.focusfilter.core.RuleEffects.categories(s.rules)
}
