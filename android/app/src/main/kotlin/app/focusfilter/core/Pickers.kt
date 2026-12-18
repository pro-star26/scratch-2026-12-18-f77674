package app.focusfilter.core

/**
 * System screens that an allowed app opens for a moment: the share sheet, permission prompts, the file picker and the
 * photo picker. They are not blocked while they follow an allowed app, so allowing Photos or a chat app also lets its
 * "attach a photo" screen open. The picker's package differs between Android versions, so it is matched by name too.
 */
object Pickers {
    private val known = setOf(
        "com.android.intentresolver", "com.google.android.permissioncontroller", "com.android.permissioncontroller",
        "com.google.android.documentsui", "com.android.documentsui", "com.google.android.gms",
        "com.google.android.providers.media.module", "com.android.providers.media.module", "com.android.providers.media",
        "com.android.photopicker", "com.google.android.photopicker"
    )
    private val byName = Regex("photopicker|providers\\.media|documentsui")

    fun isPicker(pkg: String): Boolean = pkg in known || byName.containsMatchIn(pkg)
}
