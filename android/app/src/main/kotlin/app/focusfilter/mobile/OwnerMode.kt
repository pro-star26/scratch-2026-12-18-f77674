package app.focusfilter.mobile

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.os.UserManager
import app.focusfilter.core.BlockSchedule
import app.focusfilter.core.Features
import app.focusfilter.core.Policy
import app.focusfilter.core.RuleEffects
import app.focusfilter.core.Settings
import app.focusfilter.core.Verdict
import java.util.concurrent.Executors

/**
 * Device-owner mode. Android only lets an app become the device owner through `adb shell dpm set-device-owner`
 * (see [setupCommand]); once it is, it can ask Android itself to refuse things an ordinary app can only react to:
 * safe mode, factory reset, USB debugging, changing the clock, Force stop / Clear data, new users, and removing
 * apps named by `protect` lines. It can also suspend blocked apps so they cannot start at all.
 * Everything is driven by two switches that ride the delay engine (turning them off waits); nothing here runs unless
 * the app really is the device owner.
 */
object OwnerMode {
    private const val PREFS = "owner_mode"
    private const val EVERY_MS = 30_000L
    private val executor = Executors.newSingleThreadExecutor()
    private var lastRun = -EVERY_MS

    private val restrictions = listOf(
        UserManager.DISALLOW_SAFE_BOOT,
        UserManager.DISALLOW_FACTORY_RESET,
        UserManager.DISALLOW_DEBUGGING_FEATURES,
        UserManager.DISALLOW_CONFIG_DATE_TIME,
        UserManager.DISALLOW_APPS_CONTROL,
        UserManager.DISALLOW_ADD_USER,
        UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
        // A work, clone or private profile, or switching to another user, would be a place this app's rules don't reach.
        UserManager.DISALLOW_ADD_MANAGED_PROFILE,
        "no_switch_user",            // DISALLOW_USER_SWITCH (Android 9)
        "no_add_clone_profile",      // DISALLOW_ADD_CLONE_PROFILE (Android 14)
        "no_add_private_profile",    // DISALLOW_ADD_PRIVATE_PROFILE (Android 15)
        // Choosing a new launcher, keyboard or browser is the other way round the exemptions.
        "no_config_default_apps"     // DISALLOW_CONFIG_DEFAULT_APPS (Android 14)
    )

    private fun dpm(ctx: Context) = ctx.applicationContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

    fun isOwner(ctx: Context): Boolean = try { dpm(ctx).isDeviceOwnerApp(ctx.applicationContext.packageName) } catch (e: Exception) { false }

    /** The command to run from a computer with USB debugging on. */
    fun setupCommand(ctx: Context): String =
        "adb shell dpm set-device-owner " + AdminReceiver.component(ctx).flattenToShortString()

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun suspendedNow(ctx: Context): Set<String> = prefs(ctx).getStringSet("suspended", emptySet()) ?: emptySet()

    /** Brings Android's restrictions, uninstall blocks and suspensions in line with the switches. At most every 30 seconds unless [force]. */
    fun sync(ctx: Context, force: Boolean = false) {
        val app = ctx.applicationContext
        val t = android.os.SystemClock.elapsedRealtime()
        synchronized(this) {
            if (!force && t - lastRun < EVERY_MS) return
            lastRun = t
        }
        if (!isOwner(app)) return
        executor.execute { try { run(app) } catch (e: Throwable) { CrashLog.note(app, "owner", e.toString().take(300)) } }
    }

    private fun run(app: Context) {
        val s = Store.get(app)
        val d = dpm(app)
        val admin = AdminReceiver.component(app)
        val lock = s.isOn(Features.OWNER_LOCK)
        for (r in restrictions) {
            try { if (lock) d.addUserRestriction(admin, r) else d.clearUserRestriction(admin, r) } catch (e: Exception) { }
        }
        if (lock) try { d.setAutoTimeEnabled(admin, true) } catch (e: Throwable) { }
        // The time zone moves every downtime window, so it follows the network too.
        if (lock && android.os.Build.VERSION.SDK_INT >= 30) try { d.setAutoTimeZoneEnabled(admin, true) } catch (e: Throwable) { }
        // Apps that can't be uninstalled: this app, and everything a `protect` line names.
        val keep: Set<String> = if (lock) RuleEffects.protectedPackages(s) + app.packageName else emptySet()
        val was = prefs(app).getStringSet("uninstallBlocked", emptySet()) ?: emptySet()
        for (p in keep) try { d.setUninstallBlocked(admin, p, true) } catch (e: Exception) { }
        for (p in was - keep) try { d.setUninstallBlocked(admin, p, false) } catch (e: Exception) { }
        prefs(app).edit().putStringSet("uninstallBlocked", keep.toSet()).apply()
        // `keepalive` apps and this app: Android refuses Force stop for them (and the Active apps Stop button), and they are never suspended.
        val alive = RuleEffects.keepAlivePackages(s)
        if (android.os.Build.VERSION.SDK_INT >= 30) try { d.setUserControlDisabledPackages(admin, if (lock) (alive + app.packageName).toList() else emptyList()) } catch (e: Exception) { }
        syncDefaultBrowser(app, d, admin, s)
        // Suspension: ordinary user apps whose verdict is a hard block right now.
        val want = if (s.isOn(Features.OWNER_SUSPEND)) blockedUserApps(app, s) - alive else emptySet()
        val had = suspendedNow(app)
        val add = (want - had).toTypedArray()
        val remove = (had - want).toTypedArray()
        try { if (add.isNotEmpty()) d.setPackagesSuspended(admin, add, true) } catch (e: Exception) { }
        try { if (remove.isNotEmpty()) d.setPackagesSuspended(admin, remove, false) } catch (e: Exception) { }
        prefs(app).edit().putStringSet("suspended", want).apply()
    }

    /** Same judgement as the block screen, so a suspended app is one the guard would have covered anyway. System and essential apps are never included. */
    private fun blockedUserApps(app: Context, s0: Settings): Set<String> {
        val now = Clock.now()
        val st = BlockSchedule.effective(s0, now)
        val usage = UsageStore.snapshot(app, now)
        val tags = AppReviewer.mergedTags(app, st)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val out = HashSet<String>()
        for (ri in app.packageManager.queryIntentActivities(launcher, 0)) {
            val pkg = ri.activityInfo.packageName
            if (pkg == app.packageName || !AppReviewer.isReviewable(app, pkg)) continue
            val reviewable = st.isOn(Features.AI)
            val v = Policy.forPackage(pkg, st, now, false, reviewable = reviewable,
                firstInstall = if (reviewable) AppReviewer.firstInstall(app, pkg) else 0L,
                usage = usage, tags = tags, blockable = pkg in st.userBlocked)
            when (v) {
                is Verdict.Allow, is Verdict.Intent -> {}
                else -> out.add(pkg)
            }
        }
        return out
    }

    /**
     * `require browser X`: web links open in X and the user can't pick another default. Cleared again when the line goes.
     * Android only lets a device owner do this, and only for a browser that handles http and https links.
     */
    private fun syncDefaultBrowser(ctx: Context, d: DevicePolicyManager, admin: android.content.ComponentName, s: Settings) {
        val want = RuleEffects.lockedBrowser(s)
        val had = prefs(ctx).getString("defaultBrowser", null)
        if (want == had) return
        try {
            if (had != null) d.clearPackagePersistentPreferredActivities(admin, had)
            if (want != null) {
                val probe = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.example.com")).addCategory(android.content.Intent.CATEGORY_BROWSABLE)
                val info = ctx.packageManager.queryIntentActivities(probe, 0).firstOrNull { it.activityInfo.packageName == want } ?: return
                val filter = android.content.IntentFilter(android.content.Intent.ACTION_VIEW).apply {
                    addCategory(android.content.Intent.CATEGORY_DEFAULT); addCategory(android.content.Intent.CATEGORY_BROWSABLE)
                    addDataScheme("http"); addDataScheme("https")
                }
                d.addPersistentPreferredActivity(admin, filter, android.content.ComponentName(want, info.activityInfo.name))
            }
            if (want != null) prefs(ctx).edit().putString("defaultBrowser", want).apply() else prefs(ctx).edit().remove("defaultBrowser").apply()
        } catch (e: Throwable) { CrashLog.note(ctx, "owner-browser", e.toString().take(300)) }
    }

    /** Lifts every restriction and suspension, then hands the device back. Only offered once both switches are off (which waits for the delay). */
    fun giveUp(ctx: Context): Boolean {
        val app = ctx.applicationContext
        val s = Store.get(app)
        if (s.isOn(Features.OWNER_LOCK) || s.isOn(Features.OWNER_SUSPEND)) return false
        return try {
            run(app) // clears everything first
            prefs(app).getString("defaultBrowser", null)?.let { try { dpm(app).clearPackagePersistentPreferredActivities(AdminReceiver.component(app), it) } catch (e: Exception) { } }
            @Suppress("DEPRECATION")
            dpm(app).clearDeviceOwnerApp(app.packageName)
            true
        } catch (e: Exception) { false }
    }
}
