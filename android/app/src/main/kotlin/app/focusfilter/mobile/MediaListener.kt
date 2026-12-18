package app.focusfilter.mobile

import android.content.ComponentName
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.focusfilter.core.RuleEffects

/**
 * Exists only so Android will let this app ask which apps are playing media (that is what Notification access
 * unlocks). It never reads or stores a notification. While "keep music and video stopped" is on, it pauses playback
 * from any app that is blocked at that moment, the instant the app starts or resumes, so pressing play in the
 * notification shade does not bring it back.
 */
class MediaListener : NotificationListenerService() {
    private val handler = Handler(Looper.getMainLooper())
    private var manager: MediaSessionManager? = null
    private val watched = HashMap<MediaController, MediaController.Callback>()

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list -> watch(list ?: emptyList()) }

    override fun onListenerConnected() {
        super.onListenerConnected()
        try {
            val m = getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
            manager = m
            val me = ComponentName(this, MediaListener::class.java)
            m.addOnActiveSessionsChangedListener(sessionsChanged, me, handler)
            watch(m.getActiveSessions(me))
        } catch (e: Exception) {
            // Without the permission this does nothing; the settings screen shows that it is needed.
        }
    }

    /**
     * `mute` lines: a notification from an app that a mute line covers right now is put away for 15 minutes (snoozed, so it
     * comes back afterwards). Calls, alarms, navigation, media controls, progress and ongoing or foreground-service
     * notifications are never touched. The text of a notification is never read.
     */
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            val pkg = sbn.packageName ?: return
            if (pkg == packageName) return
            val n = sbn.notification ?: return
            if (sbn.isOngoing || !sbn.isClearable || (n.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return
            if (n.category in setOf(Notification.CATEGORY_CALL, Notification.CATEGORY_ALARM, Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_TRANSPORT,
                    Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SERVICE, Notification.CATEGORY_STATUS, Notification.CATEGORY_SYSTEM)) return
            val s = Store.get(this)
            if (s.rules.none { it.trimStart().startsWith("mute", ignoreCase = true) }) return
            val now = Clock.now()
            val usage = try { UsageStore.snapshot(this, now) } catch (e: Throwable) { emptyMap() }
            val tags = try { if (RuleEffects.categories(s.rules).isEmpty()) emptyList() else AppReviewer.mergedTags(this, s)[pkg].orEmpty() } catch (e: Throwable) { emptyList() }
            val res = RuleEffects.forApp(s, pkg, now, java.time.ZoneId.systemDefault(), usage, tags) ?: return
            if (res.mute) snoozeNotification(sbn.key, 15 * 60_000L)
        } catch (e: Throwable) {
            // muting is a convenience; never let it crash the listener
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        stopWatching()
        try { manager?.removeOnActiveSessionsChangedListener(sessionsChanged) } catch (e: Exception) { }
    }

    override fun onDestroy() {
        stopWatching()
        super.onDestroy()
    }

    private fun stopWatching() {
        watched.forEach { (c, cb) -> try { c.unregisterCallback(cb) } catch (e: Exception) { } }
        watched.clear()
    }

    private fun watch(list: List<MediaController>) {
        stopWatching()
        for (c in list) {
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    MediaEnforcer.stopIfBlocked(this@MediaListener, c)
                }
            }
            try { c.registerCallback(cb, handler); watched[c] = cb } catch (e: Exception) { }
            MediaEnforcer.stopIfBlocked(this, c)
        }
    }
}
