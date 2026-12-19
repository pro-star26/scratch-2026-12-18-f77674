package app.focusfilter.mobile

import android.content.Context
import android.content.SharedPreferences
import app.focusfilter.core.Backups
import app.focusfilter.core.Change
import app.focusfilter.core.Engine
import app.focusfilter.core.Outcome
import app.focusfilter.core.Settings
import app.focusfilter.core.SettingsCodec
import app.focusfilter.core.aiReady

/**
 * Single place that reads and writes settings. Everything goes through the delay
 * engine: callers ask for a [Change] and get back what happened (applied now, queued, ...).
 * The accessibility service and the settings screen run in the same process, so one
 * in-memory copy guarded by a lock is enough.
 */
object Store {
    private const val PREFS = "focus_filter_mobile"
    private const val KEY_SETTINGS = "settings"
    private const val KEY_DUMP = "last_dump"

    private const val KEY_SUM = "settings_sum"
    private const val KEY_BACKUPS = "settings_backups"

    private var cache: Settings? = null

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Current settings, with anything that has come due applied first. */
    @Synchronized
    fun get(ctx: Context): Settings {
        val p = prefs(ctx)
        val loaded0 = (cache ?: SettingsCodec.decode(Backups.choose(p.getString(KEY_SETTINGS, null), p.getString(KEY_SUM, null), Backups.decode(p.getString(KEY_BACKUPS, null)))).also { cache = it })
        Clock.init(ctx)
        val loaded = loaded0
        val swept = Engine.sweep(loaded, Clock.now())
        if (swept != loaded) { track(ctx, loaded, swept, null); save(p, swept) }
        return swept
    }

    /** The friend's code, typed a moment ago (valid for a short while so one entry covers a batch of changes). */
    @Volatile private var code: String? = null
    @Volatile private var codeAt = 0L
    fun setCode(c: String?) { code = c; codeAt = android.os.SystemClock.elapsedRealtime() }
    private fun freshCode(): String? = if (android.os.SystemClock.elapsedRealtime() - codeAt < 25_000L) code else null

    /** Notes loosenings that landed and sessions that started, for streaks and the weekly report. */
    private fun track(ctx: Context, before: Settings, after: Settings, change: Change?) {
        try {
            val now = Clock.now()
            val landed = before.pending.filter { b -> after.pending.none { it.id == b.id } }
            if (landed.any { Engine.isLoosening(before, it.change) } || (change != null && Engine.isLoosening(before, change) && change.kind != Change.SESSION_BREAK && after != before && after.pending.size <= before.pending.size))
                ReportStore.noteLoosening(ctx, now)
            for ((name, run) in after.sessions) {
                if (before.sessions[name]?.endAt == run.endAt) continue
                ReportStore.noteSession(ctx, ((run.endAt - now) / 60_000L).toInt().coerceAtLeast(1), now)
                if (change == null && after.autoDays[name] != before.autoDays[name]) ReportStore.notifySessionStarted(ctx, name, run.strict)
            }
        } catch (e: Throwable) { }
    }

    @Synchronized
    fun request(ctx: Context, change: Change): Outcome {
        val current = get(ctx)
        val outcome = Engine.request(current, change, Clock.now(), java.time.ZoneId.systemDefault(), freshCode())
        if (outcome.settings != current) {
            if (outcome is Outcome.Applied || outcome is Outcome.Queued) track(ctx, current, outcome.settings, change)
            save(prefs(ctx), outcome.settings)
            try { GistSync.changed(ctx) } catch (e: Throwable) { }
        }
        if (change.kind == Change.SESSION_START && outcome is Outcome.Applied) try { SessionTile.noteStarted(ctx, change.value) } catch (e: Throwable) { }
        try { FocusWidget.refresh(ctx.applicationContext) } catch (e: Throwable) { }
        Watchdog.scheduleNextSweep(ctx.applicationContext, outcome.settings)
        // Switching review on, or giving it a key, starts a review straight away.
        val n = outcome.settings
        if (n.isOn(app.focusfilter.core.Features.AI) && n.aiReady &&
            (!current.isOn(app.focusfilter.core.Features.AI) || n.aiKey != current.aiKey || n.aiLocal != current.aiLocal || n.aiProvider != current.aiProvider)
        ) AppReviewer.reviewAsync(ctx.applicationContext, null, force = true)
        return outcome
    }

    /** A loosening that waits for the partner's approval (from a code here or on another device) instead of a code now. */
    @Synchronized
    fun requestForPartner(ctx: Context, change: Change): Outcome {
        val current = get(ctx)
        val outcome = Engine.requestForPartner(current, change, Clock.now())
        if (outcome.settings != current) {
            if (outcome is Outcome.Applied || outcome is Outcome.Queued) track(ctx, current, outcome.settings, change)
            save(prefs(ctx), outcome.settings)
            try { GistSync.changed(ctx) } catch (e: Throwable) { }
        }
        try { FocusWidget.refresh(ctx.applicationContext) } catch (e: Throwable) { }
        return outcome
    }

    /** The partner's code typed on this phone for a change waiting for them. */
    @Synchronized
    fun approveWithCode(ctx: Context, pendingId: String, code: String): Outcome {
        val current = get(ctx)
        val outcome = Engine.approveWithCode(current, pendingId, code, Clock.now())
        if (outcome.settings != current) { save(prefs(ctx), outcome.settings); try { GistSync.changed(ctx) } catch (e: Throwable) { } }
        return outcome
    }

    /** An approval read from approvals.json that [app.focusfilter.core.Partner.accept] has checked: step [step] for [pendingId]. */
    @Synchronized
    fun approveFromSync(ctx: Context, pendingId: String, step: Long): Boolean {
        val current = get(ctx)
        val next = Engine.approve(current, pendingId, step) ?: return false
        save(prefs(ctx), next)
        return true
    }

    /** Records AI app-review decisions. Blocking and first-time approval are not loosenings, so they skip the delay. */
    @Synchronized
    fun recordReview(ctx: Context, reviews: List<app.focusfilter.core.Review>) {
        if (reviews.isEmpty()) return
        val current = get(ctx)
        // While the loosening lock or a strict session is on, no approval is taken: the app stays as it is (blocked or
        // waiting) and is looked at again once the lock ends. Blocks are still recorded.
        val locked = app.focusfilter.core.Engine.looseningLocked(current, Clock.now())
        val reviews = if (locked) reviews.filter { !it.allow } else reviews
        if (reviews.isEmpty()) return
        val g = app.focusfilter.core.AppReview.applyGuarded(current, reviews, Clock.now())
        if (g.settings != current) save(prefs(ctx), g.settings)
        // Approvals that loosen wait for the delay, like any other loosening.
        for (pkg in g.held) request(ctx, Change.aiClear(pkg))
    }

    /** Drops the review's verdicts for apps that have been uninstalled. */
    @Synchronized
    fun pruneUninstalled(ctx: Context, installed: (String) -> Boolean) {
        val current = get(ctx)
        val next = app.focusfilter.core.AppReview.dropUninstalled(current, installed)
        if (next != current) save(prefs(ctx), next)
    }

    @Synchronized
    fun cancel(ctx: Context, pendingId: String) {
        val current = get(ctx)
        val next = Engine.cancel(current, pendingId)
        if (next != current) save(prefs(ctx), next)
    }

    /** When the newest rolling backup was taken (epoch ms), or 0. */
    @Synchronized
    fun lastBackupAt(ctx: Context): Long = try { Backups.decode(prefs(ctx).getString(KEY_BACKUPS, null)).maxOfOrNull { it.at } ?: 0L } catch (e: Throwable) { 0L }

    private fun save(p: SharedPreferences, s: Settings) {
        cache = s
        val text = SettingsCodec.encode(s)
        val slots = Backups.push(Backups.decode(p.getString(KEY_BACKUPS, null)), text, Clock.now())
        p.edit().putString(KEY_SETTINGS, text).putString(KEY_SUM, Backups.sum(text)).putString(KEY_BACKUPS, Backups.encode(slots)).apply()
    }

    // The "capture screen" debug tool keeps its last result here so it can be shared from the UI.
    @Synchronized
    fun saveDump(ctx: Context, text: String) {
        prefs(ctx).edit().putString(KEY_DUMP, text.take(150_000)).apply()
    }

    @Synchronized
    fun lastDump(ctx: Context): String? = prefs(ctx).getString(KEY_DUMP, null)
}
