package app.focusfilter.core

/** What the phone reports about the ways around Protection. Gathered on Android, judged here so it can be tested. */
data class HealthInput(
    val protectionOn: Boolean,
    val accessibilityOn: Boolean,
    val overlayGranted: Boolean,
    val usageGranted: Boolean,
    val adminActive: Boolean,
    val debuggingOn: Boolean,
    val developerOptionsOn: Boolean,
    val multipleUsers: Boolean,
    val freezeLockOn: Boolean,
    val protectionDelaySeconds: Long
)

/** [optional] items are shown but never counted as an open gap (e.g. a setting some phones lock). */
data class HealthItem(val label: String, val ok: Boolean, val advice: String, val optional: Boolean = false)

object Health {
    fun check(h: HealthInput): List<HealthItem> = listOf(
        HealthItem("Protection", h.protectionOn, "Switch Protection on, or none of the guards below do anything."),
        HealthItem("Protection delay", h.protectionDelaySeconds >= 3600, "Give Protection a delay of an hour or more, so an unlock can't be got in a weak moment."),
        HealthItem("Accessibility service", h.accessibilityOn, "Turn the accessibility service on. Nothing is blocked while it is off."),
        HealthItem("Display over other apps", h.overlayGranted, "Needed for the lock screen that covers your apps if Accessibility is switched off."),
        HealthItem("Usage access", h.usageGranted, "Needed so the lock screen knows which app is in front."),
        HealthItem("Device administrator", h.adminActive, "Optional: turn it on and Android refuses to uninstall the app, including with adb, until it is deactivated.", optional = true),
        HealthItem("USB / wireless debugging", !h.debuggingOn, "Turn it off in Developer options. A connected computer can remove this app while it is on."),
        HealthItem("Developer options", !h.developerOptionsOn, "Turn Developer options off. It is where debugging is switched on."),
        HealthItem("Multiple users", !h.multipleUsers, "Turn off Settings, System, Multiple users. A second user or guest has its own copy of apps, outside this app."),
        HealthItem("Loosening lock", h.freezeLockOn, "Optional: turn it on so nothing can be loosened in your risky hours.", optional = true)
    )

    /** Items that are not fine. */
    fun open(h: HealthInput) = check(h).filter { !it.ok && !it.optional }
}
