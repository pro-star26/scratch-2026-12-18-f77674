package app.focusfilter.mobile

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.focusfilter.core.Change
import app.focusfilter.core.RuleEffects

/**
 * The second Quick Settings tile (SUITE-SPEC §10): starts the last session you ran (or the first one you wrote). Starting
 * is tightening, so it needs no code and no wait. While a session runs, a tap opens the app; sessions are never ended
 * from a tile. Long-press opens Today, like the first tile.
 */
class SessionTile : TileService() {
    companion object {
        private const val PREFS = "ui"
        fun noteStarted(ctx: Context, name: String) { ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("lastSession", name).apply() }

        /** The session the tile starts: the last one run, while it is still written, else the first one written. */
        fun target(ctx: Context): String? {
            val names = RuleEffects.rulesOf(Store.get(ctx).rules).filter { it.action == "session" && it.name.isNotEmpty() }.map { it.name }
            val last = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("lastSession", null)
            return if (last != null && last in names) last else names.firstOrNull()
        }
    }

    override fun onStartListening() { super.onStartListening(); try { paint() } catch (e: Throwable) { } }

    private fun paint() {
        val t = qsTile ?: return
        val s = Store.get(this)
        val now = Clock.now()
        val name = target(this)
        val running = s.sessions.entries.firstOrNull { it.key != Change.LOCK_SESSION && it.value.endAt > now }
        t.icon = Icon.createWithResource(this, R.drawable.ic_tile)
        when {
            running != null -> { t.state = Tile.STATE_ACTIVE; t.label = running.key; sub(t, getString(R.string.tile_running, app.focusfilter.core.Durations.format(running.value.endAt - now))) }
            name == null -> { t.state = Tile.STATE_UNAVAILABLE; t.label = getString(R.string.tile_session); sub(t, getString(R.string.tile_add_session)) }
            else -> { t.state = Tile.STATE_INACTIVE; t.label = name; sub(t, getString(R.string.tile_tap_to_start)) }
        }
        t.contentDescription = t.label.toString() + ", " + (if (android.os.Build.VERSION.SDK_INT >= 29) t.subtitle ?: "" else "")
        t.updateTile()
    }

    private fun sub(t: Tile, text: String) { if (android.os.Build.VERSION.SDK_INT >= 29) t.subtitle = text }

    override fun onClick() {
        val s = Store.get(this)
        val now = Clock.now()
        val name = target(this)
        if (name != null && s.sessions.none { it.key != Change.LOCK_SESSION && it.value.endAt > now }) {
            Store.request(this, Change.sessionStart(name))
            paint(); FocusWidget.refresh(this)
            return
        }
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("shortcut", "today")
        if (android.os.Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 1, i, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }
}
