package app.focusfilter.mobile

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import app.focusfilter.core.Features
import app.focusfilter.core.Options
import app.focusfilter.core.Settings as AppSettings
import app.focusfilter.core.SleepSchedule

/**
 * Screen changes for downtime: brightness (20% unless you set another), Extra dim, Night light and black and white. Each is its own switch
 * and each is applied and put back on its own, so switching one off during a downtime takes effect at once.
 *
 * What was set before is saved and put back afterwards. A put-back is checked by reading the setting again, and if it
 * did not take it is tried again on the next look, so a failed restore can no longer leave Extra dim or Night light on.
 * Brightness needs "Modify system settings"; the rest are secure settings, which Android only lets an app write after
 * a one-time grant from a computer (adb shell pm grant ... WRITE_SECURE_SETTINGS). Whatever is not permitted is skipped.
 */
object DisplayDim {
    private const val PREFS = "display_dim"
    private const val EXTRA_DIM = "reduce_bright_colors_activated"
    private const val EXTRA_DIM_LEVEL = "reduce_bright_colors_level"
    private const val NIGHT_LIGHT = "night_display_activated"
    private const val DALT_ON = "accessibility_display_daltonizer_enabled"
    private const val DALT_MODE = "accessibility_display_daltonizer"
    const val GRANT_COMMAND = "adb shell pm grant app.focusfilter.mobile android.permission.WRITE_SECURE_SETTINGS"

    /**
     * Android 12 and up don't let an app READ Extra dim, Night light and some other hidden settings, even with the write
     * grant: the read throws SecurityException. A read that fails gives null here, never a crash.
     */
    private fun readInt(ctx: Context, key: String): Int? = try {
        val raw = Settings.Secure.getString(ctx.contentResolver, key)
        raw?.toIntOrNull()
    } catch (e: Exception) { null }

    private fun readString(ctx: Context, key: String): String? = try { Settings.Secure.getString(ctx.contentResolver, key) } catch (e: Exception) { null }

    /** Downtime brightness: 20% of the 0 to 255 scale. */
    private const val DOWNTIME_LEVEL = 51

    fun canWriteBrightness(ctx: Context): Boolean = try { Settings.System.canWrite(ctx) } catch (e: Exception) { false }

    fun canWriteSecure(ctx: Context): Boolean =
        ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    /** True when Android's own Extra dim is really on right now (so the see-through layer isn't needed on top of it). */
    fun extraDimReallyOn(ctx: Context): Boolean {
        if (!canWriteSecure(ctx)) return false
        val now = readInt(ctx, EXTRA_DIM)
        // Unreadable on this Android: go by whether this app's write went through.
        return now == 1 || (now == null && prefs(ctx).getBoolean("wrote_extra", false))
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Call on every look with what should be on right now. It only acts when something changes, or when an earlier
     * put-back has not been confirmed yet.
     */
    @Synchronized
    fun sync(ctx: Context, brightness: Boolean, extraDim: Boolean, nightLight: Boolean, level: Int = DOWNTIME_LEVEL) {
        val p = prefs(ctx)
        // The old single switch stored one "active" flag; a downtime that was running across the update is put back first.
        if (p.getBoolean("active", false)) legacyRestore(ctx, p)
        val testing = SystemClock.elapsedRealtime() < testUntil
        syncBrightness(ctx, p, brightness || testing, level)
        syncSecure(ctx, p, "extra", EXTRA_DIM, extraDim || testing)
        syncSecure(ctx, p, "night", NIGHT_LIGHT, nightLight || testing)
    }

    @Volatile private var testUntil = 0L

    /**
     * Applies all three screen options for a few seconds, so the setup can be checked without waiting for downtime.
     * Returns a line saying what really changed. A downtime that is running keeps its own settings afterwards.
     */
    fun test(ctx: Context): String {
        val app = ctx.applicationContext
        testUntil = SystemClock.elapsedRealtime() + TEST_MS
        sync(app, true, true, true)
        GuardService.instance?.dimTest(TEST_MS)
        val report = status(app)
        Handler(Looper.getMainLooper()).postDelayed({ testUntil = 0L; val s = Store.get(app); val now = Clock.now()
            val d = app.let { downtimeNow(s, now) }
            sync(app, d && s.isOn(Features.DIM_BRIGHT), d && s.isOn(Features.DIM_EXTRA), d && s.isOn(Features.DIM_NIGHT), Options.level(Options.value(s, Options.DT_BRIGHT))) }, TEST_MS + 200L)
        return report
    }

    private const val TEST_MS = 6_000L

    private fun downtimeNow(s: AppSettings, now: Long): Boolean = SleepSchedule.status(s.schedules, now).active

    /** What the screen settings really are right now, read back from the system. */
    fun status(ctx: Context): String {
        val cr = ctx.contentResolver
        fun sec(k: String, wrote: String): String = if (!canWriteSecure(ctx)) "not allowed yet" else when (readInt(ctx, k)) {
            1 -> "on"
            0 -> "off"
            else -> if (prefs(ctx).getBoolean(wrote, false)) "on (set by this app)" else "off (can't be read on this Android)"
        }
        val bright = if (!canWriteBrightness(ctx)) "not allowed yet" else try { (Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 0) * 100 / 255).toString() + "%" } catch (e: Exception) { "?" }
        return "Extra dim ${sec(EXTRA_DIM, "wrote_extra")} · Night light ${sec(NIGHT_LIGHT, "wrote_night")} · Brightness $bright"
    }

    private fun syncBrightness(ctx: Context, p: android.content.SharedPreferences, want: Boolean, level: Int) {
        val active = p.getBoolean("on_bright", false)
        if (!want && !active) return
        if (!canWriteBrightness(ctx)) return
        val cr = ctx.contentResolver
        try {
            if (want && !active) {
                p.edit().putBoolean("on_bright", true)
                    .putInt("was_bright", Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128))
                    .putInt("was_bright_mode", Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, 0)).apply()
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                writeLevel(ctx, p, level)
            } else if (want && active && p.getInt("cur_level", -1) != level) {
                // The wind-down turned into the downtime, an option changed, or the last write didn't take: (re)write it.
                writeLevel(ctx, p, level)
            } else if (!want && active) {
                val back = p.getInt("was_bright", 128).coerceAtLeast(10)
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, back)
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, p.getInt("was_bright_mode", 0))
                if (Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, -1) == back) {
                    p.edit().remove("on_bright").remove("was_bright").remove("was_bright_mode").apply()
                }
            }
        } catch (x: Exception) {
            // tried again on the next look
        }
    }

    /** Writes the brightness and reads it back. When Android didn't keep it, "cur_level" stays unset so the next look tries again. */
    private fun writeLevel(ctx: Context, p: android.content.SharedPreferences, level: Int) {
        val cr = ctx.contentResolver
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, level)
        // Newer Pixels also keep the brightness as a 0 to 1 number; written too, where Android allows it.
        try { Settings.System.putFloat(cr, "screen_brightness_float", level / 255f) } catch (e: Exception) { }
        val got = try { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, -1) } catch (e: Exception) { -1 }
        if (got == level) p.edit().putInt("cur_level", level).putString("bright_note", "Set to " + (level * 100 / 255) + "%").apply()
        else p.edit().remove("cur_level").putString("bright_note", "Android didn't keep the change (it reads " + (if (got < 0) "nothing" else (got * 100 / 255).toString() + "%") + "). Trying again.").apply()
    }

    /** What the last brightness change did, for the Screen section. */
    fun brightNote(ctx: Context): String? = prefs(ctx).getString("bright_note", null)

    /**
     * One on/off secure setting (Extra dim, Night light). [name] keys the saved state.
     * "dirty" means this app switched it on and has not confirmed putting it back; if that is still the case at the
     * next start, the 1 it finds is this app's leftover, not the person's own choice, so it is put back to 0.
     * While it is wanted it is switched on again if something turned it off (Extra dim has its own "turn off
     * automatically" and the system can clear it); switching the option off in this app is what ends it.
     * Extra dim is also set to its strongest, because at a low strength it can be hard to see; the old strength comes back.
     */
    private fun syncSecure(ctx: Context, p: android.content.SharedPreferences, name: String, setting: String, want: Boolean) {
        val active = p.getBoolean("on_$name", false)
        if (!want && !active) return
        if (!canWriteSecure(ctx)) return
        val cr = ctx.contentResolver
        try {
            if (want) {
                if (!active) {
                    // The current value can't be read on newer Android, so it is taken to be off (which is how it is put back).
                    val cur = readInt(ctx, setting) ?: 0
                    val prior = if (p.getBoolean("dirty_$name", false)) 0 else cur
                    val e = p.edit().putBoolean("on_$name", true).putBoolean("dirty_$name", true).putInt("was_$name", prior)
                    if (setting == EXTRA_DIM) {
                        val lvl = readString(ctx, EXTRA_DIM_LEVEL)
                        if (lvl != null) e.putString("was_level", lvl) else e.remove("was_level")
                    }
                    e.apply()
                    if (setting == EXTRA_DIM) Settings.Secure.putInt(cr, EXTRA_DIM_LEVEL, 100)
                }
                // Writing the value it already has changes nothing, so this is safe to repeat on every look.
                if (readInt(ctx, setting) != 1) Settings.Secure.putInt(cr, setting, 1)
                p.edit().putBoolean("wrote_$name", true).apply()
            } else {
                val prior = p.getInt("was_$name", 0)
                Settings.Secure.putInt(cr, setting, prior)
                if (setting == EXTRA_DIM) {
                    val lvl = p.getString("was_level", null)
                    if (lvl != null) Settings.Secure.putString(cr, EXTRA_DIM_LEVEL, lvl)
                }
                val back = readInt(ctx, setting)
                // If it can't be read, the write above is all there is to check.
                if (back == null || back == prior) {
                    p.edit().remove("on_$name").remove("was_$name").remove("dirty_$name").remove("was_level").remove("wrote_$name").apply()
                }
            }
        } catch (x: Exception) {
            // tried again on the next look
        }
    }

    /** Black and white (colour correction set to grayscale), put back as it was afterwards. Needs the secure-settings grant. */
    @Synchronized
    fun syncMono(ctx: Context, want: Boolean) {
        val p = prefs(ctx)
        val active = p.getBoolean("monoActive", false)
        if (!want && !active) return
        if (!canWriteSecure(ctx)) return
        val cr = ctx.contentResolver
        try {
            if (want && !active) {
                val on = readInt(ctx, DALT_ON) ?: 0
                val dirty = p.getBoolean("dirty_mono", false)
                p.edit().putBoolean("monoActive", true).putBoolean("dirty_mono", true)
                    .putInt("daltOn", if (dirty) 0 else on)
                    .putInt("daltMode", if (dirty) -1 else (readInt(ctx, DALT_MODE) ?: -1)).apply()
                Settings.Secure.putInt(cr, DALT_MODE, 0) // 0 = monochromacy (grayscale)
                Settings.Secure.putInt(cr, DALT_ON, 1)
            } else if (!want && active) {
                val on = p.getInt("daltOn", 0)
                Settings.Secure.putInt(cr, DALT_ON, on)
                Settings.Secure.putInt(cr, DALT_MODE, p.getInt("daltMode", -1))
                val backOn = readInt(ctx, DALT_ON)
                if (backOn == null || backOn == on) {
                    p.edit().remove("monoActive").remove("dirty_mono").remove("daltOn").remove("daltMode").apply()
                }
            }
        } catch (x: Exception) {
            // tried again on the next look
        }
    }

    /** Puts back what the one-switch version of this had saved. */
    private fun legacyRestore(ctx: Context, p: android.content.SharedPreferences) {
        val cr = ctx.contentResolver
        if (p.getBoolean("didBright", false) && canWriteBrightness(ctx)) try {
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, p.getInt("bright", 128).coerceAtLeast(10))
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, p.getInt("mode", 0))
        } catch (x: Exception) { }
        if (p.getBoolean("didSecure", false) && canWriteSecure(ctx)) try {
            // These two were set by this app for the downtime, so they go back off.
            Settings.Secure.putInt(cr, EXTRA_DIM, 0)
            Settings.Secure.putInt(cr, NIGHT_LIGHT, 0)
        } catch (x: Exception) { }
        p.edit().remove("active").remove("didBright").remove("didSecure").remove("bright").remove("mode").remove("xdim").remove("night").apply()
    }
}
