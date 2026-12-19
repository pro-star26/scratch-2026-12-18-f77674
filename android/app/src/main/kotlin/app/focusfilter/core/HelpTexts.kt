package app.focusfilter.core

/**
 * Help shown behind an info icon or a "More" link, by key, so a test can check every key the screens use has text
 * (SUITE-SPEC §8: one sentence of at most 140 characters, then More for the rest).
 */
object HelpTexts {
    class Entry(val title: String, val text: String)

    const val FIRST_MAX = 140

    val all: Map<String, Entry> = linkedMapOf(
        "delays" to Entry("Delays", "Tightening is always instant. A longer delay applies at once; a shorter one waits out the current delay."),
        "ways-around" to Entry("Ways around protection", "Each orange line is a way around Protection that is open right now. Tap it for what to do. The strongest fix is outside the app: someone else keeps your lock-screen PIN."),
        "friend-code" to Entry("Friend code", "With a friend code on, anything that loosens needs a fresh 6-digit code from a friend's authenticator app, on top of its delay. The break in a strict session needs one too. Tightening never needs one."),
        "browsers" to Entry("Browsers", "Pick one browser with the extension in it: it is then the only way to open web pages (a require browser line in Rules). Or write  require extension firefox-nightly  to guard a browser without blocking the others. A Chromium browser's heartbeat can lag by up to a minute."),
        "protected-pages" to Entry("Protected pages", "While Protection is on, the app-info page (Uninstall / Force stop), installers, developer options and the clock are blocked. Device administrator is optional: it stops the app being uninstalled, including by adb from a computer, until it is deactivated (a protected page). Without it everything else still works. If Accessibility, Display over other apps or Usage access gets switched off, your apps are covered until it is back on. Calls, the notification shade, Settings, the home screen and this app keep working."),
        "allowed-apps" to Entry("What stays open", "Apps that stay usable during the repeating schedules. Removing one is instant; adding one waits for the delay below."),
        "downtime-screen" to Entry("Screen during downtime", "These apply during any downtime, switch on and off at once with no delay, and follow a downtime that is already running. While one is on, it is switched back on if something turns it off. Each goes back to how it was when downtime ends."),
        "wind-down" to Entry("Wind-down", "In the minutes before a scheduled downtime starts, the screen calms down: dimmer, and optionally extra dim and black and white. 0 minutes turns it off. It needs the same permissions as Screen during downtime. A longer wind-down, dimmer screen or an effect switched on applies at once; the opposite waits for the scheduled-downtime delay."),
        "downtime-media" to Entry("Music and video", "Allowed apps are left alone. Turning these two off waits for the scheduled-downtime delay. With Protection on and Notification access granted, the Notification access settings page is guarded too."),
        "app-review" to Entry("App review", "When on, an app you install after turning this on is blocked until it has been checked against your rules. Only the app's name and package name, its Android category, where it was installed from and whether it is a browser are sent, to Anthropic's API, using your own key (an Anthropic API key from console.anthropic.com, not your claude.ai login). If the check can't be done (no internet, wrong key), the new app stays blocked. Apps you already had are left alone until a review decides."),
        "my-blocks" to Entry("Blocked by you", "Apps you block yourself. The review never changes these, and blocking is instant. Unblocking waits for the review delay. An app stays on this list after it is uninstalled, so installing it again does not unblock it."),
        "never-reviewed" to Entry("Never reviewed", "The review can never block or change these. Adding an app waits for the review delay; taking one back is instant."),
        "sync" to Entry("Sync", "Use the same GitHub token (gist permission only) and gist id as the browser extension. This phone reads focus-rules.json, settings.json and lock.json from the gist and writes its own device file every 5 minutes. Anything that loosens still waits for its delay here, and a lock can't be ended early through the gist. The token is encrypted with a key kept in Android's Keystore and is only ever sent to GitHub."),
        "ai-choice" to Entry("Which AI", "The same choices as the Firefox extension. If the local model is off, Anthropic is asked instead, so stopping the server is no way round. That needs your API key. With no key, nothing new is reviewed while the server is off. Asking Anthropic less, or using Haiku instead of Sonnet, waits for the review delay."),
        "not-here" to Entry("Not on this device", "These lines came from another device's rules and do nothing on this phone. They stay in the shared rules file so that device keeps them; change them there."),
        "capture" to Entry("Screen capture", "Records the layout of the screen you open in the next 8 seconds, so the Instagram and Snapchat rules can be tuned. It contains on-screen text, so check it before sharing."),
    )

    fun entry(key: String): Entry? = all[key]

    /** The text for [key]; never empty for a key that exists. */
    fun text(key: String): String = all[key]?.text ?: ""

    /** Help that follows the rule: a first sentence of at most [FIRST_MAX] characters, More for the rest. */
    fun fits(text: String): Boolean = text.isNotBlank() && HelpText.split(text).first.length <= FIRST_MAX
}
