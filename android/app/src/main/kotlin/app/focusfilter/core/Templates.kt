package app.focusfilter.core

/** Starter command sets offered on first run and from Commands. Every line must parse (a test checks). */
object Templates {
    data class Template(val id: String, val title: String, val blurb: String, val lines: List<String>)

    val all = listOf(
        Template("night", "Quiet nights", "Downtime and a loosening lock overnight.",
            listOf("downtime 22:30-07:00 daily", "block everything when downtime", "lock 22:00-07:00 pause")),
        Template("reels", "No endless scrolling", "Blocks Reels, Spotlight and Shorts-style feeds.",
            listOf("block instagram/reels", "block snapchat/spotlight")),
        Template("deep", "Deep work session", "A 50-minute strict session that only lets calls and messages through, with one 5-minute break.",
            listOf("session deep 50m strict break 5m only com.google.android.dialer com.google.android.apps.messaging")),
        Template("morning", "Morning focus", "Starts a 90-minute session by itself every weekday at 09:00.",
            listOf("session morning 90m start 09:00 weekdays block com.instagram.android com.snapchat.android")),
        Template("drive", "Driving", "Blocks Instagram and Snapchat, and mutes them, while you are driving.",
            listOf("block com.instagram.android com.snapchat.android when driving", "mute com.instagram.android com.snapchat.android when driving")),
        Template("charge", "Phone down at night", "Blocks social apps while charging overnight.",
            listOf("block com.instagram.android com.snapchat.android when charging and 22:00-07:00")),
        Template("pause", "Think first", "A 10-second pause before Instagram and Snapchat open.",
            listOf("pause com.instagram.android 10s for 10m", "pause com.snapchat.android 10s for 10m")),
        Template("study", "Study block", "A 45-minute strict session that blocks Instagram and Snapchat, with a 5-minute break.",
            listOf("session study 45m strict break 5m block com.instagram.android com.snapchat.android")),
        Template("work", "Work hours", "Blocks Instagram and Snapchat on weekdays from 09:00 to 17:00.",
            listOf("block com.instagram.android com.snapchat.android when weekdays and 09:00-17:00")),
        Template("diet", "Social diet", "Half an hour a day each on Instagram and Snapchat.",
            listOf("limit com.instagram.android 30m", "limit com.snapchat.android 30m"))
    )

    fun byId(id: String) = all.firstOrNull { it.id == id }
}
