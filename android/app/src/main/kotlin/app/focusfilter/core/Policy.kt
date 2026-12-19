package app.focusfilter.core

/** Why something is being blocked; the Android layer turns this into the block screen. */
sealed class Verdict {
    object Allow : Verdict()
    data class BlockApp(val pkg: String) : Verdict()
    data class BlockFeature(val hit: Hit) : Verdict()
    data class Downtime(val until: Long?, val indefinite: Boolean) : Verdict()

    /** An app blocked by a blocking schedule whose window is open ([until] is when it closes). */
    data class Scheduled(val pkg: String, val until: Long?) : Verdict()

    /** An app blocked by one of the written rules; [why] is the rule line or the AI-check category that matched. */
    data class RuleBlock(val pkg: String, val why: String, val aiCheck: Boolean) : Verdict()

    /** An app the AI review blocked, or a new app still waiting for its review ([pending]). */
    data class AiBlock(val pkg: String, val pending: Boolean) : Verdict()

    /** The daily time limit set for this app has been used up. */
    data class LimitReached(val pkg: String, val minutes: Int) : Verdict()
    /** An `intent` command applies: the app opens only after the person says what for and for how long. */
    data class Intent(val pkg: String, val why: String, val waitSeconds: Int = 0, val minutes: Int = 0) : Verdict()
    object GuardSettings : Verdict()
}

object Policy {
    /**
     * Pages of the system Settings that Android hosts in other packages (search, permissions, Google settings, battery,
     * wellbeing). When Settings is on an allow list they count as Settings, so it works as it does in the daytime.
     */
    val settingsCompanions = setOf(
        "com.google.android.settings", "com.google.android.settings.intelligence", "com.android.settings.intelligence",
        "com.google.android.permissioncontroller", "com.android.permissioncontroller",
        "com.google.android.packageinstaller", "com.android.packageinstaller",
        "com.google.android.gms", "com.google.android.apps.turbo", "com.google.android.apps.wellbeing"
    )

    /** On the list, or a part of Settings while Settings is on it. */
    fun allowedOn(list: List<String>, pkg: String) = pkg in list || (pkg in settingsCompanions && "com.android.settings" in list)

    /**
     * Whether music or video playing from [pkg] should be stopped right now: the switch is on and the app is one that
     * would be blocked (downtime and it is not allowed, a blocking schedule, a whole-app block, a daily limit used up,
     * or an app the person blocked themselves). The app does not have to be on screen.
     */
    fun stopsMedia(pkg: String, s: Settings, now: Long, systemExempt: Boolean, zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), usage: Map<String, Long> = emptyMap()): Boolean =
        s.isOn(Features.MEDIA_ENFORCE) && !systemExempt &&
            forPackage(pkg, s, now, false, zone, usage = usage, blockable = pkg in s.userBlocked).let { it != Verdict.Allow && it !is Verdict.Intent }

    /** Whole-app and downtime decisions: need no view tree, only the foreground package. */
    fun forPackage(
        pkg: String, s0: Settings, now: Long, systemExempt: Boolean, zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
        reviewable: Boolean = false, firstInstall: Long = 0L, usage: Map<String, Long> = emptyMap(), blockable: Boolean = false,
        tags: Map<String, List<String>> = emptyMap()
    ): Verdict {
        if (systemExempt) return Verdict.Allow
        // The written rules: a block ends it here, an allow lets the app through a downtime or a schedule below.
        val ruled = if (s0.rules.isEmpty()) null else RuleEffects.forApp(s0, pkg, now, zone, usage, tags[pkg].orEmpty())
        val found = ruled?.decision
        // `block everything when downtime` works like a downtime: the allowed apps stay usable.
        val downtimeBlock = found?.type == "block" && found.spares
        val dec = if (downtimeBlock) null else found
        if (dec != null && dec.type == "block") return Verdict.RuleBlock(pkg, dec.rule, false)
        if (ruled != null) RuleEffects.checkHit(ruled.checks, tags[pkg])?.let { return Verdict.RuleBlock(pkg, it, true) }
        val ruleAllowed = dec != null && dec.type == "allow" && !dec.session
        val s = RuleEffects.effective(s0, now, zone, usage)
        // Scheduled (repeating) downtime and a one-off "Start downtime now" have their own allowed apps.
        // When both are running, an app has to be allowed by every one that is active.
        val repeating = s.schedules.filter { !SleepSchedule.isOneOff(it) }
        val oneOffs = s.schedules.filter { SleepSchedule.isOneOff(it) }
        // A `downtime` line only says when downtime is; `block everything when downtime` is what pauses apps.
        val ruleDown = downtimeBlock
        val blockedByRepeating = (SleepSchedule.status(repeating, now, zone).active || ruleDown) && !allowedOn(s.allowedPackages, pkg)
        val blockedByOneOff = SleepSchedule.status(oneOffs, now, zone).active && !allowedOn(s.allowedNow, pkg)
        if ((blockedByRepeating || blockedByOneOff) && !ruleAllowed) {
            val st = SleepSchedule.status((if (blockedByRepeating) repeating else emptyList()) + (if (blockedByOneOff) oneOffs else emptyList()), now, zone)
            return Verdict.Downtime(st.until, st.indefinite)
        }
        if (!ruleAllowed && pkg in BlockSchedule.activeTargets(s, now, zone)) return Verdict.Scheduled(pkg, BlockSchedule.activeUntil(s, pkg, now, zone))
        if (pkg == Packages.INSTAGRAM && s.isOn(Features.IG_APP)) return Verdict.BlockApp(pkg)
        if (pkg == Packages.SNAPCHAT && s.isOn(Features.SC_APP)) return Verdict.BlockApp(pkg)
        // Instagram Lite can't be filtered by section, so it is blocked whenever any Instagram block is on.
        if (pkg == Packages.INSTAGRAM_LITE && Features.instagram.any { s.isOn(it) }) return Verdict.BlockApp(pkg)
        if (Limits.exceeded(s, usage, Limits.appKey(pkg))) return Verdict.LimitReached(pkg, s.limits.getValue(Limits.appKey(pkg)))
        // A written limit on a category (limit "games" 1h) applies to every app tagged with it, counted together.
        for (tag in tags[pkg].orEmpty()) { val k = Limits.catKey(tag); if (Limits.exceeded(s, usage, k)) return Verdict.LimitReached(pkg, s.limits.getValue(k)) }
        // Apps the person blocked themselves stay blocked, whatever the review says.
        // [blockable] is true for any ordinary installed app, so this works with the AI review switched off too.
        if ((reviewable || blockable) && pkg in s.userBlocked && pkg != Packages.INSTAGRAM && pkg != Packages.SNAPCHAT) return Verdict.AiBlock(pkg, false)
        // AI app review: only for ordinary installed apps ([reviewable]). A new app (installed after review was
        // switched on) stays blocked until it has been reviewed; apps that were already there are left alone until then.
        // Instagram and Snapchat have their own controls above, so the AI review never locks them out.
        // An `allow` command that is true right now lets the app through here too, so the commands and App review work together.
        // (Apps the person blocked themselves, above, stay blocked.)
        if (reviewable && !ruleAllowed && s.isOn(Features.AI) && pkg !in s.aiOk && pkg !in s.aiManual && pkg != Packages.INSTAGRAM && pkg != Packages.SNAPCHAT) {
            if (pkg in s.aiBlocked) return Verdict.AiBlock(pkg, false)
            if (s.aiSince > 0L && firstInstall > s.aiSince) return Verdict.AiBlock(pkg, true)
        }
        ruled?.intent?.let { return Verdict.Intent(pkg, it) }
        ruled?.pause?.let { return Verdict.Intent(pkg, it.rule, it.seconds, it.minutes) }
        return Verdict.Allow
    }
}

/**
 * Self-protection: Settings pages that would let the user switch this app off.
 * A page is "protected" when it belongs to a system settings / installer package
 * AND the app's own name appears on it (the Accessibility service entry, the app
 * info page with Force stop / Uninstall, the device-admin page, an uninstall dialog).
 */
object GuardPolicy {
    val protectedPackages = setOf(
        "com.android.settings",
        "com.google.android.settings",
        "com.android.settings.intelligence",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller"
    )

    private const val MAX_NODES = 1500

    /**
     * Strings that only appear on the Date & time page. Moving the clock forward would make
     * every waiting change come due, so that page is guarded like the app's own settings.
     */
    val clockPageNeedles = listOf(
        "set time automatically", "use network-provided time",
        // The time-zone picker is its own page; a different zone shifts every downtime window.
        "select time zone", "set time zone automatically", "use location to set time zone"
    )

    /**
     * Pages that would let the user loosen the phone's own defences rather than this app's settings.
     * Matched on Settings packages only. Phrases are chosen to appear on the one page they belong to,
     * never on a parent menu (so the whole "System" or "Accessibility" page is not blocked):
     * the Developer options page (USB / wireless debugging, OEM unlock) and the factory-reset page.
     */
    val debugPageNeedles = listOf("usb debugging", "wireless debugging", "oem unlocking", "revoke usb debugging")
    val resetPageNeedles = listOf("erase all data (factory reset)", "factory data reset")

    /** System dialogs (accessibility shortcut confirmations and similar) are shown by these packages. */
    val dialogPackages = setOf("android", "com.android.systemui")

    /** A system dialog that names this app and offers to switch it off. */
    /**
     * The Device admin apps list (and its older name). With this app's name on it, the page is where the administrator is
     * deactivated, so it is guarded like the details page. The one-time "Activate this device admin app" screen has neither
     * phrase, so switching the administrator on still works.
     */
    val adminPageNeedles = listOf("device admin apps", "device administrators")

    /**
     * The device administrator's own page, whatever the app is called on it: "Deactivate this device admin app".
     * Matched without the app's name, so a page that shows the name differently (or not at all) is still caught.
     * The one-time "Activate this device admin app" screen does not contain these phrases.
     */
    val adminDeactivateNeedles = listOf("deactivate this device admin", "deactivate device admin", "deactivate & uninstall", "deactivate and uninstall")

    /**
     * The Security page that links to "Device admin apps" lists it as one row among others, so those words alone don't
     * mean the list itself is open. These rows only exist on that parent page; when none of them is there, the
     * Device admin apps list is open (whatever the app is called on it) and is guarded.
     */
    val adminParentMarkers = listOf("screen pinning", "app pinning", "pin apps", "install unknown apps", "play protect", "encryption & credentials", "encryption and credentials", "find hub", "find my device", "device unlock", "lock screen")

    /**
     * Wording on the Notification access pages (the list of apps, and the "Allow notification access" dialog).
     * Android has called the list "Notification read, reply & control" and "Device & app notifications" as well.
     */
    val notificationAccessNeedles = listOf(
        "notification access", "notification read, reply", "device & app notifications", "device and app notifications",
        "allow notification access", "read all notifications"
    )

    val dialogNeedles = listOf("turn off", "shortcut", "deactivate", "uninstall", "force stop", "active app")

    /**
     * Pages that add or switch to another user or a guest: a second user doesn't run this app's service, so it would be a
     * phone with nothing blocked. Matched on Settings and on system dialogs outside the notification shade.
     */
    val usersNeedles = listOf("add guest", "add user", "allow multiple users", "switch to guest", "add user or profile")

    /** This app's battery page ("Unrestricted / Optimized / Restricted"): restricting it lets Android stop the guard. */
    val batteryChoiceNeedles = listOf("unrestricted")
    val batteryOtherNeedles = listOf("optimized", "optimised")

    /**
     * The Play Store page for this app has an Uninstall button. Only that page (this app's name AND
     * "uninstall") is guarded, so searching for or updating other apps is untouched.
     */
    val storePackages = setOf("com.android.vending")
    val storeNeedles = listOf("uninstall")

    /** The power-menu dialog that offers a restart into safe mode, where this app's service does not run. */
    val safeModeNeedles = listOf("reboot to safe mode", "restart in safe mode")

    private val settingsPackages = setOf("com.android.settings", "com.google.android.settings")

    /**
     * Pages that would remove an app kept installed by a `protect` line: the system uninstall dialog, the app's info page and
     * its Play Store page, each naming the app (by [labels]) next to an uninstall button. Pages that only list the app are not bounced.
     */
    fun shouldBounceProtected(pkg: String, root: NodeView?, labels: List<String>, w: GuardWords = GuardWords.ENGLISH, winClass: String? = null): String? {
        if (labels.isEmpty() || root == null) return null
        val relevant = pkg in protectedPackages || pkg in storePackages || pkg in dialogPackages
        if (!relevant) return null
        if (pkg == "com.android.systemui" && isShade(root)) return null
        val page = pageOf(pkg, winClass)
        val removing = page == Page.UNINSTALL || page == Page.APP_INFO || anyMention(root, w.uninstall + w.adminDeactivate)
        if (!removing) return null
        return labels.firstOrNull { l -> l.length >= 3 && anyMention(root, listOf(l)) }
    }

    fun isProtectedPackage(pkg: String) = pkg in protectedPackages

    /**
     * Whether a launcher or keyboard chosen in Settings is exempt from blocking (so the phone stays usable). One that came
     * with the phone always is. Any other is exempt only once it has been the chosen one for the Protection delay, so
     * picking a new "launcher" or "keyboard" can't be used to open a blocked app or browser at once; one that also opens
     * web pages is never exempt while Protection is on.
     */
    fun chosenExempt(isSystem: Boolean, opensWeb: Boolean, firstChosenAt: Long, now: Long, protection: Boolean, delayMs: Long): Boolean = when {
        isSystem -> true
        !protection -> true
        opensWeb -> false
        firstChosenAt <= 0L -> false
        else -> now - firstChosenAt >= delayMs
    }

    fun screenMentions(root: NodeView?, ownLabel: String, extraNeedles: List<String> = emptyList()): Boolean =
        anyMention(root, listOf(ownLabel) + extraNeedles)

    fun anyMention(root: NodeView?, rawNeedles: List<String>): Boolean {
        if (root == null) return false
        val needles = rawNeedles.map { it.lowercase() }
        var hit = false
        var budget = MAX_NODES
        fun contains(s: String?): Boolean {
            if (s == null) return false
            val l = s.lowercase()
            return needles.any { l.contains(it) }
        }
        fun go(n: NodeView, depth: Int) {
            if (hit || budget-- <= 0 || depth > 60) return
            if (contains(n.text) || contains(n.desc)) { hit = true; return }
            for (i in 0 until n.childCount) {
                val c = n.child(i) ?: continue
                go(c, depth + 1)
                if (hit) return
            }
        }
        go(root, 0)
        return hit
    }

    /** Pages of this app that let it be removed. Still guarded while a missing permission is being repaired. */
    val removalNeedles = listOf("uninstall", "force stop", "clear data", "clear storage", "deactivate")

    /** Resource ids that only exist in the notification shade / quick settings, never in a dialog. */
    private val shadeIdNeedles = listOf("notification_panel", "notification_stack_scroller", "quick_settings", "shade_header", "qs_panel")

    fun isShade(root: NodeView?): Boolean {
        if (root == null) return false
        var hit = false
        var budget = 400
        fun go(n: NodeView, depth: Int) {
            if (hit || budget-- <= 0 || depth > 30) return
            val id = n.viewId?.lowercase()
            if (id != null && shadeIdNeedles.any { id.contains(it) }) { hit = true; return }
            for (i in 0 until n.childCount) {
                val c = n.child(i) ?: continue
                go(c, depth + 1)
                if (hit) return
            }
        }
        go(root, 0)
        return hit
    }

    /**
     * Pages that merely list or toggle this app (the Accessibility list, the service's own switch, the permission
     * pages) are NOT blocked: switching something off there is caught by the lockdown, which covers the phone until
     * it is back on. Only the pages that remove the app or loosen the phone's defences are bounced.
     */
    /**
     * Settings' device-admin page for one administrator (real capture, Android 17): its title is always "Activate device
     * admin app?", whichever way it will go, and the app is named in a node with the id "admin_name". Once this app is
     * already the active administrator that page is where it is deactivated, so it is guarded; before that it is the
     * activation page and must stay usable.
     */
    fun isOwnAdminPage(root: NodeView?, ownLabel: String): Boolean {
        if (root == null) return false
        var hit = false
        var budget = MAX_NODES
        fun go(n: NodeView, depth: Int) {
            if (hit || budget-- <= 0 || depth > 60) return
            if (n.viewId?.endsWith(":id/admin_name") == true && n.text?.contains(ownLabel, ignoreCase = true) == true) { hit = true; return }
            for (i in 0 until n.childCount) { val c = n.child(i) ?: continue; go(c, depth + 1); if (hit) return }
        }
        go(root, 0)
        return hit
    }

    /**
     * Settings pages known by the window's class (SUITE-SPEC §10): an activity's class name is the same in every language, so
     * these are caught on a phone set to any language. Pages reached inside Settings share one class (SubSettings), so the
     * words in [GuardWords] (read from Settings' own resources in the phone's language) catch those.
     */
    enum class Page { CLOCK, DEBUG, RESET, USERS, ADMIN_LIST, ADMIN_DETAIL, NOTIFICATION_ACCESS, APP_INFO, BATTERY, UNINSTALL }

    private val classPages: List<Pair<String, Page>> = listOf(
        "DateTimeSettingsActivity" to Page.CLOCK, "datetime." to Page.CLOCK, "TimeZoneSettingsActivity" to Page.CLOCK, "timezone." to Page.CLOCK,
        "DevelopmentSettingsActivity" to Page.DEBUG, "DevelopmentSettingsDashboardActivity" to Page.DEBUG, "WirelessDebuggingActivity" to Page.DEBUG,
        "development." to Page.DEBUG,
        "FactoryResetActivity" to Page.RESET, "MainClear" to Page.RESET, "MasterClear" to Page.RESET, "ResetDashboardActivity" to Page.RESET,
        "UserSettingsActivity" to Page.USERS, "users.UserSettings" to Page.USERS, "UserDetailsSettings" to Page.USERS,
        "DeviceAdminSettingsActivity" to Page.ADMIN_LIST, "DeviceAdminAdd" to Page.ADMIN_DETAIL,
        "NotificationAccessSettingsActivity" to Page.NOTIFICATION_ACCESS, "NotificationAccessDetailsActivity" to Page.NOTIFICATION_ACCESS,
        "InstalledAppDetails" to Page.APP_INFO, "AppInfoDashboardActivity" to Page.APP_INFO, "ApplicationDetailsActivity" to Page.APP_INFO,
        "HighPowerApplicationsActivity" to Page.BATTERY, "AppBatteryUsageActivity" to Page.BATTERY, "AdvancedPowerUsageDetail" to Page.BATTERY,
        "UninstallerActivity" to Page.UNINSTALL, "UninstallUninstalling" to Page.UNINSTALL
    )

    /** The page a window class names, for a Settings or installer window; null for any other. */
    fun pageOf(pkg: String, winClass: String?): Page? {
        if (winClass.isNullOrEmpty() || pkg !in protectedPackages) return null
        return classPages.firstOrNull { winClass.contains(it.first) }?.second
    }

    /**
     * Whether a Settings page or system dialog would switch this app off or loosen the phone's defences.
     * [w] holds the words those pages use in the phone's language; [winClass] is the class of the window in front.
     */
    fun shouldBounce(pkg: String, root: NodeView?, s: Settings, now: Long, ownLabel: String, adminActive: Boolean = false, notificationAccess: Boolean = false,
                     batteryUnrestricted: Boolean = false, w: GuardWords = GuardWords.ENGLISH, winClass: String? = null): Boolean {
        if (!s.protection) return false
        if (s.unlocked(now)) return false
        val own = listOf(ownLabel, "focus filter")
        if (isProtectedPackage(pkg)) {
            when (pageOf(pkg, winClass)) {
                Page.CLOCK, Page.DEBUG, Page.RESET, Page.USERS -> return true
                Page.ADMIN_LIST -> if (adminActive) return true
                Page.ADMIN_DETAIL -> if (adminActive && (isOwnAdminPage(root, ownLabel) || anyMention(root, own))) return true
                Page.NOTIFICATION_ACCESS -> if (notificationAccess && s.isOn(Features.MEDIA_ENFORCE) && anyMention(root, own)) return true
                Page.APP_INFO, Page.UNINSTALL -> if (anyMention(root, listOf(ownLabel))) return true
                Page.BATTERY -> if (batteryUnrestricted && anyMention(root, listOf(ownLabel))) return true
                null -> {}
            }
            val extra = if (pkg in settingsPackages) w.clock + w.debug + w.reset else emptyList()
            if (anyMention(root, extra)) return true
            if (pkg in settingsPackages && anyMention(root, w.users)) return true
            // Once the battery is Unrestricted (the app asks for it with Android's own prompt), its page can't restrict it again.
            if (batteryUnrestricted && pkg in settingsPackages && anyMention(root, listOf(ownLabel)) &&
                anyMention(root, w.batteryChoice) && anyMention(root, w.batteryOther)) return true
            if (anyMention(root, w.adminDeactivate)) return true
            if (adminActive && pkg in settingsPackages && isOwnAdminPage(root, ownLabel)) return true
            // Notification access is what keeps blocked music stopped; switching it off would end that. Only once it has
            // been granted and the media switch is on, so it can still be granted in the first place.
            if (notificationAccess && s.isOn(Features.MEDIA_ENFORCE) && pkg in settingsPackages &&
                anyMention(root, own) && anyMention(root, w.notificationAccess)) return true
            if (pkg in settingsPackages && anyMention(root, own) && anyMention(root, w.adminList)) return true
            if (pkg in settingsPackages && anyMention(root, w.adminList) && !anyMention(root, w.adminParent)) return true
            return anyMention(root, listOf(ownLabel)) && anyMention(root, w.removal)
        }
        // The Play listing's title can differ from the app's label, so also match the family name.
        if (pkg in storePackages) return anyMention(root, own) && anyMention(root, w.uninstall)
        if (pkg in dialogPackages) {
            // The notification shade lists this app's own notifications; that is not a dialog.
            if (pkg == "com.android.systemui" && isShade(root)) return false
            if (anyMention(root, w.safeMode) || anyMention(root, w.adminDeactivate)) return true
            if (anyMention(root, w.users)) return true
            return anyMention(root, listOf(ownLabel)) && anyMention(root, w.dialog)
        }
        return false
    }
}

/**
 * The words the guarded Settings pages use, in the phone's language (SUITE-SPEC §10: never English only, or a phone set
 * to another language would be a way round). [ENGLISH] is the fallback; the Android layer adds the same strings read from
 * Settings', the installer's and Android's own resources by their resource names, in the current language.
 */
data class GuardWords(
    val clock: List<String>, val debug: List<String>, val reset: List<String>, val users: List<String>,
    val adminList: List<String>, val adminDeactivate: List<String>, val adminParent: List<String>,
    val notificationAccess: List<String>, val dialog: List<String>, val batteryChoice: List<String>, val batteryOther: List<String>,
    val uninstall: List<String>, val safeMode: List<String>, val removal: List<String>
) {
    /** Both sets of words: a page matches if it uses either. */
    operator fun plus(o: GuardWords) = GuardWords(
        u(clock, o.clock), u(debug, o.debug), u(reset, o.reset), u(users, o.users), u(adminList, o.adminList), u(adminDeactivate, o.adminDeactivate),
        u(adminParent, o.adminParent), u(notificationAccess, o.notificationAccess), u(dialog, o.dialog), u(batteryChoice, o.batteryChoice),
        u(batteryOther, o.batteryOther), u(uninstall, o.uninstall), u(safeMode, o.safeMode), u(removal, o.removal)
    )

    companion object {
        private fun u(a: List<String>, b: List<String>) = (a + b).map { it.trim() }.filter { it.length >= MIN_NEEDLE }.distinctBy { it.lowercase() }
        /** Shorter words match too much of an unrelated page. */
        const val MIN_NEEDLE = 3

        val ENGLISH = GuardWords(
            clock = GuardPolicy.clockPageNeedles, debug = GuardPolicy.debugPageNeedles, reset = GuardPolicy.resetPageNeedles, users = GuardPolicy.usersNeedles,
            adminList = GuardPolicy.adminPageNeedles, adminDeactivate = GuardPolicy.adminDeactivateNeedles, adminParent = GuardPolicy.adminParentMarkers,
            notificationAccess = GuardPolicy.notificationAccessNeedles, dialog = GuardPolicy.dialogNeedles, batteryChoice = GuardPolicy.batteryChoiceNeedles,
            batteryOther = GuardPolicy.batteryOtherNeedles, uninstall = GuardPolicy.storeNeedles + "uninstall", safeMode = GuardPolicy.safeModeNeedles,
            removal = GuardPolicy.removalNeedles
        )

        /**
         * Where each group's words live, as (package, resource name) pairs; "android" is the system's own. Several names are
         * listed where Android has renamed one; any that a phone doesn't have are skipped. A string with a placeholder
         * (%1$s) contributes its longest fixed part.
         */
        val RESOURCES: Map<String, List<Pair<String, String>>> = mapOf(
            "clock" to listOf(S to "date_time_auto", S to "date_time_auto_summaryOn", S to "zone_auto_title", S to "zone_auto",
                S to "location_time_zone_detection_toggle_title"),
            "debug" to listOf(S to "enable_adb", S to "enable_adb_wireless", S to "oem_unlock_enable", S to "clear_adb_keys", S to "adb_wireless_settings"),
            "reset" to listOf(S to "main_clear_title", S to "master_clear_title", S to "main_clear_short_title", S to "main_clear_final_button_text", S to "master_clear_final_button_text"),
            "users" to listOf(S to "user_add_user_or_profile_menu", S to "user_add_user_menu", S to "guest_new_guest", S to "user_add_user", S to "multiple_users_main_switch_title", S to "user_settings_footer_text"),
            "adminList" to listOf(S to "manage_device_admin", S to "device_admin_settings_title"),
            "adminDeactivate" to listOf(S to "remove_device_admin", S to "remove_and_uninstall_device_admin"),
            "adminParent" to listOf(S to "screen_pinning_title", S to "install_other_apps", S to "manage_trust_agents", S to "encryption_and_credential_settings_title",
                S to "lockscreen_settings_title"),
            "notificationAccess" to listOf(S to "manage_notification_access_title", S to "notification_access_detail_switch",
                S to "notification_listener_security_warning_title", S to "notification_assistant_security_warning_title"),
            "dialog" to listOf(S to "force_stop", S to "uninstall_text", S to "remove_device_admin",
                A to "accessibility_shortcut_off", A to "accessibility_shortcut_disabling_service"),
            "batteryChoice" to listOf(S to "manager_battery_usage_unrestricted_title", S to "manager_battery_usage_unrestricted_only"),
            "batteryOther" to listOf(S to "manager_battery_usage_optimized_title", S to "manager_battery_usage_optimized_only"),
            "uninstall" to listOf(S to "uninstall_text", I to "uninstall_application_text", I to "uninstall_application_title", I to "uninstall_update_text"),
            "safeMode" to listOf(A to "reboot_safemode_title", A to "reboot_safemode_confirm"),
            "removal" to listOf(S to "force_stop", S to "uninstall_text", S to "clear_user_data_text", S to "clear_storage", S to "remove_device_admin")
        )
        const val S = "com.android.settings"
        const val I = "packageinstaller"
        const val A = "android"

        /** The longest fixed part of a resource string with placeholders ("Allow notification access for %1$s?" -> "Allow notification access for"). */
        fun fixedPart(text: String): String =
            text.split(Regex("%(\\d+\\$)?[sd]")).map { it.trim().trim('?', '"', '“', '”', '«', '»', '„', '.', ':') .trim() }.maxByOrNull { it.length } ?: ""

        /** Builds a word set from resolved strings by group name (what the Android layer read). */
        fun of(found: Map<String, List<String>>): GuardWords {
            fun g(k: String) = found[k].orEmpty().map { fixedPart(it) }.filter { it.length >= MIN_NEEDLE }
            return GuardWords(g("clock"), g("debug"), g("reset"), g("users"), g("adminList"), g("adminDeactivate"), g("adminParent"),
                g("notificationAccess"), g("dialog"), g("batteryChoice"), g("batteryOther"), g("uninstall"), g("safeMode"), g("removal"))
        }
    }
}

/**
 * Clock tamper resistance. Every delay is stored as a wall-clock time, so moving the phone's clock forward
 * would make waiting changes come due at once. The monotonic clock (which the user cannot set) is recorded
 * alongside the wall clock; when the two disagree by more than a couple of minutes, the wall clock was moved
 * and every stored time is shifted by the same amount, so the time still left on each delay is unchanged.
 * (A restart resets the monotonic clock, so a change made across a restart cannot be detected this way.)
 */
object ClockGuard {
    const val TOLERANCE_MS = 120_000L

    /** How far the wall clock moved relative to elapsed time since the last reading (0 when normal). */
    fun skew(lastWall: Long, lastElapsed: Long, nowWall: Long, nowElapsed: Long): Long {
        if (lastWall <= 0L || nowElapsed < lastElapsed) return 0L // first reading, or the phone restarted
        val s = (nowWall - lastWall) - (nowElapsed - lastElapsed)
        return if (kotlin.math.abs(s) > TOLERANCE_MS) s else 0L
    }

    /** Moves every stored time by [skew] so the remaining waiting time is what it was before the clock moved. */
    fun shift(s: Settings, skew: Long): Settings = if (skew == 0L) s else s.copy(
        unlockUntil = if (s.unlockUntil > 0L) s.unlockUntil + skew else 0L,
        pending = s.pending.map { it.copy(requestedAt = it.requestedAt + skew, applyAt = it.applyAt + skew) }
    )
}
