package app.focusfilter.mobile

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.focusfilter.core.Change
import app.focusfilter.core.RuleEffects

/**
 * Quick Settings tile. Tap to start the first focus session you have written (a `session` line in Commands). While one is
 * running the tile shows it and a tap just opens the app: sessions are never ended from here. Starting is tightening, so
 * it needs no code and no wait.
 */
class FocusTile : TileService() {
    override fun onStartListening() { super.onStartListening(); try { paint() } catch (e: Throwable) { } }

    private fun sub(t: Tile, text: String) { if (android.os.Build.VERSION.SDK_INT >= 29) t.subtitle = text }

    private fun paint() {
        val t = qsTile ?: return
        val s = Store.get(this)
        val now = Clock.now()
        val declared = RuleEffects.rulesOf(s.rules).filter { it.action == "session" }
        // The three states (SUITE-SPEC §8): free, locked, waiting. Android draws a tile as on or off, so locked and
        // waiting show as on, and the word and time say which.
        val g = app.focusfilter.core.Glance.of(s, now)
        t.icon = Icon.createWithResource(this, R.drawable.ic_tile)
        val left = g.until?.let { app.focusfilter.core.Durations.format(it - now) }
        when (g.state) {
            app.focusfilter.core.Glance.State.LOCKED -> { t.state = Tile.STATE_ACTIVE; t.label = "Locked"; sub(t, if (left != null) "$left left" else g.reason) }
            app.focusfilter.core.Glance.State.WAITING -> { t.state = Tile.STATE_ACTIVE; t.label = "Waiting"; sub(t, if (left != null) "Applies in $left" else g.reason) }
            app.focusfilter.core.Glance.State.FREE -> { t.state = Tile.STATE_INACTIVE; t.label = "Free"; sub(t, if (declared.isEmpty()) "Add a session" else "Tap to start " + declared.first().name) }
        }
        t.updateTile()
    }

    override fun onClick() {
        val s = Store.get(this)
        val now = Clock.now()
        val declared = RuleEffects.rulesOf(s.rules).filter { it.action == "session" }
        val free = declared.firstOrNull { s.sessions[it.name]?.endAt?.let { e -> e > now } != true }
        if (free?.name != null && s.sessions.none { it.value.endAt > now }) {
            Store.request(this, Change.sessionStart(free.name!!))
            paint(); FocusWidget.refresh(this)
            return
        }
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("shortcut", "today")
        if (android.os.Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }
}
