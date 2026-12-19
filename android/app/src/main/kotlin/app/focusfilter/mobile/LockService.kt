package app.focusfilter.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import app.focusfilter.core.GuardPolicy
import app.focusfilter.core.Lockdown
import app.focusfilter.core.Need

/**
 * The fallback guard. While Protection is on it keeps running even if the accessibility service is switched off
 * (a service that is off can't do anything itself), and covers the screen with a lock until the service is back.
 * It needs "Display over other apps" to draw, and "Usage access" to know which app is in front so that Settings,
 * this app, the launcher and calls stay usable.
 */
class LockService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var overlay: BlockOverlay? = null
    private var exempt: Set<String> = emptySet()
    private var exemptAt = 0L
    private var lastMissing: Set<Need>? = null
    private var settingsSince = 0L
    private var lastHealthAt = 0L

    private val loop = object : Runnable {
        override fun run() {
            try {
                step()
            } catch (e: Throwable) {
                // never let one odd reading stop the guard
            }
            // Every few seconds, check the accessibility service is really running (see Health).
            try {
                val t = SystemClock.elapsedRealtime()
                if (t - lastHealthAt > HEALTH_EVERY_MS) { lastHealthAt = t; GuardHealth.check(this@LockService, "lock service") }
            } catch (e: Throwable) { }
            handler.postDelayed(this, POLL_MS)
        }
    }

    companion object {
        private const val POLL_MS = 700L
        private const val HEALTH_EVERY_MS = 15_000L
        private const val BOOT_GRACE_MS = 60_000L // let the accessibility service bind after a restart
        private const val CHANNEL = "lock_service"
        private const val NOTIF_ID = 7

        /** Starts the service if Protection is on and it can draw; harmless to call again. */
        fun ensure(ctx: Context) {
            try {
                val s = Store.get(ctx)
                if (!s.protection || !LockState.overlayGranted(ctx)) return
                val i = Intent(ctx.applicationContext, LockService::class.java)
                if (Build.VERSION.SDK_INT >= 26) ctx.applicationContext.startForegroundService(i) else ctx.applicationContext.startService(i)
            } catch (e: Exception) {
                // Android may refuse a background start; the next time the app or the watchdog runs it tries again.
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try { goForeground() } catch (e: Throwable) { }
        handler.post(loop)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try { goForeground() } catch (e: Throwable) { }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        overlay?.hide()
        super.onDestroy()
    }

    private fun goForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Protection running", NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("Protection is on")
            .setContentText("Keeps watch in case a permission is switched off.")
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIF_ID, n)
        } catch (e: Exception) {
            // not allowed to run in the foreground right now
        }
    }

    private fun exemptNow(): Set<String> {
        val t = SystemClock.elapsedRealtime()
        if (t - exemptAt > 60_000L || exempt.isEmpty()) {
            exempt = LockState.exemptPackages(this)
            exemptAt = t
        }
        return exempt
    }

    private fun overlayOrNew(): BlockOverlay =
        overlay ?: BlockOverlay(this, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) { goHome() }.also { overlay = it }

    private fun goHome() {
        try {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            // nothing more to do
        }
    }

    private fun step() {
        try { GistSync.tick(this) } catch (e: Throwable) { }
        val s = Store.get(this)
        val now = Clock.now()
        if (!s.protection) {
            overlay?.hide()
            stopSelf()
            return
        }
        if (!Lockdown.active(s, now)) { overlay?.hide(); return }

        val missing = LockState.missing(this)
        if (missing != lastMissing) {
            lastMissing = missing
            Watchdog.tick(this)
        }
        // With the accessibility service running, it covers anything else that is missing (GuardService).
        if (Need.ACCESSIBILITY !in missing) { overlay?.hide(); return }
        if (!LockState.overlayGranted(this)) return
        if (SystemClock.elapsedRealtime() < BOOT_GRACE_MS) return

        val fg = LockState.foreground(this)
        // Arriving in Settings on your own is fine for a while (to find the Accessibility switch).
        if (fg != null && fg in GuardPolicy.protectedPackages) { if (settingsSince == 0L) settingsSince = now } else settingsSince = 0L
        val until = Lockdown.effectiveRepairUntil(fg, LockState.repairUntil, settingsSince, GuardPolicy.protectedPackages)
        val cover = Lockdown.shouldCover(
            missing, fg, exemptNow(), GuardPolicy.protectedPackages,
            until, now, LockState.callActive(this)
        )
        if (!cover) { overlay?.hide(); return }

        val o = overlayOrNew()
        val actions = ArrayList<Pair<String, () -> Unit>>()
        fun act(label: String, f: () -> Unit) { actions.add(Pair(label, f)) }
        act("Turn on accessibility") { LockState.openSettings(this, Need.ACCESSIBILITY); o.hide() }
        if (Need.USAGE in missing) act("Turn on usage access") { LockState.openSettings(this, Need.USAGE); o.hide() }
        act("Open Focus Filter Suite") {
            LockState.openRepairWindow()
            o.hide()
            val i = packageManager.getLaunchIntentForPackage(packageName)
            if (i != null) startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        act("Phone") {
            LockState.openRepairWindow()
            o.hide()
            try {
                startActivity(Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                // no dialer
            }
        }
        o.show(Lockdown.title(missing), Lockdown.message(missing), actions)
    }
}
