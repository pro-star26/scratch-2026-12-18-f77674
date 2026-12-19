package app.focusfilter.mobile

import android.content.Context
import app.focusfilter.core.CrashPolicy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps the text of the last crash (and a few "did it work" notes from the service) on the phone, so it can be read and
 * copied in the app without a computer. Nothing here is sent anywhere.
 */
object CrashLog {
    private const val PREFS = "crashlog"
    @Volatile private var installed = false

    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Remembers any crash from now on, then lets Android carry on as it would have. */
    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { record(app, e) } catch (x: Throwable) { }
            // A worker thread failing must not take the process (and with it the accessibility service) down: two
            // crashes in a minute and Android stops restarting the service until the phone restarts. See CrashPolicy.
            val isMain = t === android.os.Looper.getMainLooper().thread
            if (CrashPolicy.swallow(isMain)) {
                try { note(app, "thread", "${t.name}: ${e.javaClass.simpleName}") } catch (x: Throwable) { }
            } else previous?.uncaughtException(t, e)
        }
    }

    fun record(ctx: Context, e: Throwable) {
        val text = stamp() + "\n" + android.util.Log.getStackTraceString(e).lines().take(40).joinToString("\n")
        p(ctx).edit().putString("last", text).apply()
    }

    fun last(ctx: Context): String? = p(ctx).getString("last", null)

    fun clear(ctx: Context) { p(ctx).edit().remove("last").apply() }

    /** A short note from the service, for the self-check (for example whether Instagram was opened on Messages). */
    fun note(ctx: Context, key: String, text: String) {
        p(ctx).edit().putString("note_$key", stamp() + " " + text).apply()
    }

    fun noteOf(ctx: Context, key: String): String? = p(ctx).getString("note_$key", null)

    private fun stamp(): String = SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date())
}
