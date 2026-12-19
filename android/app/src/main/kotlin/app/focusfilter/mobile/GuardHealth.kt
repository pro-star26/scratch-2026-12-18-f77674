package app.focusfilter.mobile

import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import app.focusfilter.core.ServiceHealth

/** Runs first in every start of this app's process, whatever started it (the service, an alarm, the tile, the app). */
class FocusApp : Application() {
    override fun onCreate() {
        super.onCreate()
        try { CrashLog.install(this) } catch (e: Throwable) { }
        try { Clock.init(this) } catch (e: Throwable) { }
        try { GuardHealth.onProcessStart(this) } catch (e: Throwable) { try { CrashLog.record(this, e) } catch (x: Throwable) { } }
    }
}

/**
 * Keeps blocking alive through the night (see [ServiceHealth]). Checks when the screen comes on, when the phone is
 * unlocked, on every watchdog alarm (which fires during Doze too), when the app is opened, and from the lock service's
 * loop; whatever is down is put right within seconds of one of those.
 */
object GuardHealth {
    private const val PREFS = "health"
    private val main = Handler(Looper.getMainLooper())
    private val processStart = SystemClock.elapsedRealtime()
    @Volatile private var screenOnAt: Long? = null
    @Volatile private var registered = false
    @Volatile private var loopRestarts = 0
    @Volatile var lastAction: ServiceHealth.Action = ServiceHealth.Action.OK; private set

    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun onProcessStart(app: Context) {
        val interactive = try { (app.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive } catch (e: Throwable) { true }
        if (interactive) screenOnAt = processStart
        registerScreenWatch(app.applicationContext)
        Watchdog.ensureRepeating(app)
        // Once the grace has passed, look: the service should have been connected by then.
        main.postDelayed({ check(app, "start") }, ServiceHealth.PROCESS_GRACE_MS + 2_000L)
    }

    /** Screen on and unlock can only be heard by a running process (Android doesn't deliver them to the manifest). */
    private fun registerScreenWatch(app: Context) {
        if (registered) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                try {
                    when (i.action) {
                        Intent.ACTION_SCREEN_OFF -> { screenOnAt = null; return }
                        Intent.ACTION_SCREEN_ON -> screenOnAt = SystemClock.elapsedRealtime()
                        Intent.ACTION_USER_PRESENT -> if (screenOnAt == null) screenOnAt = SystemClock.elapsedRealtime()
                    }
                    onWake(c.applicationContext)
                } catch (e: Throwable) { try { CrashLog.record(c, e) } catch (x: Throwable) { } }
            }
        }
        val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) }
        try {
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else app.registerReceiver(r, f)
            registered = true
        } catch (e: Throwable) { }
    }

    /** The screen came on or the phone was unlocked: look now, and again once a stuck loop would show. */
    fun onWake(ctx: Context) {
        val app = ctx.applicationContext
        GuardService.instance?.wake()
        try { ExtServer.ensure(app) } catch (e: Throwable) { }
        try { Watchdog.tick(app) } catch (e: Throwable) { }
        main.postDelayed({ check(app, "wake+") }, ServiceHealth.STALE_MS + 5_000L)
    }

    private fun canWriteSecure(ctx: Context) =
        ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun listed(ctx: Context): Boolean = Watchdog.isServiceEnabled(ctx)

    /** Settings says the service is on, but Android isn't running it (past the start-up grace). */
    fun deadButListed(ctx: Context): Boolean = ServiceHealth.deadButListed(
        listed(ctx), GuardService.instance != null, SystemClock.elapsedRealtime() - processStart, SystemClock.elapsedRealtime()
    )

    fun facts(ctx: Context, needed: Boolean): ServiceHealth.Facts {
        val now = SystemClock.elapsedRealtime()
        val lastRevive = p(ctx).getLong("reviveAt", -1L).takeIf { it in 0..now }
        val lastCheck = GuardService.lastEvalElapsed.takeIf { it in 1..now }
        return ServiceHealth.Facts(
            needed = needed, listed = listed(ctx), connected = GuardService.instance != null,
            lastCheckAgoMs = lastCheck?.let { now - it }, processAgeMs = now - processStart, sinceBootMs = now,
            screenOnForMs = screenOnAt?.let { now - it }, lastReviveAgoMs = lastRevive?.let { now - it },
            canWriteSecure = canWriteSecure(ctx), loopRestarts = loopRestarts
        )
    }

    /** Looks and acts. Safe to call often and from anywhere on the main thread. Returns what it decided. */
    fun check(ctx: Context, why: String): ServiceHealth.Action {
        val app = ctx.applicationContext
        return try {
            finishPendingRevive(app)
            val a = ServiceHealth.decide(facts(app, Watchdog.needsService(Store.get(app))))
            lastAction = a
            when (a) {
                ServiceHealth.Action.OK -> { loopRestarts = 0 }
                ServiceHealth.Action.WAIT -> {}
                ServiceHealth.Action.RESTART_LOOP -> {
                    loopRestarts++
                    CrashLog.note(app, "svc-health", "checks had stopped ($why); restarted them")
                    GuardService.instance?.wake()
                }
                ServiceHealth.Action.REVIVE -> { loopRestarts = 0; revive(app, why) }
                ServiceHealth.Action.ASK_USER -> { Watchdog.notifyStopped(app); LockService.ensure(app) }
            }
            a
        } catch (e: Throwable) {
            try { CrashLog.record(app, e) } catch (x: Throwable) { }
            ServiceHealth.Action.WAIT
        }
    }

    private fun component(ctx: Context) = ComponentName(ctx, GuardService::class.java)
    private fun matches(ctx: Context, s: String) =
        s.equals(component(ctx).flattenToString(), true) || s.equals(component(ctx).flattenToShortString(), true)
    private fun enabledList(ctx: Context): List<String> =
        (AndroidSettings.Secure.getString(ctx.contentResolver, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .split(':').filter { it.isNotBlank() }

    /**
     * A revive switched the service off and its "back on" step never ran (the process was frozen or killed in between):
     * finish it. Runs on every check, so a lost step is put right within seconds, not at the next alarm.
     */
    fun finishPendingRevive(ctx: Context) {
        val pr = p(ctx)
        if (!pr.getBoolean("pending", false) || !canWriteSecure(ctx)) return
        val list = enabledList(ctx)
        if (list.none { matches(ctx, it) }) {
            val cr = ctx.contentResolver
            AndroidSettings.Secure.putString(cr, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (list + component(ctx).flattenToString()).joinToString(":"))
            AndroidSettings.Secure.putInt(cr, AndroidSettings.Secure.ACCESSIBILITY_ENABLED, 1)
            CrashLog.note(ctx, "svc-revive", "switched the service back on")
        }
        pr.edit().putBoolean("pending", false).apply()
    }

    /**
     * Switches the service off, then on again a moment later, so Android binds it afresh. The "pending" mark is written
     * first (with commit, so it survives the process being killed in between) and finished by [finishPendingRevive].
     */
    private fun revive(ctx: Context, why: String) {
        val cr = ctx.contentResolver
        val list = enabledList(ctx)
        p(ctx).edit().putBoolean("pending", true).putLong("reviveAt", SystemClock.elapsedRealtime()).commit()
        AndroidSettings.Secure.putString(cr, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.filter { !matches(ctx, it) }.joinToString(":"))
        CrashLog.note(ctx, "svc-revive", "the service wasn't running ($why); switching it off and on")
        main.postDelayed({ try { finishPendingRevive(ctx) } catch (e: Throwable) { CrashLog.record(ctx, e) } }, 1_500L)
    }
}
