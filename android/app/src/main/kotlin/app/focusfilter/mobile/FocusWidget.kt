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
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) { for (id in ids) manager.updateAppWidget(id, views(context)) }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_START) {
            val s = Store.get(context)
            val now = Clock.now()
            val free = RuleEffects.rulesOf(s.rules).firstOrNull { it.action == "session" && it.name != null }
            if (free != null && s.sessions.none { it.value.endAt > now }) Store.request(context, Change.sessionStart(free.name!!))
            else context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("shortcut", if (s.sessions.any { it.value.endAt > now }) "session" else ""))
            refresh(context)
        }
    }

    companion object {
        const val ACTION_START = "app.focusfilter.mobile.WIDGET_START"

        private fun views(ctx: Context): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget_focus)
            val s = Store.get(ctx)
            val now = Clock.now()
            val running = s.sessions.entries.firstOrNull { it.value.endAt > now }
            val declared = RuleEffects.rulesOf(s.rules).filter { it.action == "session" }
            if (running != null) {
                v.setTextViewText(R.id.widget_title, "Focus: " + running.key + (if (running.value.strict) " (strict)" else ""))
                v.setTextViewText(R.id.widget_sub, "until " + SleepSchedule.formatClock(running.value.endAt, now))
            } else if (declared.isNotEmpty()) {
                v.setTextViewText(R.id.widget_title, "Start " + declared.first().name)
                v.setTextViewText(R.id.widget_sub, app.focusfilter.core.NextUp.text(s, now).ifEmpty { "Tap to begin" })
            } else {
                v.setTextViewText(R.id.widget_title, "Focus")
                v.setTextViewText(R.id.widget_sub, app.focusfilter.core.NextUp.text(s, now).ifEmpty { "Add a session in Rules" })
            }
            // Green when the guard is running, amber when it isn't.
            val ok = try { Watchdog.isServiceEnabled(ctx) && GuardService.instance != null } catch (e: Throwable) { true }
            v.setTextColor(R.id.widget_title, if (ok) app.focusfilter.core.SuiteColors.DARK.green else app.focusfilter.core.SuiteColors.DARK.orange)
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
