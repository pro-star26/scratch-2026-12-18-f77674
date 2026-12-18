package app.focusfilter.core

/** The "is it actually working?" checks, as plain data so they can be tested; the Android layer fills in [Facts]. */
object Reliability {
    data class Facts(
        val accessibilityOn: Boolean,
        val overlayAllowed: Boolean,
        val batteryUnrestricted: Boolean,
        val notificationAccess: Boolean,
        val needsNotificationAccess: Boolean,
        val locationNeeded: Boolean,
        val locationOk: Boolean,
        val calendarNeeded: Boolean,
        val calendarOk: Boolean,
        val bluetoothNeeded: Boolean,
        val bluetoothOk: Boolean,
        val lastTickAgeMs: Long,
        val crashesRecent: Int,
        val clockTrusted: Boolean,
        val deviceOwner: Boolean,
        val lastBackupAgeMs: Long,
        val selfTestPassed: Boolean?,
        val extRequired: Boolean = false,
        val extOk: Boolean = true
    )

    data class Check(val name: String, val ok: Boolean, val detail: String, val fixHint: String = "")

    fun checks(f: Facts): List<Check> {
        val l = ArrayList<Check>()
        l.add(Check("Accessibility service", f.accessibilityOn, if (f.accessibilityOn) "Running." else "Off: nothing is being blocked.", "Settings → Accessibility → Focus Filter Suite"))
        l.add(Check("Display over other apps", f.overlayAllowed, if (f.overlayAllowed) "Allowed." else "Not allowed: the block screen can't show.", "Settings → Apps → Focus Filter Suite → Display over other apps"))
        l.add(Check("Battery", f.batteryUnrestricted, if (f.batteryUnrestricted) "Not restricted." else "Android may stop the app in the background.", "Tap to allow it (Android's own prompt; works even with the app protected)"))
        l.add(Check("Heartbeat", f.lastTickAgeMs in 0..120_000, if (f.lastTickAgeMs in 0..120_000) "Checking apps normally." else if (f.lastTickAgeMs < 0) "No check yet since the app started." else "No check for ${f.lastTickAgeMs / 60_000} min.", "Open the app once; check battery and accessibility"))
        if (f.needsNotificationAccess) l.add(Check("Notification access", f.notificationAccess, if (f.notificationAccess) "Granted, so `mute` works." else "Off: `mute` lines do nothing.", "Settings → Notifications → Device & app notifications"))
        if (f.locationNeeded) l.add(Check("Location (wifi/near)", f.locationOk, if (f.locationOk) "Granted." else "Missing: `wifi` and `near` conditions can't be read.", "Grant Location (all the time)"))
        if (f.calendarNeeded) l.add(Check("Calendar", f.calendarOk, if (f.calendarOk) "Granted." else "Missing: `calendar` conditions are never true.", "Grant Calendar access"))
        if (f.bluetoothNeeded) l.add(Check("Bluetooth", f.bluetoothOk, if (f.bluetoothOk) "Granted." else "Missing: `bluetooth` and `driving` can't see car kits.", "Grant Nearby devices"))
        if (f.extRequired) l.add(Check("Browser extension", f.extOk, if (f.extOk) "Heartbeat received." else "No heartbeat: the browser is blocked until the extension is running and allowed in private windows.", "Firefox → Add-ons → Focus Filter Suite; check the pairing token in Status"))
        l.add(Check("Crashes", f.crashesRecent == 0, if (f.crashesRecent == 0) "None recently." else "${f.crashesRecent} in the last week.", "Check the crash log in Status"))
        l.add(Check("Clock", f.clockTrusted, if (f.clockTrusted) "Trusted." else "Not verified by the network: delays run on the phone's clock.", "Connect to the internet; turn on automatic time"))
        l.add(Check("Device owner", f.deviceOwner, if (f.deviceOwner) "On: uninstall, safe mode and factory reset are covered." else "Off: Android's own routes (safe mode, uninstall) aren't covered.", ""))
        l.add(Check("Backup", f.lastBackupAgeMs in 0..(3L * 24 * 3600_000), if (f.lastBackupAgeMs in 0..(3L * 24 * 3600_000)) "Recent." else "No recent snapshot.", ""))
        f.selfTestPassed?.let { l.add(Check("Self-test", it, if (it) "Passed." else "Failed: blocking may not be working.", "Open the app and run it again")) }
        return l
    }

    /** Worst-first: failures before passes. */
    fun sorted(c: List<Check>): List<Check> = c.sortedBy { it.ok }

    fun summary(c: List<Check>): String {
        val bad = c.count { !it.ok }
        return if (bad == 0) "All ${c.size} checks pass." else "$bad of ${c.size} checks need attention."
    }
}
