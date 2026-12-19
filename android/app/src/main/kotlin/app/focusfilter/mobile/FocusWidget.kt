package app.focusfilter.mobile

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.focusfilter.core.Change
import app.focusfilter.core.RuleEffects
import app.focusfilter.core.SleepSchedule

/** Home screen widget: shows the running focus session, or starts the first one you have written when tapped. */
class FocusWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        try { for (id in ids) manager.updateAppWidget(id, views(context)) } catch (e: Throwable) { }
    }

    override fun onReceive(context: Context, intent: Intent) {
        try { super.onReceive(context, intent) } catch (e: Throwable) { }
        if (intent.action == ACTION_START) try {
            val s = Store.get(context)
            val now = Clock.now()
            val free = RuleEffects.rulesOf(s.rules).firstOrNull { it.action == "session" && it.name != null }
            if (free != null && s.sessions.none { it.value.endAt > now }) Store.request(context, Change.sessionStart(free.name!!))
            else context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("shortcut", if (s.sessions.any { it.value.endAt > now }) "session" else ""))
            refresh(context)
        } catch (e: Throwable) { }
    }

    companion object {
        const val ACTION_START = "app.focusfilter.mobile.WIDGET_START"

        private fun views(ctx: Context): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget_focus)
            val s = Store.get(ctx)
            val now = Clock.now()
            val declared = RuleEffects.rulesOf(s.rules).filter { it.action == "session" }
            // The three states (SUITE-SPEC §8): Free (muted), Locked (red), Waiting (orange), with the time left.
            val g = app.focusfilter.core.Glance.of(s, now)
            val left = g.until?.let { app.focusfilter.core.Durations.format(it - now) }
            v.setTextViewText(R.id.widget_title, g.state.word)
            v.setTextViewText(R.id.widget_sub, when (g.state) {
                app.focusfilter.core.Glance.State.LOCKED -> g.reason + (if (left != null) " · $left left" else "")
                app.focusfilter.core.Glance.State.WAITING -> if (left != null) "Applies in $left" else g.reason
                app.focusfilter.core.Glance.State.FREE -> if (declared.isNotEmpty()) "Tap to start " + declared.first().name else app.focusfilter.core.NextUp.text(s, now).ifEmpty { "Add a session in Rules" }
            })
            // If the guard isn't running, say so: being "Free" or "Locked" means nothing then.
            val ok = try { Watchdog.isServiceEnabled(ctx) && GuardService.instance != null } catch (e: Throwable) { true }
            if (!ok) v.setTextViewText(R.id.widget_sub, "Blocking is off: open the app")
            v.setTextColor(R.id.widget_title, app.focusfilter.core.Glance.color(g.state, app.focusfilter.core.SuiteColors.DARK))
            val pi = PendingIntent.getBroadcast(ctx, 11, Intent(ctx, FocusWidget::class.java).setAction(ACTION_START), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            v.setOnClickPendingIntent(R.id.widget_root, pi)
            return v
        }

        fun refresh(ctx: Context) {
            try {
                val m = AppWidgetManager.getInstance(ctx)
                val ids = m.getAppWidgetIds(ComponentName(ctx, FocusWidget::class.java))
                for (id in ids) m.updateAppWidget(id, views(ctx))
            } catch (e: Throwable) { }
        }
    }
}
