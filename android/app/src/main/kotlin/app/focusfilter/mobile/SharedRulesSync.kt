package app.focusfilter.mobile

import android.content.Context
import app.focusfilter.core.Outcome
import app.focusfilter.core.SharedRules

/** Reads the shared focus-rules file (picked from storage, or fetched from a raw gist link pasted once) into this app's commands. */
object SharedRulesSync {
    private const val PREFS = "focus_rules_sync"
    private val HOSTS = setOf("gist.githubusercontent.com", "raw.githubusercontent.com")
    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun url(ctx: Context): String = p(ctx).getString("url", "") ?: ""

    /** Only an https link to GitHub's raw content hosts is accepted (a private gist's raw link contains its secret id). */
    fun validUrl(u: String): Boolean = try {
        val x = java.net.URI(u.trim())
        x.scheme == "https" && x.host in HOSTS && u.length <= 400 && x.userInfo == null
    } catch (e: Exception) { false }

    fun setUrl(ctx: Context, u: String) { p(ctx).edit().putString("url", u.trim()).apply() }

    private fun previous(ctx: Context): Set<String> = (p(ctx).getString("imported", "") ?: "").split('\n').filter { it.isNotBlank() }.toSet()

    class Result(val applied: Int, val queued: Int, val refused: Int)

    fun apply(ctx: Context, plan: SharedRules.Plan): Result {
        val cs = SharedRules.changes(Store.get(ctx), plan, previous(ctx))
        var a = 0; var q = 0; var r = 0
        for (c in cs) when (Store.request(ctx, c)) { is Outcome.Applied -> a++; is Outcome.Queued -> q++; is Outcome.Rejected -> r++; else -> {} }
        val now = Store.get(ctx).rules.toSet()
        p(ctx).edit().putString("imported", (previous(ctx) + plan.lines).filter { it in now }.joinToString("\n")).putLong("last", System.currentTimeMillis()).apply()
        return Result(a, q, r)
    }

    /** Downloads the file on a background thread; [done] gets (text, null) or (null, error) on that thread. */
    fun fetch(url: String, done: (String?, String?) -> Unit) {
        if (!validUrl(url)) { done(null, "Use the raw link of the gist (https://gist.githubusercontent.com/…)."); return }
        Thread {
            try {
                val c = java.net.URL(url.trim()).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 10_000; c.readTimeout = 10_000; c.instanceFollowRedirects = false
                if (c.responseCode != 200) { done(null, "The server answered ${c.responseCode}."); return@Thread }
                val bytes = c.inputStream.use { it.readBytes().let { b -> if (b.size > 200_000) null else b } }
                if (bytes == null) done(null, "The file is too big.") else done(bytes.toString(Charsets.UTF_8), null)
            } catch (e: Exception) { done(null, "Couldn't fetch it: " + (e.message ?: e.javaClass.simpleName).take(80)) }
        }.start()
    }

    /** Every six hours, quietly re-reads the pasted gist link. Tightening applies; loosening waits (or is refused under a friend code). */
    fun maybeAuto(ctx: Context) {
        val u = url(ctx)
        if (u.isEmpty()) return
        val last = p(ctx).getLong("auto", 0L)
        if (System.currentTimeMillis() - last < 6 * 3600_000L) return
        p(ctx).edit().putLong("auto", System.currentTimeMillis()).apply()
        fetch(u) { text, _ ->
            if (text != null) { val plan = SharedRules.parse(text); if (plan.error == null) apply(ctx, plan) }
        }
    }
}
