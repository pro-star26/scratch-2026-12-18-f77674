package app.focusfilter.mobile

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent

/**
 * A block screen only covers an app; it does not stop what the app is playing. When something is blocked this sends
 * "pause" to the media player, which stops music and video in players that listen for media keys (nearly all of them).
 * Android does not tell an ordinary app which app is playing, so this is done when a block screen goes up, not for
 * apps playing in the background.
 */
object MediaGuard {
    private var lastAt = 0L

    fun pause(ctx: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAt < 2_000L) return
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (!am.isMusicActive) return
            lastAt = now
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        } catch (e: Exception) {
            // best effort
        }
    }
}
