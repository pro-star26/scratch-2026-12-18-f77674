package app.focusfilter.mobile

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import app.focusfilter.core.BlockSchedule
import app.focusfilter.core.Policy
import app.focusfilter.core.Features
import app.focusfilter.core.Settings

/**
 * Keeps music and video from blocked apps stopped, whether or not the app is on screen. Needs Notification access
 * (see [MediaListener]). Two things call it: the listener, the moment a player starts or resumes, and the guard
 * service on every look, which covers a downtime or blocking schedule starting while something is already playing.
 */
object MediaEnforcer {
    private val lastStop = HashMap<String, Long>()

    fun hasAccess(ctx: Context): Boolean = try {
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .isNotificationListenerAccessGranted(ComponentName(ctx, MediaListener::class.java))
        } else {
            val me = ComponentName(ctx, MediaListener::class.java).flattenToString()
            (android.provider.Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: "").split(":").contains(me)
        }
    } catch (e: Exception) { false }

    private fun exempt(ctx: Context, pkg: String) = pkg == ctx.packageName || pkg == "com.android.systemui" || pkg == "android"

    private fun playing(c: MediaController): Boolean {
        val st = c.playbackState?.state ?: return false
        return st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING || st == PlaybackState.STATE_FAST_FORWARDING ||
            st == PlaybackState.STATE_REWINDING || st == PlaybackState.STATE_SKIPPING_TO_NEXT || st == PlaybackState.STATE_SKIPPING_TO_PREVIOUS
    }

    /** Pauses [c] if it is playing and its app is blocked now. */
    fun stopIfBlocked(ctx: Context, c: MediaController, settings: Settings? = null, now: Long = Clock.now()) {
        try {
            val pkg = c.packageName ?: return
            if (!playing(c)) return
            val s = settings ?: BlockSchedule.effective(Store.get(ctx), now)
            if (!Policy.stopsMedia(pkg, s, now, exempt(ctx, pkg))) return
            // A player can fire several state changes while it stops; once a second per app is plenty.
            val t = SystemClock.elapsedRealtime()
            if (t - (lastStop[pkg] ?: 0L) < 1_000L) return
            lastStop[pkg] = t
            c.transportControls.pause()
        } catch (e: Exception) {
            // best effort
        }
    }

    /** Pauses whatever [pkg] is playing, blocked or not: used when its picture-in-picture window is found. Needs Notification access. */
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Makes [pkg] stop making sound. Pauses its media session (needs notification access) and, since a picture-in-picture
     * window that has just been closed can keep playing with no session to pause, also takes audio focus for a moment:
     * players give up their audio when another app takes it for good. Repeated a few times because the sound can outlast the window.
     */
    fun silence(ctx: Context, pkg: String) {
        if (pkg == ctx.packageName) return
        val app = ctx.applicationContext
        pausePackage(app, pkg)
        try {
            val am = app.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setOnAudioFocusChangeListener { }.build()
            am.requestAudioFocus(req)
            main.postDelayed({ try { am.abandonAudioFocusRequest(req) } catch (e: Exception) { } }, 2500L)
        } catch (e: Exception) { }
        for (d in longArrayOf(700L, 1800L)) main.postDelayed({ pausePackage(app, pkg) }, d)
    }

    fun pausePackage(ctx: Context, pkg: String) {
        if (!hasAccess(ctx)) return
        try {
            val m = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            for (c in m.getActiveSessions(ComponentName(ctx, MediaListener::class.java))) if (c.packageName == pkg && playing(c)) c.transportControls.pause()
        } catch (e: Exception) {
            // best effort
        }
    }

    /** Looks at everything playing right now. */
    fun sweep(ctx: Context, s: Settings, now: Long) {
        if (!s.isOn(Features.MEDIA_ENFORCE) || !hasAccess(ctx)) return
        try {
            val m = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            for (c in m.getActiveSessions(ComponentName(ctx, MediaListener::class.java))) stopIfBlocked(ctx, c, s, now)
        } catch (e: Exception) {
            // best effort
        }
    }
}
