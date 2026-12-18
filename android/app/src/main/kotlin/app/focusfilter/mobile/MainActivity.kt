package app.focusfilter.mobile

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import app.focusfilter.core.ManualPages
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import app.focusfilter.core.*

/**
 * The settings screen. Drawn in code (no layout files, no libraries) in an iOS-style "inset grouped"
 * look: a large title, small grey section headings, white rounded cards with hairline dividers, blue
 * actions, green switches. Follows the phone's light / dark setting.
 *
 * The screen is rebuilt only when something it shows has actually changed, so typing, scrolling and
 * open dialogs are never interrupted by a background refresh.
 */
class MainActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var container: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var noticeBar: LinearLayout
    private lateinit var dockBar: LinearLayout
    private var noticeHide: Runnable? = null
    private val live = ArrayList<Pair<TextView, () -> String>>()
    private var curBody: LinearLayout? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastSig: String? = null

    private val refresher = object : Runnable {
        override fun run() {
            if (currentFocus !is EditText) refreshIfChanged()
            tickLive()
            handler.postDelayed(this, 3000)
        }
    }

    // Form state lives here so it survives a rebuild of the screen. Everything starts empty on purpose:
    private val formDays = mutableSetOf<Int>()
    private var formStart = "22:00"
    private var formEnd = "07:00"
    private var bsTarget = Features.IG_REELS
    private val bsDays = mutableSetOf<Int>()
    private var bsStart = "20:00"
    private var bsEnd = "23:00"

    // ---------------------------------------------------------------- palette (follows light / dark)
    /** 0 = follow the phone, 1 = always light, 2 = always dark. A display choice, so it needs no delay. */
    private var themeMode: Int
        get() = getSharedPreferences("ui", Context.MODE_PRIVATE).getInt("theme_mode", 0)
        set(v) { getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putInt("theme_mode", v).apply() }
    private val dark: Boolean
        get() = when (themeMode) {
            1 -> false
            2 -> true
            else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
    /** Dialogs, pickers and the time picker follow the same choice as the rest of the screen. */
    private val dialogTheme: Int
        get() = if (dark) AlertDialog.THEME_DEVICE_DEFAULT_DARK else AlertDialog.THEME_DEVICE_DEFAULT_LIGHT
    private val cBg get() = if (dark) 0xFF000000.toInt() else 0xFFF2F2F7.toInt()
    private val cCard get() = if (dark) (if (blackUi) 0xFF0C0C0E.toInt() else 0xFF1C1C1E.toInt()) else 0xFFFFFFFF.toInt()
    private val cLabel get() = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
    private val cSecondary get() = if (dark) 0xFF98989F.toInt() else 0xFF6C6C70.toInt()
    private val cSeparator get() = if (dark) (if (blackUi) 0xFF2A2A2D.toInt() else 0xFF38383A.toInt()) else 0xFFD1D1D6.toInt()
    private var accentI = 0
    private var compactUi = false
    private var blackUi = false
    private var textScale = 1f
    private var cornerStyle = 1
    private var listIcons = true
    private var tabLabels = true
    private var lastHeader: LinearLayout? = null
    private var lastCard: LinearLayout? = null
    private var slideDir = 0
    private var bounceNext = false
    private var swipeConsumed = false
    private var swipeX = 0f
    private var swipeY = 0f
    private var screenTimeCache: Map<String, Long>? = null
    private val accentNames = listOf("Blue", "Indigo", "Purple", "Pink", "Red", "Orange", "Green", "Teal", "Graphite")
    private val blockStyleNames = listOf("Standard", "Minimal (plain black)", "Breathing")
    private val cBlue get() = when (accentI) {
        1 -> if (dark) 0xFF7D7AFF.toInt() else 0xFF5856D6.toInt()
        2 -> if (dark) 0xFFBF5AF2.toInt() else 0xFFAF52DE.toInt()
        3 -> if (dark) 0xFFFF6482.toInt() else 0xFFFF2D55.toInt()
        4 -> if (dark) 0xFFFF453A.toInt() else 0xFFFF3B30.toInt()
        5 -> if (dark) 0xFFFF9F0A.toInt() else 0xFFFF9500.toInt()
        6 -> if (dark) 0xFF32D74B.toInt() else 0xFF30B650.toInt()
        7 -> if (dark) 0xFF40C8E0.toInt() else 0xFF30B0C7.toInt()
        8 -> if (dark) 0xFFAEAEB2.toInt() else 0xFF636366.toInt()
        else -> if (dark) 0xFF0A84FF.toInt() else 0xFF007AFF.toInt()
    }
    private val cGreen get() = if (dark) 0xFF30D158.toInt() else 0xFF34C759.toInt()
    private val cRed get() = if (dark) 0xFFFF453A.toInt() else 0xFFFF3B30.toInt()
    private val cOrange get() = if (dark) 0xFFFF9F0A.toInt() else 0xFFFF9500.toInt()
    private val cFill get() = if (dark) (if (blackUi) 0xFF242427.toInt() else 0xFF3A3A3C.toInt()) else 0xFFE5E5EA.toInt()
    private val cDisabled get() = if (dark) 0xFF636366.toInt() else 0xFFAEAEB2.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadLook()
        CrashLog.install(this)
        title = "Focus Filter Suite"
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        Watchdog.ensureRepeating(this)

        scroll = ScrollView(this).apply {
            setBackgroundColor(cBg)
            isVerticalScrollBarEnabled = false
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(40))
        }
        scroll.addView(root, android.widget.FrameLayout.LayoutParams(minOf(resources.displayMetrics.widthPixels, dp(640)), wrap).apply { gravity = Gravity.CENTER_HORIZONTAL })
        bottomBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE; setPadding(dp(8), dp(6), dp(8), dp(6)) }
        noticeBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        dockBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE; setPadding(dp(16), dp(6), dp(16), dp(8)) }
        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
            addView(scroll, LinearLayout.LayoutParams(match, 0, 1f))
            addView(noticeBar, LinearLayout.LayoutParams(match, wrap).apply { setMargins(dp(12), 0, dp(12), dp(6)) })
            addView(dockBar, LinearLayout.LayoutParams(match, wrap))
            addView(bottomBar, LinearLayout.LayoutParams(match, wrap))
        }
        setContentView(container)
        applyBarStyle()
        // Targeting Android 15+ draws apps edge to edge, so keep the content clear of the system bars.
        container.setOnApplyWindowInsetsListener { v, insets ->
            var il = 0; var it0 = 0; var ir = 0; var ib = 0
            if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                il = b.left; it0 = b.top; ir = b.right; ib = b.bottom
            } else {
                @Suppress("DEPRECATION")
                run { il = insets.systemWindowInsetLeft; it0 = insets.systemWindowInsetTop; ir = insets.systemWindowInsetRight; ib = insets.systemWindowInsetBottom }
            }
            v.setPadding(il, it0, ir, 0)
            bottomBar.setPadding(dp(8), dp(6), dp(8), dp(6) + ib)
            insets
        }
        container.requestApplyInsets()
        setupShortcuts()
        handler.post { handleShortcut(intent) }
    }

    /** Dark icons on the light theme, light icons on the dark theme. */
    private fun applyBarStyle() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
            } else if (Build.VERSION.SDK_INT >= 23) {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
        } catch (e: Exception) {
            // cosmetic only
        }
    }

    override fun onResume() {
        super.onResume()
        lastSig = null
        render()
        OwnerMode.sync(this, force = true)
        LockService.ensure(this)
        handler.postDelayed(refresher, 3000)
        maybeFirstRun()
        maybeTour()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refresher)
    }

    // ---------------------------------------------------------------- small building blocks
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun label(s: String, size: Float, color: Int = cLabel, medium: Boolean = false): TextView =
        TextView(this).apply {
            text = s
            textSize = size * textScale
            setTextColor(color)
            if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

    private fun fill(color: Int, radiusDp: Int, oval: Boolean = false): GradientDrawable =
        GradientDrawable().apply {
            if (oval) shape = GradientDrawable.OVAL else cornerRadius = dp(radiusDp) * listOf(0.3f, 1f, 1.5f)[cornerStyle]
            setColor(color)
        }

    private fun pressable(v: View) {
        val tv = TypedValue()
        if (theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true) && Build.VERSION.SDK_INT >= 23) {
            v.foreground = getDrawable(tv.resourceId)
        }
    }

    private fun largeTitle(s: String, sub: String?) {
        curBody = null
        root.addView(label(s, 34f, cLabel).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setPadding(dp(20), dp(8), dp(20), 0)
        })
        if (sub != null) root.addView(label(sub, 15f, cSecondary).apply { setPadding(dp(20), dp(2), dp(20), dp(4)) })
    }

    /** The same pages, names and order as the browser extension and FocusLock on the Mac. */
    private val pages = listOf("today" to "Today", "rules" to "Rules", "protection" to "Protection", "history" to "History", "settings" to "Settings")
    private var page: String = "today"


    private fun launcherApps(): List<Pair<String, String>> = try {
        packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .filter { it.first != packageName }.distinctBy { it.first }
    } catch (e: Throwable) { emptyList() }

    private fun fmtMs(ms: Long): String { val m = ms / 60_000L; return if (m >= 60) "${m / 60} h ${m % 60} m" else "$m m" }

    /** Foreground time per app since midnight, from Android's usage stats (needs Usage access). */
    private fun screenTimeToday(): Map<String, Long> {
        screenTimeCache?.let { return it }
        val out = HashMap<String, Long>()
        try {
            if (LockState.usageGranted(this)) {
                val usm = getSystemService(Context.USAGE_STATS_SERVICE) as android.app.usage.UsageStatsManager
                val start = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                for ((pkg, u) in usm.queryAndAggregateUsageStats(start, System.currentTimeMillis())) if (u.totalTimeInForeground > 0L) out[pkg] = u.totalTimeInForeground
            }
        } catch (e: Throwable) { }
        screenTimeCache = out
        return out
    }

    private inner class BarView(val frac: Float, val fillColor: Int, val trackColor: Int) : View(this@MainActivity) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: android.graphics.Canvas) {
            val r = height / 2f
            paint.color = trackColor; c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
            val w = if (frac <= 0f) 0f else maxOf(height.toFloat(), width * frac.coerceIn(0f, 1f))
            paint.color = fillColor; if (w > 0f) c.drawRoundRect(0f, 0f, w, height.toFloat(), r, r, paint)
        }
    }

    /** One square per day (columns are weeks, rows Monday to Sunday); darker means more blocks. */
    private inner class HeatView(val data: List<Pair<String, Int>>, val hot: Int, val cold: Int) : View(this@MainActivity) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val cell get() = dp(20).toFloat()
        private val gap get() = dp(4).toFloat()
        override fun onMeasure(w: Int, h: Int) { setMeasuredDimension(View.MeasureSpec.getSize(w), (7 * cell + 6 * gap + dp(20)).toInt()) }
        override fun onDraw(c: android.graphics.Canvas) {
            if (data.isEmpty()) return
            val offset = try { java.time.LocalDate.parse(data.first().first).dayOfWeek.value - 1 } catch (e: Throwable) { 0 }
            val cols = (offset + data.size + 6) / 7
            val x0 = (width - (cols * cell + (cols - 1) * gap)) / 2f
            val max = (data.maxOfOrNull { it.second } ?: 0).coerceAtLeast(1)
            data.forEachIndexed { i, (_, v) ->
                val col = (i + offset) / 7; val row = (i + offset) % 7
                val x = x0 + col * (cell + gap); val y = dp(10) + row * (cell + gap)
                paint.color = if (v <= 0) cold else (hot and 0x00FFFFFF) or ((90 + 165 * v / max) shl 24)
                c.drawRoundRect(x, y, x + cell, y + cell, dp(5).toFloat(), dp(5).toFloat(), paint)
            }
        }
    }

    private fun usageRow(pkg: String, ms: Long, max: Long): View = rowShell { appDetails(pkg) }.apply {
        appIconFor(pkg, 30)?.let { ic -> addView(android.widget.ImageView(this@MainActivity).apply { setImageDrawable(ic) }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(12) }) }
        addView(grow(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(appLabel(pkg) ?: pkg, 15f, cLabel, true))
            addView(BarView(ms.toFloat() / max.coerceAtLeast(1L), accentOf("history"), cFill), LinearLayout.LayoutParams(match, dp(6)).apply { topMargin = dp(5) })
        }))
        addView(label(fmtMs(ms), 14f, cSecondary).apply { setPadding(dp(12), 0, 0, 0) })
    }

    private fun setupShortcuts() {
        if (Build.VERSION.SDK_INT < 25) return
        try {
            val sm = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
            fun sc(id: String, label: String, action: String) = android.content.pm.ShortcutInfo.Builder(this, id)
                .setShortLabel(label)
                .setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra("shortcut", action))
                .build()
            sm.setDynamicShortcuts(listOf(sc("why", "Why was this blocked?", "why"), sc("search", "Search", "search"), sc("downtime", "Downtime", "downtime")))
        } catch (e: Throwable) { }
    }

    private fun handleShortcut(i: Intent?) {
        val what = i?.getStringExtra("shortcut") ?: return
        i?.removeExtra("shortcut")
        when (what) {
            "why" -> showBlockLog()
            "search" -> showSearch()
            "downtime" -> goTab("rules", 1)
            "session" -> Store.get(this).sessions.entries.firstOrNull { it.value.endAt > Clock.now() }?.let { showSessionScreen(it.key) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handler.post { handleShortcut(intent) }
    }

    /** A small bar above the tabs: what just happened and one action (for a queued change, Cancel). */
    private fun showNotice(text: String, action: String, onAction: () -> Unit) {
        noticeBar.removeAllViews()
        noticeBar.background = fill(mix(cCard, cBlue, 0.18f), 16)
        noticeBar.setPadding(dp(16), dp(6), dp(8), dp(6))
        noticeBar.addView(label(text, 14f, cLabel).apply { setPadding(0, dp(6), dp(8), dp(6)) }, LinearLayout.LayoutParams(0, wrap, 1f))
        noticeBar.addView(label(action, 14f, cBlue, true).apply {
            setPadding(dp(14), dp(10), dp(14), dp(10)); isClickable = true
            setOnClickListener { noticeBar.visibility = View.GONE; onAction() }
        })
        noticeBar.visibility = View.VISIBLE
        noticeHide?.let { handler.removeCallbacks(it) }
        val r = Runnable { noticeBar.visibility = View.GONE }
        noticeHide = r
        handler.postDelayed(r, 9000L)
    }

    /** Distinct feedback: a firm tick when something applied now, a light one when it was queued, a reject buzz when refused. */
    private fun haptic(kind: Int) {
        try {
            val c = when (kind) {
                0 -> if (Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.CONFIRM else android.view.HapticFeedbackConstants.KEYBOARD_TAP
                1 -> android.view.HapticFeedbackConstants.CLOCK_TICK
                else -> if (Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.REJECT else android.view.HapticFeedbackConstants.LONG_PRESS
            }
            container.performHapticFeedback(c)
        } catch (e: Throwable) { }
    }

    /** Swipe the page sideways to move between the five pages (not from the screen edges, which belong to Back). */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        try {
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { swipeX = ev.rawX; swipeY = ev.rawY; swipeConsumed = false }
                android.view.MotionEvent.ACTION_UP -> {
                    val dx = ev.rawX - swipeX; val dy = ev.rawY - swipeY
                    val w = resources.displayMetrics.widthPixels
                    if (!swipeConsumed && openScreen == null && currentFocus !is EditText && swipeX > dp(32) && swipeX < w - dp(32) &&
                        Math.abs(dx) > dp(120) && Math.abs(dx) > Math.abs(dy) * 2.5f) {
                        val idx = pages.indexOfFirst { it.first == page }
                        val to = if (dx < 0) idx + 1 else idx - 1
                        if (idx >= 0 && to in pages.indices) {
                            slideDir = if (dx < 0) 1 else -1; bounceNext = true
                            getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putString("page", pages[to].first).apply()
                            handler.post { render() }
                        }
                    }
                }
            }
        } catch (e: Throwable) { }
        return super.dispatchTouchEvent(ev)
    }

    private inner class CountdownView(val arcColor: Int, val trackColor: Int, val textColor: Int, val subColor: Int) : View(this@MainActivity) {
        var frac = 0f; var big = ""; var small = ""
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onMeasure(w: Int, h: Int) { setMeasuredDimension(dp(260), dp(260)) }
        override fun onDraw(c: android.graphics.Canvas) {
            val sw = dp(14).toFloat()
            val r = android.graphics.RectF(sw / 2, sw / 2, width - sw / 2, height - sw / 2)
            paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = sw; paint.strokeCap = android.graphics.Paint.Cap.ROUND
            paint.color = trackColor; c.drawArc(r, 0f, 360f, false, paint)
            paint.color = arcColor; c.drawArc(r, -90f, 360f * frac.coerceIn(0f, 1f), false, paint)
            paint.style = android.graphics.Paint.Style.FILL; paint.textAlign = android.graphics.Paint.Align.CENTER
            paint.typeface = Typeface.DEFAULT_BOLD; paint.color = textColor; paint.textSize = dp(46).toFloat()
            c.drawText(big, width / 2f, height / 2f + dp(8), paint)
            paint.typeface = Typeface.DEFAULT; paint.color = subColor; paint.textSize = dp(14).toFloat()
            c.drawText(small, width / 2f, height / 2f + dp(38), paint)
        }
    }

    /** A full-screen view of the running focus session: big countdown, what it blocks, and how to end it. */
    private fun showSessionScreen(name: String) {
        val s0 = Store.get(this)
        if (s0.sessions[name] == null) { toast("That session isn't running"); return }
        val total = RuleEffects.rulesOf(s0.rules).firstOrNull { it.action == "session" && it.name == name }?.let { it.minutes * 60_000L } ?: 0L
        val dlg = android.app.Dialog(this, if (dark) android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen else android.R.style.Theme_DeviceDefault_Light_NoActionBar_Fullscreen)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(cBg); setPadding(dp(24), dp(48), dp(24), dp(32))
        }
        col.addView(label("Focus: $name", 22f, cLabel, true).apply { gravity = Gravity.CENTER })
        val ring = CountdownView(accentOf("status"), cFill, cLabel, cSecondary)
        col.addView(ring, LinearLayout.LayoutParams(dp(260), dp(260)).apply { topMargin = dp(24); gravity = Gravity.CENTER_HORIZONTAL })
        val status = label("", 14f, cSecondary).apply { gravity = Gravity.CENTER; setPadding(0, dp(18), 0, 0) }
        col.addView(status)
        val mine = s0.rules.filter { l -> val x = l.lowercase(); !x.startsWith("#") && (x.contains("focus") || x.contains(name.lowercase())) }.take(6)
        if (mine.isNotEmpty()) {
            col.addView(label("WHAT IT BLOCKS", 11f, cSecondary, true).apply { setPadding(0, dp(22), 0, dp(4)); letterSpacing = 0.08f })
            col.addView(label(mine.joinToString("\n"), 12f, cLabel).apply { typeface = Typeface.MONOSPACE; gravity = Gravity.CENTER })
        }
        val strict = s0.sessions[name]?.strict == true
        if (strict) col.addView(label("This session is strict: it can't be ended early.", 13f, cOrange).apply { gravity = Gravity.CENTER; setPadding(0, dp(18), 0, 0) })
        else col.addView(pill("End early", false) { confirm("End \"$name\" early?", "Ending early loosens things, so it waits for the delay.", "End early") { go(Change.sessionStop(name)) } })
        col.addView(pill("Close") { dlg.dismiss() })
        dlg.setContentView(android.widget.ScrollView(this).apply { setBackgroundColor(cBg); addView(col) })
        val tick = object : Runnable {
            override fun run() {
                if (!dlg.isShowing) return
                val run0 = Store.get(this@MainActivity).sessions[name]
                val now = Clock.now()
                if (run0 == null || run0.endAt <= now) { ring.frac = 1f; ring.big = "Done"; ring.small = ""; status.text = "The session has finished."; ring.invalidate(); return }
                val left = run0.endAt - now
                val sec = left / 1000
                ring.big = if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, (sec % 3600) / 60, sec % 60) else "%02d:%02d".format(sec / 60, sec % 60)
                ring.small = "until " + SleepSchedule.formatClock(run0.endAt, now)
                ring.frac = if (total > 0L) 1f - (left.toFloat() / total).coerceIn(0f, 1f) else 0f
                status.text = if (run0.breakUntil > now) "On a break until " + SleepSchedule.formatClock(run0.breakUntil, now) else "Stay with it."
                ring.invalidate()
                handler.postDelayed(this, 1000)
            }
        }
        dlg.show()
        tick.run()
    }

    private fun weeklyReportLines(): List<Pair<String, String>> {
        val sm = BlockLog.summary(this, 14)
        val thisWeek = sm.perDay.takeLast(7)
        val lastWeek = sm.perDay.dropLast(7).takeLast(7)
        val a = thisWeek.sumOf { it.second }; val b = lastWeek.sumOf { it.second }
        val best = thisWeek.minByOrNull { it.second }
        val dayName = { d: String -> try { java.time.LocalDate.parse(d).dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()) } catch (e: Throwable) { d } }
        val topApp = BlockLog.summary(this, 7).apps.firstOrNull()
        val out = ArrayList<Pair<String, String>>()
        out.add("Blocks this week" to "$a (last week $b)")
        if (best != null) out.add("Best day" to (dayName(best.first) + " · " + best.second + " blocks"))
        if (topApp != null) out.add("Most blocked" to ((appLabel(topApp.first) ?: topApp.first) + " · " + topApp.second))
        out.add("Block-free days in a row" to Insights.streak(sm.perDay).toString())
        return out
    }

    private fun shareReport() {
        val text = "My week on Focus Filter\n" + weeklyReportLines().joinToString("\n") { it.first + ": " + it.second }
        try { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share this week")) } catch (e: Throwable) { toast("Couldn't open the share sheet") }
    }

    private fun quickDefs(): List<Triple<String, String, () -> Unit>> = listOf<Triple<String, String, () -> Unit>>(
        Triple("why", "Why blocked?", { showBlockLog() }),
        Triple("session", "Focus session", {
            val s = Store.get(this)
            val running = s.sessions.entries.firstOrNull { it.value.endAt > Clock.now() }
            val declared = RuleEffects.rulesOf(s.rules).firstOrNull { it.action == "session" && it.name != null }
            if (running != null) showSessionScreen(running.key)
            else if (declared != null) startSessionDialog(declared.name!!, declared.minutes, declared.strict)
            else toast("Add a session in Rules first")
        }),
        Triple("search", "Search", { showSearch() }),
        Triple("screen", "Screen time", {
            val launch = launcherApps().map { it.first }.toSet()
            val rows = screenTimeToday().entries.filter { it.key in launch }.sortedByDescending { it.value }.take(12)
            showText("Screen time today", if (rows.isEmpty()) "Nothing yet, or Usage access is off." else rows.joinToString("\n") { (appLabel(it.key) ?: it.key) + ": " + fmtMs(it.value) })
        }),
        Triple("report", "Weekly report", { showText("Your week", weeklyReportLines().joinToString("\n") { it.first + ": " + it.second }) }),
        Triple("tour", "Tour", { showTour() })
    )

    private fun customizeQuick() {
        val defs = quickDefs()
        val ui = getSharedPreferences("ui", Context.MODE_PRIVATE)
        val chosen = (ui.getString("quick", "why,session,search") ?: "").split(",").filter { it.isNotEmpty() }
        val on = BooleanArray(defs.size) { defs[it].first in chosen }
        AlertDialog.Builder(this, dialogTheme).setTitle("Quick actions (up to 4)")
            .setMultiChoiceItems(defs.map { it.second }.toTypedArray(), on) { dlg, i, checked ->
                if (checked && on.count { it } >= 4 && !on[i]) { (dlg as AlertDialog).listView.setItemChecked(i, false); toast("Four at most"); return@setMultiChoiceItems }
                on[i] = checked
            }
            .setPositiveButton("Save") { _, _ -> ui.edit().putString("quick", defs.indices.filter { on[it] }.joinToString(",") { defs[it].first }).apply(); render() }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun loadLook() {
        val ui = getSharedPreferences("ui", Context.MODE_PRIVATE)
        accentI = ui.getInt("accent", 0).coerceIn(0, 8)
        compactUi = ui.getBoolean("compact", false)
        blackUi = ui.getBoolean("black", false)
        textScale = listOf(0.9f, 1f, 1.14f)[ui.getInt("textSize", 1).coerceIn(0, 2)]
        cornerStyle = ui.getInt("corners", 1).coerceIn(0, 2)
        listIcons = ui.getBoolean("listIcons", true)
        tabLabels = ui.getBoolean("tabLabels", true)
    }

    private fun appIconFor(pkg: String?, sizeDp: Int): android.graphics.drawable.Drawable? {
        if (pkg.isNullOrEmpty()) return null
        return try {
            val d = packageManager.getApplicationIcon(pkg)
            val copy = d.constantState?.newDrawable()?.mutate() ?: d
            copy.setBounds(0, 0, dp(sizeDp), dp(sizeDp))
            copy
        } catch (e: Throwable) { null }
    }

    private fun askNote(current: String) {
        val et = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            hint = "e.g. Revision first, then scroll"
            setText(current)
            filters = arrayOf(android.text.InputFilter.LengthFilter(140))
            setPadding(dp(24), dp(14), dp(24), dp(14))
        }
        AlertDialog.Builder(this, dialogTheme).setTitle("Note on the block screen")
            .setMessage("One line, in your own words, shown on every block screen. Changing it never waits for a delay.")
            .setView(et)
            .setPositiveButton("Save") { _, _ -> getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putString("note", et.text.toString().trim()).apply(); render() }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private inner class RingView(val done: Int, val total: Int, val arcColor: Int, val trackColor: Int, val txt: String, val textColor: Int) : View(this@MainActivity) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onMeasure(w: Int, h: Int) { setMeasuredDimension(dp(64), dp(64)) }
        override fun onDraw(c: android.graphics.Canvas) {
            val sw = dp(7).toFloat()
            val r = android.graphics.RectF(sw / 2, sw / 2, width - sw / 2, height - sw / 2)
            paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = sw; paint.strokeCap = android.graphics.Paint.Cap.ROUND
            paint.color = trackColor; c.drawArc(r, 0f, 360f, false, paint)
            paint.color = arcColor; c.drawArc(r, -90f, if (total <= 0) 0f else 360f * done / total, false, paint)
            paint.style = android.graphics.Paint.Style.FILL; paint.color = textColor; paint.textSize = dp(15).toFloat()
            paint.textAlign = android.graphics.Paint.Align.CENTER; paint.typeface = Typeface.DEFAULT_BOLD
            c.drawText(txt, width / 2f, height / 2f + dp(5), paint)
        }
    }

    private fun buildBottomBar(s: Settings, setupOpen: Int) {
        bottomBar.removeAllViews()
        bottomBar.visibility = View.VISIBLE
        bottomBar.setBackgroundColor(cCard)
        val icons = mapOf("today" to R.drawable.ic_nav_today, "rules" to R.drawable.ic_nav_rules, "protection" to R.drawable.ic_nav_protection, "history" to R.drawable.ic_nav_history, "settings" to R.drawable.ic_nav_settings)
        for ((key, name) in orderOf("tabs").map { id -> pages.first { it.first == id } }) {
            val attention = when (key) { "today" -> s.pending.isNotEmpty(); "protection" -> setupOpen > 0; else -> false }
            val on = key == page
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(2), dp(6), dp(2), dp(6))
                minimumHeight = dp(52)
                isClickable = true
                contentDescription = name
                if (on) background = fill((cBlue and 0x00FFFFFF) or 0x26000000, 16)
                addView(android.widget.ImageView(this@MainActivity).apply {
                    setImageResource(icons.getValue(key))
                    setColorFilter(if (on) cBlue else cSecondary)
                }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { bottomMargin = dp(2) })
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                    if (tabLabels) addView(label(name, 11f, if (on) cBlue else cSecondary, on))
                    if (attention) addView(label(" ●", 8f, cOrange))
                })
                setOnClickListener {
                    slideDir = if (pages.indexOfFirst { it.first == key } > pages.indexOfFirst { it.first == page }) 1 else -1
                    bounceNext = true
                    openScreen = null
                    getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putString("page", key).apply()
                    render()
                }
            }
            if (on && bounceNext) {
                item.scaleX = 0.85f; item.scaleY = 0.85f
                item.animate().scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
            }
            bottomBar.addView(item, LinearLayout.LayoutParams(0, wrap, 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        bounceNext = false
    }

    private val WHATS_NEW =
        "• A morning notification if the local model isn't running.\n" +
        "• History estimates what the local model saved you.\n" +
        "• Every page's sections can be moved, and Today warns you when the local model is off."

    private fun showTour(i: Int = 0) {
        val s = Store.get(this)
        val firstRule = s.rules.firstOrNull { it.isNotBlank() && !it.trim().startsWith("#") }
        val ruleBit = if (firstRule == null) "\n\nYou have no commands yet: try ＋ New command, or add a template under Tools."
            else "\n\nYour first one is  $firstRule" + ((try { Plain.describe(firstRule) { appLabel(it) ?: it } } catch (e: Throwable) { null })?.let { "\nin plain words: $it" } ?: "") + "\nYou have ${s.rules.count { it.isNotBlank() && !it.trim().startsWith("#") }} in all."
        val now0 = Clock.now()
        val downBit = if (s.schedules.isEmpty()) "You have no downtime yet. Pick days and times under Rules, then Downtime."
            else "Your downtime: " + SleepSchedule.describe(s.schedules.first(), now0) + (if (s.schedules.size > 1) " (and ${s.schedules.size - 1} more)" else "") + "."
        val sessNames = RuleEffects.rulesOf(s.rules).filter { it.action == "session" && it.name != null }.map { it.name!! }
        val sessBit = if (sessNames.isEmpty()) "No focus sessions yet: make one with ＋ New under Rules, then Commands." else "Your sessions: " + sessNames.joinToString(", ") + ". Start one from Quick actions or the widget."
        val steps = listOf(
            "Five pages" to "The bar at the bottom switches between Today (what is happening now), Rules (commands, downtime and apps), Protection (what stops you undoing them), History and Settings.",
            "Rules" to "Rules has three parts: Commands, Downtime and Apps. Tap ＋ New command to build one with taps, or open Tools for templates and the manual. Swipe a command right to pause it or bring it back, left to remove it. Tightening is instant; loosening waits for your delay.$ruleBit",
            "Downtime and sessions" to "$downBit\n\n$sessBit",
            "Find things" to "Search finds any setting, command or app. It is in Quick actions on Today and under Help in Settings, where you can also move the sections on any page.",
            "When something is blocked" to "The block screen says which rule did it. Anything waiting for its delay shows on Today with a countdown, and you can cancel it there."
        )
        val (title, body) = steps[i]
        val b = AlertDialog.Builder(this, dialogTheme).setTitle("${i + 1}/${steps.size}  $title").setMessage(body)
        if (i < steps.size - 1) b.setPositiveButton("Next") { _, _ -> showTour(i + 1) } else b.setPositiveButton("Done", null)
        if (i > 0) b.setNegativeButton("Back") { _, _ -> showTour(i - 1) } else b.setNegativeButton("Skip", null)
        b.display()
    }

    private fun maybeTour() {
        val ui = getSharedPreferences("ui", Context.MODE_PRIVATE)
        if (firstRunShown || ui.getInt("tour", 0) >= 1) return
        ui.edit().putInt("tour", 1).apply()
        showTour()
    }

    /** Blocks per day as bars, with the day's initial under each. */
    private inner class BarsView(val data: List<Pair<String, Int>>, val barColor: Int, val textColor: Int) : View(this@MainActivity) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onMeasure(w: Int, h: Int) { setMeasuredDimension(View.MeasureSpec.getSize(w), dp(130)) }
        override fun onDraw(c: android.graphics.Canvas) {
            val n = data.size.coerceAtLeast(1)
            val max = (data.maxOfOrNull { it.second } ?: 0).coerceAtLeast(1)
            val padL = dp(16).toFloat(); val gap = dp(8).toFloat()
            val bw = (width - 2 * padL - gap * (n - 1)) / n
            val base = height - dp(24).toFloat(); val top = dp(18).toFloat()
            paint.textSize = dp(11).toFloat(); paint.textAlign = android.graphics.Paint.Align.CENTER
            data.forEachIndexed { i, (d, v) ->
                val x = padL + i * (bw + gap)
                val hh = maxOf(dp(2).toFloat(), (base - top) * v / max)
                paint.color = barColor
                c.drawRoundRect(x, base - hh, x + bw, base, dp(4).toFloat(), dp(4).toFloat(), paint)
                paint.color = textColor
                val letter = try { java.time.LocalDate.parse(d).dayOfWeek.getDisplayName(java.time.format.TextStyle.NARROW, java.util.Locale.getDefault()) } catch (e: Throwable) { "·" }
                c.drawText(letter, x + bw / 2, height - dp(8).toFloat(), paint)
                if (v > 0) c.drawText(v.toString(), x + bw / 2, base - hh - dp(4), paint)
            }
        }
    }

    private fun nextText(s: Settings, now: Long): String = NextUp.text(s, now)

    private fun tickLive() {
        for ((tv, f) in live) try { val x = f(); if (tv.text.toString() != x) tv.text = x } catch (e: Throwable) { }
    }

    /** A centred "nothing here yet" row with a hint, instead of a blank card. */
    private fun emptyRow(icon: String, title: String, hint: String): View = rowShell().apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(16), dp(18), dp(16), dp(18))
        addView(label(icon, 26f, cSecondary).apply { gravity = Gravity.CENTER })
        addView(label(title, 16f, cLabel, true).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(2)) })
        addView(label(hint, 13f, cSecondary).apply { gravity = Gravity.CENTER })
    }

    /** Drag a row sideways: right does [onRight], left does [onLeft], once it passes a threshold. A plain tap still opens the row. */
    private fun swipeable(v: View, onRight: () -> Unit, onLeft: () -> Unit) {
        var x0 = 0f; var y0 = 0f; var drag = false; var crossed = false
        val th = dp(24); val fire = dp(110)
        v.setOnTouchListener { view, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { x0 = ev.rawX; y0 = ev.rawY; drag = false; crossed = false }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - x0; val dy = ev.rawY - y0
                    if (!drag && Math.abs(dx) > th && Math.abs(dx) > Math.abs(dy) * 2) { drag = true; swipeConsumed = true; view.parent?.requestDisallowInterceptTouchEvent(true) }
                    if (drag) {
                        view.translationX = dx; view.alpha = 1f - minOf(0.5f, Math.abs(dx) / (fire * 3f))
                        val past = Math.abs(dx) > fire
                        if (past && !crossed) try { view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK) } catch (e: Throwable) { }
                        crossed = past
                    }
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    val dx = ev.rawX - x0
                    val was = drag
                    drag = false
                    view.animate().translationX(0f).alpha(1f).setDuration(150).start()
                    if (was && ev.actionMasked == android.view.MotionEvent.ACTION_UP) { if (dx > fire) onRight() else if (dx < -fire) onLeft() }
                    return@setOnTouchListener was
                }
            }
            drag
        }
    }

    private fun styleDialog(d: android.app.Dialog) {
        try {
            d.window?.setBackgroundDrawable(android.graphics.drawable.InsetDrawable(fill(cCard, 22), dp(12)))
            if (d is AlertDialog) for (b in intArrayOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) d.getButton(b)?.setTextColor(cBlue)
        } catch (e: Throwable) { }
    }

    private fun AlertDialog.Builder.display(): AlertDialog { val d = create(); d.show(); styleDialog(d); return d }
    private fun <T : android.app.Dialog> T.display(): T { show(); styleDialog(this); return this }

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(sh: Int) = (((a shr sh) and 255) * (1f - t) + ((b shr sh) and 255) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun relAll(): Boolean = getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean("relAll", false)

    private fun tint(c: Int): Int = (c and 0x00FFFFFF) or ((if (dark) 0x26 else 0x22) shl 24)

    /** One accent for the whole app; green, orange and red are kept for meaning (fine, careful, stop). */
    @Suppress("UNUSED_PARAMETER")
    private fun accentOf(id: String): Int = cBlue

    private val panelColor get() = if (dark) (if (blackUi) 0xFF080809.toInt() else 0xFF101012.toInt()) else 0xFFE8E8EE.toInt()


    /**
     * Short notes and warnings show as they are. A longer explanation goes behind one (i) on the heading of the card
     * it describes (or on the card itself when it has no heading), so it is always clear what it refers to.
     */
    private fun footer(s: String, color: Int = cSecondary) {
        val host = curBody ?: root
        val box = lastCard?.takeIf { it.parent === host }
        if (s.length <= 70 || color != cSecondary || box == null) {
            host.addView(label(s, 13f, color).apply { setPadding(dp(22), dp(6), dp(22), dp(2)) })
            return
        }
        @Suppress("UNCHECKED_CAST")
        val existing = box.tag as? ArrayList<String>
        if (existing != null) { existing.add(s); return }
        val notes = arrayListOf(s)
        box.tag = notes
        val at = host.indexOfChild(box)
        val head = lastHeader?.takeIf { at > 0 && host.getChildAt(at - 1) === it }
        val title = head?.let { (it.getChildAt(0) as? TextView)?.text?.toString() } ?: "How this works"
        val open = { showText(title, notes.joinToString("\n\n")) }
        if (head != null) head.addView(label("ⓘ", 17f, cBlue).apply {
            minWidth = dp(44); minHeight = dp(40); gravity = Gravity.CENTER_VERTICAL or Gravity.END
            contentDescription = "About $title"
            isClickable = true; setOnClickListener { open() }
        }) else box.add(rowShell(open).apply { addView(label("ⓘ  How this works", 14f, cBlue)) })
    }

    /** Pills that wrap onto as many lines as needed, so a long list of apps takes a few lines, not a screen. */
    private fun chipCard(chips: List<Triple<String, Int, () -> Unit>>, iconPkgs: List<String?> = emptyList()) {
        val c = card()
        val flow = ChipFlow(this, dp(8), dp(8)).apply { setPadding(dp(12), dp(12), dp(12), dp(12)) }
        chips.forEachIndexed { idx, (text, color, click) ->
            flow.addView(label(text, 14f, color).apply {
                background = fill(cFill, 16)
                setPadding(dp(14), dp(11), dp(14), dp(11))
                isClickable = true
                setOnClickListener { click() }
                appIconFor(iconPkgs.getOrNull(idx), 20)?.let { ic -> setCompoundDrawablesRelative(ic, null, null, null); compoundDrawablePadding = dp(8) }
            })
        }
        c.addView(flow, LinearLayout.LayoutParams(match, wrap))
    }

    private fun appChips(pkgs: List<String>, addText: String, onTap: (String, String) -> Unit, onAdd: () -> Unit, keepMissing: Boolean = false, note: (String) -> String? = { null }) {
        val items = (if (keepMissing) pkgs else present(pkgs)).map { (appLabel(it)?.takeIf { _ -> isInstalled(it) } ?: "$it (not installed)") to it }.sortedBy { it.first.lowercase() }
        val chips = items.map { (name, pkg) -> val n = note(pkg); Triple(if (n != null) "$name · $n" else "$name  ✕", if (n != null) cOrange else cLabel, { onTap(pkg, name) }) }
        if (items.isEmpty()) {
            val c = card()
            c.add(emptyRow("🗂", "Nothing here yet", "Tap below to add one."))
            c.add(actionRow("+ $addText") { onAdd() })
            return
        }
        val icons: List<String?> = items.map { it.second } + listOf<String?>(null)
        chipCard(chips + Triple("+ $addText", cBlue, onAdd), icons)
    }

    private fun confirm(title: String, message: String?, yes: String, run: () -> Unit) {
        AlertDialog.Builder(this, dialogTheme)
            .setTitle(title)
            .apply { if (message != null) setMessage(message) }
            .setPositiveButton(yes) { _, _ -> run() }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = fill(cCard, 16)
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(match, wrap).apply { val m = if (curBody != null) 4 else 16; setMargins(dp(m), dp(4), dp(m), dp(4)) }
        (curBody ?: root).addView(this)
        lastCard = this
    }

    /** Adds [v] to [card], with a hairline divider above it when it is not the first row. */
    private fun LinearLayout.add(v: View): LinearLayout {
        if (childCount > 0) {
            addView(View(this@MainActivity).apply {
                setBackgroundColor(cSeparator)
                layoutParams = LinearLayout.LayoutParams(match, 1).apply { leftMargin = dp(16) }
            })
        }
        addView(v)
        return this
    }

    private fun rowShell(onClick: (() -> Unit)? = null): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(if (compactUi) 44 else 54)
        setPadding(dp(16), dp(if (compactUi) 6 else 10), dp(16), dp(if (compactUi) 6 else 10))
        if (onClick != null) {
            isClickable = true
            setOnClickListener { onClick() }
            pressable(this)
        }
    }

    private fun grow(v: View): View {
        v.layoutParams = LinearLayout.LayoutParams(0, wrap, 1f)
        return v
    }

    /** "Title ........ value ›", or the value under the title when the two don't fit on one line. */
    private fun valueRow(title: String, value: String, valueColor: Int = cSecondary, onClick: (() -> Unit)? = null): View =
        rowShell(onClick).apply {
            if (value.length > 20 || (title.length + value.length) * textScale > 34) {
                addView(grow(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label(title, 16f, cLabel, true))
                    addView(label(value, 14f, valueColor).apply { setPadding(0, dp(2), 0, 0) })
                }))
            } else {
                addView(grow(label(title, 16f, cLabel, true)))
                addView(label(value, 15f, valueColor))
            }
            if (onClick != null) addView(label("  ›", 20f, cDisabled))
        }

    /** A setting with a few choices: the title, then the choices across the full width under it. */
    private fun choiceRow(title: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit): View =
        rowShell().apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            addView(label(title, 16f, cLabel, true).apply { setPadding(0, 0, 0, dp(8)) })
            addView(LinearLayout(this@MainActivity).apply {
                background = fill(cFill, 9)
                setPadding(dp(2), dp(2), dp(2), dp(2))
                options.forEachIndexed { i, o ->
                    addView(label(o, 14f, cLabel, true).apply {
                        gravity = Gravity.CENTER
                        setPadding(dp(4), dp(8), dp(4), dp(8))
                        if (i == selected) background = fill(if (dark) 0xFF636366.toInt() else 0xFFFFFFFF.toInt(), 7)
                        setOnClickListener { onSelect(i) }
                    }, LinearLayout.LayoutParams(0, wrap, 1f))
                }
            }, LinearLayout.LayoutParams(match, wrap))
        }

    /** A single blue (or red) action; greyed out when [enabled] is false. */
    private fun actionRow(text: String, color: Int = cBlue, enabled: Boolean = true, onClick: () -> Unit): View =
        rowShell(if (enabled) onClick else null).apply {
            addView(label(text, 16f, if (enabled) color else cDisabled, true))
        }

    /** Title with an optional second line, and a text button on the right. */
    private fun itemRow(title: String, subtitle: String?, trailing: String, trailingColor: Int, onTrailing: () -> Unit): View =
        rowShell().apply {
            val col = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(title, 16f))
                if (subtitle != null) addView(label(subtitle, 13f, cSecondary))
            }
            addView(grow(col))
            addView(label(trailing, 16f, trailingColor).apply {
                setPadding(dp(14), dp(10), 0, dp(10))
                isClickable = true
                setOnClickListener { onTrailing() }
            })
        }

    private fun switchRow(title: String, on: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit): View {
        val sw = Switch(this).apply {
            isChecked = on
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            trackTintList = ColorStateList(states, intArrayOf(cGreen, cFill))
            thumbTintList = ColorStateList(states, intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt()))
            scaleX = 1.1f
            scaleY = 1.1f
            setOnClickListener {
                val want = isChecked
                isChecked = !want // the switch only moves when the change really applies
                onChange(want)
            }
        }
        return rowShell().apply {
            addView(grow(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(title, 16f, cLabel, true))
                if (subtitle != null) addView(label(subtitle, 13f, cSecondary).apply { setPadding(0, dp(2), dp(8), 0) })
            }))
            addView(sw)
        }
    }

    private fun segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = fill(cFill, 9)
            setPadding(dp(2), dp(2), dp(2), dp(2))
            options.forEachIndexed { i, o ->
                addView(label(o, 14f, cLabel, true).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(14), dp(6), dp(14), dp(6))
                    if (i == selected) background = fill(if (dark) 0xFF636366.toInt() else 0xFFFFFFFF.toInt(), 7)
                    setOnClickListener { onSelect(i) }
                })
            }
        }

    private fun pill(text: String, filled: Boolean = true, onClick: () -> Unit): View =
        label(text, 17f, if (filled) 0xFFFFFFFF.toInt() else cBlue, true).apply {
            gravity = Gravity.CENTER
            background = if (filled) fill(cBlue, 14) else null
            layoutParams = LinearLayout.LayoutParams(match, dp(52)).apply { setMargins(dp(8), dp(10), dp(8), dp(4)) }
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun developerOptionsOn(): Boolean = try {
        AndroidSettings.Global.getInt(contentResolver, AndroidSettings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
    } catch (e: Exception) { false }

    private fun multipleUsersOn(): Boolean = try {
        AndroidSettings.Global.getInt(contentResolver, "user_switcher_enabled", 0) == 1
    } catch (e: Exception) { false }

    private val REQ_EXPORT = 7101
    private val REQ_IMPORT = 7102
    private val REQ_RULES_IN = 7103
    private val REQ_RULES_OUT = 7104
    private val REQ_RULES_MERGE = 7105
    private var pendingRulesExport: String? = null

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        try {
            if (requestCode == REQ_RULES_IN) {
                val text = contentResolver.openInputStream(uri)?.use { it.readBytes().take(200_000).toByteArray().toString(Charsets.UTF_8) } ?: ""
                showRulesPlan(SharedRules.parse(text)); return
            } else if (requestCode == REQ_RULES_MERGE) {
                val text = contentResolver.openInputStream(uri)?.use { it.readBytes().take(200_000).toByteArray().toString(Charsets.UTF_8) } ?: ""
                val (out, msg) = SharedRules.export(Store.get(this), text, java.time.Instant.now().toString(), rulesGeneratedBy())
                if (out == null) { toast(msg); return }
                pendingRulesExport = out; startRulesSave(); return
            } else if (requestCode == REQ_RULES_OUT) {
                val out = pendingRulesExport ?: return
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(out.toByteArray(Charsets.UTF_8)) }
                pendingRulesExport = null
                toast("focus-rules.json saved.")
                return
            }
            if (requestCode == REQ_EXPORT) {
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(Transfer.export(Store.get(this)).toByteArray(Charsets.UTF_8)) }
                toast("Settings saved. The API key is not included.")
            } else if (requestCode == REQ_IMPORT) {
                val text = contentResolver.openInputStream(uri)?.use { it.readBytes().take(200_000).toByteArray().toString(Charsets.UTF_8) } ?: ""
                val want = Transfer.read(text)
                if (want == null) { toast("That isn't a Focus Filter settings file"); return }
                val cs = Transfer.changes(Store.get(this), want)
                if (cs.isEmpty()) { toast("Nothing to change: these settings are already in place"); return }
                AlertDialog.Builder(this, dialogTheme)
                    .setTitle("Import ${cs.size} change" + (if (cs.size == 1) "" else "s") + "?")
                    .setMessage("Stricter settings apply at once. Anything that loosens a setting waits for its normal delay, and the loosening lock still applies.")
                    .setPositiveButton("Import") { _, _ ->
                        var done = 0; var queued = 0; var refused = 0
                        for (c in cs) when (Store.request(this, c)) {
                            is Outcome.Applied -> done++
                            is Outcome.Queued -> queued++
                            is Outcome.Rejected -> refused++
                            else -> {}
                        }
                        toast("Imported: $done applied, $queued waiting" + (if (refused > 0) ", $refused refused" else ""))
                        render()
                    }
                    .setNegativeButton("Cancel", null)
                    .display()
            }
        } catch (e: Exception) {
            toast("That didn't work: " + (e.message ?: e.javaClass.simpleName).take(60))
        }
    }

    /** Sends one change. With a cool-off set, a loosening change first makes you wait and confirm. */
    private fun go(c: Change) = gated(listOf(c)) { report(Store.request(this, c)) }

    /** Runs [run] now, or, when a cool-off is set and one of [changes] would loosen something, after the wait. */
    private fun gated(changes: List<Change>, run: () -> Unit) {
        val s = Store.get(this)
        val secs = Options.value(s, Options.COOL_S)
        val loosens = changes.filter { Engine.validate(s, it) == null && !Engine.isNoop(s, it) && Engine.isLoosening(s, it) }
        val run0 = run
        val run: () -> Unit = if (s.friendKey.isNotEmpty() && loosens.isNotEmpty()) ({ askFriendCode { run0() } }) else run0
        if (secs <= 0 || loosens.isEmpty()) { run(); return }
        val now = Clock.now()
        val dlg = AlertDialog.Builder(this, dialogTheme)
            .setTitle("Cool-off")
            .setMessage(loosens.take(6).joinToString("\n") { "• " + Engine.describe(it, now) } + (if (loosens.size > 6) "\n• and ${loosens.size - 6} more" else "") +
                "\n\nThis loosens something. You set a cool-off of $secs seconds: wait, then confirm. " + impactLine(s, loosens))
            .setPositiveButton("Wait…", null)
            .setNegativeButton("Never mind", null)
            .create()
        dlg.display()
        val btn = dlg.getButton(AlertDialog.BUTTON_POSITIVE)
        btn.isEnabled = false
        val start = android.os.SystemClock.elapsedRealtime()
        val tick = object : Runnable {
            override fun run() {
                if (!dlg.isShowing) return
                val left = secs - ((android.os.SystemClock.elapsedRealtime() - start) / 1000).toInt()
                if (left > 0) { btn.text = "Wait $left s"; handler.postDelayed(this, 500) } else { btn.text = "Ask for it"; btn.isEnabled = true }
            }
        }
        btn.setOnClickListener { dlg.dismiss(); run() }
        handler.post(tick)
    }

    /** One line saying whether a change applies at once or waits, and until when. */
    private fun impactLine(s: Settings, changes: List<Change>): String {
        val waits = changes.filter { Engine.validate(s, it) == null && !Engine.isNoop(s, it) && Engine.isLoosening(s, it) }
        if (waits.isEmpty()) return "Applies instantly."
        val secs = waits.maxOf { Engine.delaySecondsFor(s, it) }
        return "Waits " + Engine.formatSeconds(secs) + " (until " + SleepSchedule.formatClock(Clock.now() + secs * 1000L, Clock.now()) + "). You can't undo it sooner."
    }

    private fun report(o: Outcome) {
        when (o) {
            is Outcome.Applied -> { haptic(0); toast(o.message) }
            is Outcome.Queued -> {
                haptic(1)
                val left = Engine.formatSeconds(((Engine.dueAt(o.settings, o.pending) - Clock.now()) / 1000).coerceAtLeast(0))
                val what = try { Engine.describe(o.pending.change, Clock.now()) } catch (e: Throwable) { "Change" }
                showNotice("$what in $left", "Cancel") { Store.cancel(this, o.pending.id); render() }
            }
            is Outcome.Unchanged -> toast(o.message)
            is Outcome.Rejected -> { haptic(2); toast(o.message) }
        }
        render()
    }

    private fun optionRow(s: Settings, key: String): View {
        val sp = Options.spec(key) ?: return valueRow(key, "?", cSecondary, null)
        val v = Options.value(s, key)
        val waiting = s.pending.filter { it.change.kind == Change.OPT && it.change.key == key }.maxByOrNull { it.requestedAt }
        val shown = if (waiting == null) Options.show(sp, v) else {
            val nv = waiting.change.value.toIntOrNull()
            val left = Engine.formatSeconds(((Engine.dueAt(s, waiting) - Clock.now()) / 1000).coerceAtLeast(0))
            Options.show(sp, v) + "  → " + (if (nv != null) Options.show(sp, nv) else "?") + " in " + left
        }
        return valueRow(sp.label, shown, if (waiting != null) cOrange else cBlue) {
            if (sp.max == 1) go(Change.option(key, 1 - v)) else askOption(sp, v)
        }
    }

    private fun askOption(sp: Options.Spec, cur: Int) {
        val et = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(cur.toString())
            setSelectAllOnFocus(true)
            setPadding(dp(24), dp(14), dp(24), dp(14))
        }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle(sp.label)
            .setMessage("From ${sp.min} to ${sp.max}${sp.unit}. " + (if (sp.higherLoosens) "Lowering it applies at once; raising it waits for the delay." else "Raising it applies at once; lowering it waits for the delay."))
            .setView(et)
            .setPositiveButton("Set") { _, _ ->
                val v = et.text.toString().toIntOrNull()
                if (v == null || v < sp.min || v > sp.max) toast("Enter ${sp.min} to ${sp.max}") else go(Change.option(sp.key, v))
            }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun askMinutes(titleText: String, currentMin: Long, onSet: (Long) -> Unit) {
        val et = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(currentMin.toString())
            setSelectAllOnFocus(true)
            setPadding(dp(24), dp(14), dp(24), dp(14))
        }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle(titleText)
            .setMessage("In minutes. Raising it applies at once; lowering it waits for the current delay.")
            .setView(et)
            .setPositiveButton("Set") { _, _ ->
                val m = et.text.toString().toLongOrNull()
                if (m == null || m < 0) toast("Enter a number of minutes") else onSet(m)
            }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun delayRow(s: Settings, group: String, title: String = "Delay for loosening"): View {
        val secs = s.delaySeconds(group)
        return valueRow(title, if (secs == 0L) "None" else Engine.formatSeconds(secs), cBlue) {
            askMinutes(title, secs / 60) { m -> go(Change.delay(group, m * 60)) }
        }
    }

    private fun pendingFor(s: Settings, kind: String, value: String): Pending? =
        s.pending.firstOrNull { it.change.kind == kind && it.change.value == value }

    private fun dueText(s: Settings, p: Pending): String =
        "in " + Engine.formatSeconds(((Engine.dueAt(s, p) - Clock.now()) / 1000).coerceAtLeast(0))

    /** Cancels a waiting change: the thing it would have removed stays exactly as it was. */
    private fun keep(p: Pending) {
        Store.cancel(this, p.id)
        toast("Kept")
        render()
    }

    private fun askNotificationAccess() {
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Allow Notification access")
            .setMessage("Android shows which apps are playing music or video only to apps with Notification access. Focus Filter uses it for that and nothing else: it never reads or stores a notification. On the next screen, find Focus Filter Suite and switch it on.")
            .setPositiveButton("Open settings") { _, _ -> try { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } catch (e: Exception) { toast("Couldn't open it. Look for Notification access in Settings.") } }
            .setNegativeButton("Close", null)
            .display()
    }

    private fun handlerPost(ms: Long, f: () -> Unit) { android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ f() }, ms) }

    private fun toggleRow(s: Settings, key: String, subtitle: String? = null): View {
        val cmd = RuleText.sectionAlias(key)?.let { "Same as the command: block $it" }
        val row = switchRow(Features.label(key), s.isOn(key), listOfNotNull(subtitle, cmd).joinToString("\n").ifEmpty { null }) { want -> go(Change.toggle(key, want)) }
        val p = s.pending.firstOrNull { it.change.kind == Change.TOGGLE && it.change.key == key } ?: return row
        val turningOff = p.change.value == "false"
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row)
            addView(rowShell().apply {
                minimumHeight = dp(36)
                addView(grow(label((if (turningOff) "Turning off " else "Turning on ") + dueText(s, p) + ", still active until then", 14f, cOrange)))
                addView(label("Keep", 16f, cGreen).apply {
                    setPadding(dp(14), dp(8), 0, dp(8))
                    isClickable = true
                    setOnClickListener { keep(p) }
                })
            })
        }
    }

    // ---------------------------------------------------------------- rendering
    private fun consented(): Boolean = getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean("disclosure_ok", false)

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (e: Exception) { "" }

    /** What the screen shows, boiled down: if it is unchanged there is no need to rebuild. */
    private fun signature(): String =
        "${Store.get(this).hashCode()}|${Watchdog.isServiceEnabled(this)}|${Watchdog.debuggingOn(this)}|" +
            "${LockState.overlayGranted(this)}|${LockState.usageGranted(this)}|${MediaEnforcer.hasAccess(this)}|${DisplayDim.canWriteSecure(this)}|${DisplayDim.status(this)}|${AppReviewer.status(this)}|${AppReviewer.tagStatus(this)}|" +
            "${Clock.now() / 60_000}|$dark|${consented()}|${UsageStore.snapshot(this, Clock.now()).values.sum() / 60_000}"

    private fun refreshIfChanged() {
        if (safeShown) return
        val sig = try { signature() } catch (e: Throwable) { return }
        if (sig != lastSig) render()
    }

    /**
     * Google Play requires an in-app disclosure, with an explicit choice, before an app that is not an
     * accessibility tool asks for the Accessibility Service. Nothing else in the app is shown, and the
     * button that opens Accessibility settings does not exist, until this has been accepted.
     */
    private val ACCESSIBILITY_TEXT =
        "Focus Filter Suite uses Android's Accessibility Service to read what is on your screen: " +
                "the text, labels and layout of the app that is open.\n\n" +
                "It uses this to:\n" +
                "•  spot sections of Instagram and Snapchat that you chose to block (such as Reels, Explore, Stories or Spotlight);\n" +
                "•  block apps during the downtime you schedule;\n" +
                "•  stop its own settings being switched off on impulse, by noticing when this app's Settings pages, the uninstall dialog or the Developer options page is opened;\n" +
                "•  if you switch Accessibility off while Protection is on, cover your apps with a lock screen until it is back. For that it asks for \"Display over other apps\" (to draw the lock screen) and \"Usage access\" (to know which app is in front, so Settings, calls and this app stay usable).\n\n" +
                "When it finds one of these, it shows a block screen and returns you to the home screen.\n\n" +
                "What the Accessibility Service reads stays on your phone: the app does not collect, keep or share it. " +
                "The one thing the app can send online is optional. If you switch on App review and add your own API key, the name and package name of each new app you install, with three facts your phone knows about it (its Android category, where it was installed from, and whether it is a web browser), is sent to Anthropic's API, so it can be checked against your rules. Nothing else is sent, and App review is off until you turn it on. If you use the optional \"Capture screen\" tool, a text description of one screen is saved on your phone " +
                "until you share it yourself or capture another.\n\n" +
                "The service stays off unless you turn it on in Android's Accessibility settings."

    private fun renderDisclosure() {
        bottomBar.visibility = View.GONE
        dockBar.visibility = View.GONE
        root.removeAllViews()
        curBody = null
        largeTitle("Focus Filter Suite", "Before you continue")
        header("How this app uses Accessibility")
        accessibilityCards()
        root.addView(pill("Agree and continue") {
            getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putBoolean("disclosure_ok", true).apply()
            render()
        })
        root.addView(pill("Decline", filled = false) { finish() })
        footer("If you decline, the app closes and nothing is turned on.")
        lastSig = signature()
    }

    private var safeShown = false

    private fun render() {
        safeShown = false
        live.clear()
        screenTimeCache = null
        loadLook()
        try {
            renderFull()
        } catch (e: Throwable) {
            try { CrashLog.record(this, e) } catch (x: Throwable) { }
            renderSafe(e)
        }
    }

    /** What is shown when drawing the screen failed: the error, to copy, instead of the app closing. */
    private fun renderSafe(e: Throwable) {
        safeShown = true
        bottomBar.visibility = View.GONE
        dockBar.visibility = View.GONE
        root.removeAllViews()
        curBody = null
        root.addView(label("Something went wrong drawing this screen", 22f, cLabel, true).apply { setPadding(dp(20), dp(24), dp(20), dp(8)) })
        root.addView(label("Nothing was lost, and blocking keeps working. Copy the text below and send it to be fixed.", 14f, cSecondary).apply { setPadding(dp(20), 0, dp(20), dp(12)) })
        val text = (CrashLog.last(this) ?: e.toString())
        root.addView(label(text, 11f).apply { setPadding(dp(20), dp(4), dp(20), dp(12)); typeface = Typeface.MONOSPACE; setTextIsSelectable(true) })
        root.addView(pill("Copy the error") {
            try {
                (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Focus Filter error", text))
                toast("Copied")
            } catch (x: Exception) { toast("Couldn't copy. Select the text and copy it.") }
        })
        root.addView(pill("Try again", filled = false) { render() })
        root.addView(pill("Open Accessibility settings", filled = false) { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) })
    }

    // ---------------------------------------------------------------- screens
    /** Which detail screen is open over the current tab; null means the tab itself. */
    private var openScreen: String? = null
    private var shownScreen: String? = null
    private var returnScroll = 0

    private fun uiPrefs() = getSharedPreferences("ui", Context.MODE_PRIVATE)
    private fun rulesTab(): Int = uiPrefs().getInt("rulesTab", 0).coerceIn(0, 2)

    private val screenTitles = linkedMapOf(
        "appearance" to Pair("settings", "Appearance"), "blocklook" to Pair("settings", "Block screen"), "ai" to Pair("settings", "AI model and key"),
        "backup" to Pair("settings", "Backup and sharing"), "a11y" to Pair("settings", "How Accessibility is used"), "advanced" to Pair("settings", "Advanced"),
        "delays" to Pair("protection", "Delays"), "health" to Pair("protection", "Health checks"), "friend" to Pair("protection", "Friend code"),
        "ext" to Pair("protection", "Browser extension"), "permissions" to Pair("protection", "Permissions"), "owner" to Pair("protection", "Device owner"),
        "schedule" to Pair("rules", "Schedules"), "allow_sched" to Pair("rules", "Allowed on schedule"),
        "dim" to Pair("rules", "Screen"), "winddown" to Pair("rules", "Wind-down"), "media" to Pair("rules", "Music and video"),
        "review" to Pair("rules", "App review"), "blocked_ai" to Pair("rules", "Blocked by AI"), "blocked_you" to Pair("rules", "Blocked by you"),
        "ok_ai" to Pair("rules", "Approved by AI"), "ok_you" to Pair("rules", "Approved by you"),
        "month" to Pair("history", "Last 30 days")
    )

    private fun open(id: String) {
        if (id !in screenTitles) return
        if (openScreen == null) returnScroll = scroll.scrollY
        openScreen = id
        render()
        scroll.scrollTo(0, 0)
    }

    private fun closeScreen() {
        openScreen = null
        render()
        val y = returnScroll
        scroll.post { scroll.scrollTo(0, y) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (openScreen != null) closeScreen() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun goTab(tab: String, rules: Int? = null) {
        openScreen = null
        uiPrefs().edit().putString("page", tab).apply { if (rules != null) putInt("rulesTab", rules) }.apply()
        render()
        scroll.scrollTo(0, 0)
    }

    private fun header(text: String, action: String? = null, actionColor: Int = cBlue, onAction: (() -> Unit)? = null) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (onAction != null) 44 else 32)
            setPadding(dp(22), dp(8), dp(22), 0)
            addView(grow(label(text, 13f, cSecondary, true)))
            if (action != null) addView(label(action, 13f, if (onAction != null) actionColor else cSecondary, onAction != null).apply {
                if (onAction != null) { setPadding(dp(14), dp(10), 0, dp(10)); isClickable = true; setOnClickListener { onAction() } }
            })
        }
        root.addView(row)
        lastHeader = row
    }

    private fun tintedIcon(res: Int, tint: Int): View = android.widget.FrameLayout(this).apply {
        background = fill((tint and 0x00FFFFFF) or 0x1F000000, 8)
        addView(android.widget.ImageView(this@MainActivity).apply { setImageResource(res); setColorFilter(tint) },
            android.widget.FrameLayout.LayoutParams(dp(18), dp(18)).apply { gravity = Gravity.CENTER })
        layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(12) }
    }

    /** An icon tile, a title with what it is set to underneath, an optional value, and a chevron when it opens something. */
    private fun iconRow(icon: Int, title: String, subtitle: String? = null, value: String? = null, valueColor: Int = cSecondary,
                        tint: Int = cBlue, onClick: (() -> Unit)? = null): View = rowShell(onClick).apply {
        if (listIcons) addView(tintedIcon(icon, tint))
        addView(grow(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(title, 15f, cLabel))
            if (subtitle != null) addView(label(subtitle, 13f, cSecondary))
        }))
        if (value != null) addView(label(value, 13f, valueColor).apply { setPadding(dp(8), 0, 0, 0) })
        if (onClick != null) addView(label("  ›", 20f, cDisabled))
    }

    private fun statusCard(title: String, subtitle: String, color: Int, action: String? = null, onClick: (() -> Unit)? = null): LinearLayout {
        val c = card().apply { background = fill(mix(cCard, color, 0.14f), 16) }
        c.add(rowShell(onClick).apply {
            addView(android.widget.ImageView(this@MainActivity).apply { setImageResource(R.drawable.ic_nav_protection); setColorFilter(color) },
                LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(12) })
            addView(grow(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(title, 16f, color, true))
                addView(label(subtitle, 13f, cLabel))
            }))
            if (action != null) addView(label(action, 13f, cBlue, true))
        })
        return c
    }

    private fun statCards(vararg stats: Pair<Triple<String, String, String>, Int>) {
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            stats.forEachIndexed { i, (t, color) ->
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = fill(cCard, 16)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    addView(label(t.first, 12f, cSecondary))
                    addView(label(t.second, 22f, color, true))
                    addView(label(t.third, 12f, cSecondary))
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = dp(10) })
            }
        }, LinearLayout.LayoutParams(match, wrap).apply { setMargins(dp(16), dp(4), dp(16), dp(4)) })
    }

    /** The screen's main action, always in the same place above the tabs. */
    private fun dock(main: String, onMain: () -> Unit, second: String? = null, onSecond: (() -> Unit)? = null) {
        dockBar.removeAllViews()
        dockBar.visibility = View.VISIBLE
        dockBar.addView(label(main, 16f, 0xFFFFFFFF.toInt(), true).apply {
            gravity = Gravity.CENTER; background = fill(cBlue, 12); isClickable = true
            setOnClickListener { onMain() }
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        if (second != null && onSecond != null) dockBar.addView(label(second, 16f, cBlue, true).apply {
            gravity = Gravity.CENTER; background = fill(cCard, 12); isClickable = true
            setPadding(dp(20), 0, dp(20), 0)
            setOnClickListener { onSecond() }
        }, LinearLayout.LayoutParams(wrap, dp(48)).apply { leftMargin = dp(8) })
    }

    private fun renderFull() {
        if (!consented()) { openScreen = null; renderDisclosure(); return }
        val now = Clock.now()
        Store.pruneUninstalled(this) { isInstalled(it) }
        val s = Store.get(this)
        root.removeAllViews()
        curBody = null
        dockBar.visibility = View.GONE

        page = uiPrefs().getString("page", "today") ?: "today"
        if (page == "setup") page = "settings"
        if (page == "downtime") page = "rules"
        if (pages.none { it.first == page }) page = "today"
        val setupOpen = try { Reliability.checks(reliabilityFacts(s)).count { !it.ok } } catch (e: Throwable) { 0 }
        buildBottomBar(s, setupOpen)

        val id = openScreen
        if (id != null) {
            val back = pages.first { it.first == page }.second
            root.addView(label("‹  $back", 16f, cBlue).apply {
                setPadding(dp(18), dp(10), dp(24), dp(6)); minimumHeight = dp(44); gravity = Gravity.CENTER_VERTICAL
                isClickable = true; setOnClickListener { closeScreen() }
            }, LinearLayout.LayoutParams(wrap, wrap))
            largeTitle(screenTitles.getValue(id).second, null)
            buildScreen(id, s)
        } else buildTab(s)

        val key = page + ":" + openScreen + ":" + rulesTab()
        if (shownScreen != null && shownScreen != key) {
            root.alpha = 0f; root.translationX = dp(28) * slideDir.toFloat()
            root.animate().alpha(1f).translationX(0f).setDuration(180).start()
        } else { root.alpha = 1f; root.translationX = 0f }
        shownScreen = key
        lastSig = signature()
    }

    private fun buildTab(s: Settings) {
        val now = Clock.now()
        drawn.clear()
        largeTitle(pages.first { it.first == page }.second, when (page) {
            "today" -> java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM"))
            "rules" -> when (rulesTab()) { 0 -> "Tightening is instant. Loosening waits."; 1 -> downtimeSubtitle(s, now); else -> "New apps are held until checked." }
            "protection" -> "What stops you undoing your commands."
            "history" -> "What was blocked, and why."
            else -> "Look, AI and backup."
        })
        when (page) {
            "today" -> pageToday(s)
            "rules" -> {
                root.addView(segmented(listOf("Commands", "Downtime", "Apps"), rulesTab()) { i ->
                    slideDir = if (i > rulesTab()) 1 else -1
                    goTab("rules", i)
                }.also { v -> (v as LinearLayout).let { for (k in 0 until it.childCount) { it.getChildAt(k).layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f) } } },
                    LinearLayout.LayoutParams(match, wrap).apply { setMargins(dp(16), dp(8), dp(16), dp(4)) })
                when (rulesTab()) { 0 -> pageCommands(s); 1 -> pageDowntime(s); else -> pageApps(s) }
            }
            "protection" -> pageProtection(s)
            "history" -> pageHistory(s)
            else -> pageSettings(s)
        }
        arrange(if (page == "rules") listOf("commands", "downtime", "apps")[rulesTab()] else page)
    }

    private fun buildScreen(id: String, s: Settings) {
        when (id) {
            "appearance" -> screenAppearance(s)
            "blocklook" -> screenBlockLook(s)
            "ai" -> screenAi(s)
            "backup" -> screenBackup(s)
            "a11y" -> accessibilityCards()
            "advanced" -> screenAdvanced(s)
            "delays" -> screenDelays(s)
            "health" -> screenHealth(s)
            "friend" -> screenFriend(s)
            "ext" -> screenExt(s)
            "permissions" -> screenPermissions(s)
            "owner" -> screenOwner(s)
            "schedule" -> screenSchedule(s)
            "allow_sched" -> screenAllowSchedule(s)
            "dim" -> screenDim(s)
            "winddown" -> screenWindDown(s)
            "media" -> screenMedia(s)
            "review" -> screenReview(s)
            "blocked_ai" -> screenBlockedAi(s)
            "blocked_you" -> screenBlockedYou(s)
            "ok_ai" -> screenOkAi(s)
            "ok_you" -> screenOkYou(s)
            "month" -> screenMonth(s)
        }
    }

    // ---------------------------------------------------------------- Today
    /** Every tab's sections, in their standard order. Each can be moved (Settings > Arrange, or the link under a page). */
    private val pageSections = linkedMapOf(
        "today" to ("Today" to listOf("status" to "Status", "stats" to "Next downtime and blocks", "waiting" to "Waiting to apply", "screen" to "Screen time today", "quick" to "Quick actions", "weekly" to "Weekly report (Sundays)")),
        "commands" to ("Rules: Commands" to listOf("sessions" to "Focus sessions", "rules" to "Commands that are on", "paused" to "Paused commands")),
        "downtime" to ("Rules: Downtime" to listOf("schedule" to "Schedule", "open" to "What stays open", "while" to "While it runs")),
        "apps" to ("Rules: Apps" to listOf("review" to "App review", "blocked" to "Blocked", "approved" to "Approved", "setup" to "Set up")),
        "protection" to ("Protection" to listOf("state" to "Checks and warnings", "phone" to "This phone", "browser" to "Your browser", "harder" to "Making loosening harder")),
        "history" to ("History" to listOf("numbers" to "Today's numbers", "week" to "Last 7 days", "recent" to "Recent blocks", "checked" to "Who checked", "more" to "More")),
        "settings" to ("Settings" to listOf("look" to "Look", "ai" to "AI", "data" to "Data", "help" to "Help")),
        "tabs" to ("Tabs along the bottom" to pages)
    )
    private val drawn = ArrayList<Pair<String, List<View>>>()

    /** Remembers which views [block] added, so [arrange] can put whole sections in the chosen order. */
    private fun section(id: String, block: () -> Unit) {
        val from = root.childCount
        block()
        if (root.childCount > from) drawn.add(id to (from until root.childCount).map { root.getChildAt(it) })
    }

    private fun orderOf(key: String): List<String> {
        val all = pageSections.getValue(key).second.map { it.first }
        val text = uiPrefs().getString("order.$key", null) ?: (if (key == "today") uiPrefs().getString("todayOrder", null) else null) ?: ""
        val saved = text.split(",").filter { it in all }.distinct()
        // A section that is new since the order was saved takes its standard place.
        val out = ArrayList(saved)
        all.forEachIndexed { i, id -> if (id !in out) out.add(minOf(i, out.size), id) }
        return out
    }

    private fun arrange(key: String) {
        if (drawn.isNotEmpty()) {
            val start = root.indexOfChild(drawn.first().second.first())
            for ((_, views) in drawn) for (v in views) root.removeView(v)
            var at = start
            for (id in orderOf(key)) for ((sid, views) in drawn) if (sid == id) for (v in views) root.addView(v, at++)
            drawn.clear()
        }
        root.addView(label("Arrange this page", 13f, cBlue, true).apply {
            gravity = Gravity.CENTER; setPadding(dp(16), dp(14), dp(16), dp(14)); isClickable = true
            setOnClickListener { showArrange(key) }
        }, LinearLayout.LayoutParams(match, wrap))
    }

    private fun showArrangeList() {
        val keys = pageSections.keys.toList()
        AlertDialog.Builder(this, dialogTheme).setTitle("Arrange")
            .setItems(keys.map { pageSections.getValue(it).first }.toTypedArray()) { _, i -> showArrange(keys[i]) }
            .setNegativeButton("Close", null).display()
    }

    private fun showArrange(key: String) {
        val (title, all) = pageSections.getValue(key)
        val seq = ArrayList(orderOf(key))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(8), dp(8)) }
        fun draw() {
            col.removeAllViews()
            seq.forEachIndexed { i, id ->
                col.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(grow(label(all.first { it.first == id }.second, 15f, cLabel)))
                    for ((arrow, d) in listOf("↑" to -1, "↓" to 1)) addView(label(arrow, 20f, if (i + d in seq.indices) cBlue else cDisabled).apply {
                        setPadding(dp(14), dp(10), dp(14), dp(10)); isClickable = true
                        contentDescription = "Move " + all.first { it.first == id }.second + (if (d < 0) " up" else " down")
                        setOnClickListener {
                            val j = i + d
                            if (j in seq.indices) { seq[i] = seq[j]; seq[j] = id; uiPrefs().edit().putString("order.$key", seq.joinToString(",")).apply(); draw(); render() }
                        }
                    })
                })
            }
        }
        draw()
        AlertDialog.Builder(this, dialogTheme).setTitle(title).setView(ScrollView(this).apply { addView(col) })
            .setPositiveButton("Done", null)
            .setNeutralButton("Reset") { _, _ -> uiPrefs().edit().remove("order.$key").remove(if (key == "today") "todayOrder" else "order.$key").apply(); render() }
            .display()
    }

    private fun pageToday(s: Settings) {
        val now = Clock.now()
        val svc = Watchdog.isServiceEnabled(this)
        val st = SleepSchedule.status(s.schedules, now)

        // What's new, once per version
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Throwable) { "" }
        if (ver.isNotEmpty() && uiPrefs().getString("seenVersion", null) != ver) {
            header("What's new in $ver")
            val wn = card()
            wn.add(rowShell().apply { addView(label(WHATS_NEW, 14f, cSecondary)) })
            wn.add(actionRow("Take a quick tour") { showTour() })
            wn.add(actionRow("Got it") { uiPrefs().edit().putString("seenVersion", ver).apply(); render() })
        }

        val issues = ArrayList<Triple<String, Int, (() -> Unit)?>>()
        if (!svc) issues.add(Triple<String, Int, (() -> Unit)?>("Accessibility service is off, so nothing is being blocked", cRed, { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) }))
        if (!s.protection) issues.add(Triple("Protection is off", cOrange, null))
        if (Watchdog.debuggingOn(this)) issues.add(Triple<String, Int, (() -> Unit)?>("USB debugging is on, so a computer can remove this app", cOrange, { try { startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } catch (e: Exception) { toast("Open Developer options in Settings") } }))
        if (Clock.lastMovedAt > 0L) {
            val h = Math.abs(Clock.lastMoved) / 60_000L
            issues.add(Triple("The phone's clock was changed by hand (${if (h >= 120) "${h / 60} hours" else "$h minutes"} ${if (Clock.lastMoved > 0) "ahead" else "behind"}). It is being ignored.", cOrange, null))
        }
        PlaceProbe.missing(this, s)?.let { why -> issues.add(Triple<String, Int, (() -> Unit)?>(why, cOrange, { PlaceProbe.fix(this, s) })) }
        if (s.aiReady && s.aiProvider != AppReview.ANTHROPIC) {
            AppReviewer.probeLocal(s) { if (!isFinishing) { lastSig = null; render() } }
            if (AppReviewer.localUp == false) {
                val why = if (s.aiKey.isNotEmpty()) "The local model isn't running, so AI checks are going to Claude, which costs money" else "The local model isn't running and there's no API key, so AI checks are off"
                issues.add(Triple<String, Int, (() -> Unit)?>(why, cOrange, { showText("Start the local model", "Open Termux and run:\n\nollama serve\n\nLeave it running. If you set up Termux:Boot, restarting the phone starts it too.\n\nThe app looks again when you come back to this page.") }))
            }
        }
        for (w in RuleHealthStore.warnings(this, s)) issues.add(Triple<String, Int, (() -> Unit)?>(w, cOrange, { showText("Rule check", w) }))
        val problems = listOf("eval", "rules", "screen", "dim", "media", "pip", "close").mapNotNull { k -> CrashLog.noteOf(this, "svc-$k")?.let { "$k: $it" } }
        if (problems.isNotEmpty()) issues.add(Triple<String, Int, (() -> Unit)?>("The service hit a problem (${problems.size}). Tap to see.", cOrange, { showText("Problems the service hit", problems.joinToString("\n\n") + "\n\nBlocking keeps working when one part fails.") }))
        section("status") {
            val commands = s.rules.count { it.isNotBlank() && !it.trim().startsWith("#") }
            val dash = statusCard(
                if (issues.isEmpty()) "Protected" else if (issues.size == 1) "1 thing needs attention" else "${issues.size} things need attention",
                if (issues.isEmpty()) "All checks pass · $commands command" + (if (commands == 1) "" else "s") + " on" else if (issues.any { it.third != null }) "Tap a line with › to fix it" else "Details below",
                if (issues.isEmpty()) cGreen else if (issues.any { it.second == cRed }) cRed else cOrange)
            for ((text, color, fix) in issues) dash.add(rowShell(fix).apply {
                addView(grow(label(text, 14f, color)))
                if (fix != null) addView(label("  ›", 20f, cDisabled))
            })
            if (Freeze.active(s, now) || Freeze.pausedNow(s, now)) dash.add(rowShell().apply {
                addView(grow(label((if (Freeze.active(s, now)) "Loosening is locked" else "Waiting timers are paused") + " until " + Freeze.endLabel(s), 14f, cOrange)))
            })
            // A stretch when blocking was off, already over. Shown once until dismissed; Health checks keeps the week's list.
            val past = AliveLog.recent(this, 24 * 3600_000L).filter { it.end > uiPrefs().getLong("gapSeen", 0L) }
            if (svc && past.isNotEmpty()) {
                header("Earlier today or yesterday")
                val pg = card()
                pg.add(rowShell { showText("Not running", past.joinToString("\n\n") { AliveLog.describe(it) }) }.apply {
                    addView(grow(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(label(if (past.size == 1) "Blocking was off for a while" else "Blocking was off ${past.size} times", 15f, cLabel, true))
                        addView(label(AliveLog.describe(past.last()).substringBefore(" (") + " · it is running again", 13f, cSecondary))
                    }))
                    addView(label("  ›", 20f, cDisabled))
                })
                pg.add(actionRow("Dismiss") { uiPrefs().edit().putLong("gapSeen", past.maxOf { it.end }).apply(); render() })
            }
            for ((nm, run) in s.sessions.filter { it.value.endAt > now }) dash.add(rowShell { showSessionScreen(nm) }.apply {
                addView(grow(label("Focus session \"$nm\" until " + SleepSchedule.formatClock(run.endAt, now) + (if (run.strict) " (strict)" else "") + (if (run.breakUntil > now) ", on break until " + SleepSchedule.formatClock(run.breakUntil, now) else ""), 14f, cBlue)))
            })
            val nothingSet = s.rules.isEmpty() && s.schedules.isEmpty() && s.limits.isEmpty() && s.blockSchedules.isEmpty() &&
                s.userBlocked.isEmpty() && !s.isOn(Features.AI) && Features.blocks.none { s.isOn(it) }
            if (svc && nothingSet) footer("Nothing is set up yet, so nothing is blocked. Add a command under Rules (for example: block instagram) or a downtime schedule.", cOrange)
        }

        for (block in orderOf("today")) section(block) { when (block) {
            "stats" -> {
                val next: Triple<String, String, String> = if (st.active)
                    Triple("Downtime", "On now", if (st.indefinite || st.until == null) "no end set" else "until " + SleepSchedule.formatClock(st.until!!, now))
                else {
                    val ms = SleepSchedule.msUntilNextChange(s.schedules, now)
                    if (ms == null) Triple("Next downtime", "None", "not scheduled")
                    else Triple("Next downtime", SleepSchedule.formatClock(now + ms, now), "in " + fmtMs(ms))
                }
                val two = try { BlockLog.summary(this, 2).perDay } catch (e: Throwable) { emptyList() }
                val today = two.lastOrNull()?.second ?: 0
                val before = if (two.size > 1) two[two.size - 2].second else 0
                statCards(next to cLabel, Triple("Blocks today", today.toString(), "yesterday $before") to cLabel)
            }
            "waiting" -> if (s.pending.isNotEmpty()) {
                header("Waiting to apply", "${s.pending.size} change" + (if (s.pending.size == 1) "" else "s"))
                val c = card()
                val paused = Freeze.pausedNow(s, now)
                for (p in s.pending) {
                    val left = ((Engine.dueAt(s, p) - now) / 1000).coerceAtLeast(0)
                    c.add(itemRow(Engine.describe(p.change, now), (if (paused) "Paused until " + Freeze.endLabel(s) + ", then " else "Applies in ") + Engine.formatSeconds(left), "Cancel", cBlue) {
                        Store.cancel(this, p.id); render()
                    })
                }
            }
            "screen" -> {
                val granted = LockState.usageGranted(this)
                val launch = if (granted) launcherApps().map { it.first }.toSet() else emptySet()
                val all = if (granted) screenTimeToday().entries.filter { it.key in launch }.sortedByDescending { it.value } else emptyList()
                header("Screen time today", if (all.isEmpty()) null else fmtMs(all.sumOf { it.value }))
                val stc = card()
                if (!granted) stc.add(valueRow("Turn on usage access", "to see screen time", cBlue) { try { startActivity(Intent(AndroidSettings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (e: Throwable) { } })
                else if (all.isEmpty()) stc.add(emptyRow("⏱", "No screen time yet today", "The apps you use will appear here."))
                else for ((pkg, ms) in all.take(4)) stc.add(usageRow(pkg, ms, all.first().value))
            }
            "quick" -> quickTiles()
        } }

        if (java.time.LocalDate.now().dayOfWeek == java.time.DayOfWeek.SUNDAY) section("weekly") {
            header("Weekly report")
            val wr = card()
            for ((k, v) in weeklyReportLines()) wr.add(valueRow(k, v, cSecondary))
            wr.add(actionRow("Share this week") { shareReport() })
        }
    }

    private fun quickTiles() {
        val chosen = (uiPrefs().getString("quick", "why,session,search") ?: "").split(",").filter { it.isNotEmpty() }
        val defs = quickDefs().filter { it.first in chosen }
        header("Quick actions", "Edit", cBlue) { customizeQuick() }
        val icons = mapOf("why" to R.drawable.ic_r_help, "search" to R.drawable.ic_r_search, "downtime" to R.drawable.ic_r_moon,
            "session" to R.drawable.ic_r_clock, "screen" to R.drawable.ic_r_phone, "report" to R.drawable.ic_r_share, "tour" to R.drawable.ic_r_help)
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            defs.forEachIndexed { i, d ->
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    background = fill(cCard, 16); minimumHeight = dp(68)
                    setPadding(dp(4), dp(10), dp(4), dp(10))
                    isClickable = true; setOnClickListener { d.third() }
                    addView(android.widget.ImageView(this@MainActivity).apply { setImageResource(icons[d.first] ?: R.drawable.ic_r_help); setColorFilter(cBlue) },
                        LinearLayout.LayoutParams(dp(22), dp(22)))
                    addView(label(d.second, 12f, cLabel).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = dp(8) })
            }
        }, LinearLayout.LayoutParams(match, wrap).apply { setMargins(dp(16), dp(4), dp(16), dp(4)) })
    }

    // ---------------------------------------------------------------- Rules: Commands
    private fun pageCommands(s: Settings) {
        val now = Clock.now()
        val sessions = RuleEffects.rulesOf(s.rules).filter { it.action == "session" }
        section("sessions") {
            run {
                header("Focus sessions", "＋ New", cBlue) { newSession(s) }
                val rc = card()
                if (sessions.isEmpty()) rc.add(emptyRow("⏱", "No focus sessions yet", "Tap ＋ New, pick the apps you still need, and start it."))
                for (sr in sessions) {
                    val run = s.sessions[sr.name]
                    if (run != null && run.endAt > now)
                        rc.add(valueRow(sr.name ?: "Session", "Until " + SleepSchedule.formatClock(run.endAt, now) + (if (run.strict) (if (run.breakUntil > now) " · on break" else if (sr.breakMin > 0) " · strict · tap for a break" else " · strict") else " · tap to end early"), cOrange) {
                            if (run.strict && sr.breakMin > 0 && run.breakUntil <= now) confirm("Take a break?", "${sr.breakMin} minutes with this session's blocks off, once a day. The strict lock on loosening stays on. Be sure: it can't be cut short.", "Take the break") { go(Change.sessionBreak(sr.name!!)) }
                            else if (run.strict) toast("This session is strict: it can't be ended early.")
                            else confirm("End \"${sr.name}\" early?", "Ending early loosens things, so it waits for the delay.", "End early") { go(Change.sessionStop(sr.name!!)) }
                        })
                    else rc.add(valueRow(sr.name ?: "Session", "Start · ${sr.minutes} min" + (if (sr.strict) " · strict" else ""), cBlue) { sessionMenu(sr.name!!, sr.minutes, sr.strict, sr.text) })
                }
            }
        }

        val active = ArrayList<RuleText.LineInfo>(); val paused = ArrayList<Pair<RuleText.LineInfo, String>>()
        val defsAll = RuleText.buildDefs(s.rules)
        for (li in RuleText.parseAll(s.rules)) {
            when (li.parsed) {
                is RuleText.Parsed.RuleLine, is RuleText.Parsed.Define -> active.add(li)
                is RuleText.Parsed.Comment -> {
                    val inner = li.line.trim().trimStart('#').trim()
                    if (inner.isNotEmpty() && RuleText.parseLine(inner, defsAll).let { it is RuleText.Parsed.RuleLine || it is RuleText.Parsed.Define }) paused.add(li to inner)
                }
                else -> {}
            }
        }
        section("rules") {
            header("On · ${active.size}", "Edit as text", cBlue) { editRules(s) }
            val ruleCard = card()
            if (active.isEmpty()) ruleCard.add(emptyRow("📝", "No commands on", "Tap ＋ New command below, or add a ready-made set under Tools."))
            for (li in active) ruleCard.add(ruleRow(li.line, li.line, false))
        }
        section("paused") {
            if (paused.isNotEmpty()) {
                header("Paused · ${paused.size}")
                val pc = card()
                for ((li, inner) in paused) pc.add(ruleRow(li.line, inner, true))
            }
        }
        footer("Swipe right to pause, left to remove.")
        dock("＋  New command", { showRuleBuilder() }, "Tools") { showTools(s) }
    }

    /** What a command is doing at this moment. Red is used only when it is blocking right now. */
    private fun commandState(s: Settings, command: String): Pair<String, Int> {
        val now = Clock.now()
        val defs = RuleText.buildDefs(s.rules)
        val parsed = RuleText.parseLine(command, defs)
        if (parsed is RuleText.Parsed.Define) return "A list" to cSecondary
        val r = (parsed as? RuleText.Parsed.RuleLine)?.rule ?: return "On" to cSecondary
        val usage = UsageStore.snapshot(this, now)
        val pkg = r.targets?.firstOrNull()?.pkg
        val holds = r.whenC == null || RuleText.matches(r.whenC, RuleEffects.ctx(s, pkg, r.section, now, java.time.ZoneId.systemDefault(), usage))
        val lt = r.limitTarget
        if (r.action == "limit" && lt != null && r.minutes > 0) {
            val left = r.minutes * 60_000L - (usage[lt.key] ?: 0L)
            return if (left <= 0L) "Blocking now" to cRed else (fmtMs(left + 59_999L) + " left") to cSecondary
        }
        return when (r.action) {
            "block", "hide" -> {
                val w = r.whenC
                if (holds) "Blocking now" to cRed
                else if (w is RuleText.Cond.Time && w.fromMin != null) ("From " + SleepSchedule.fmtHM(w.fromMin!!)) to cSecondary
                else if (w is RuleText.Cond.Down) "In downtime" to cSecondary
                else "Not now" to cSecondary
            }
            "pause" -> "On open" to cSecondary
            "session" -> if (s.sessions[r.name]?.let { it.endAt > now } == true) "Running" to cBlue else "Ready" to cSecondary
            "allow" -> (if (holds) "Allowing" else "Not now") to cSecondary
            else -> (if (holds) "On" else "Not now") to cSecondary
        }
    }

    // ---------------------------------------------------------------- Rules: Downtime
    private fun downtimeSubtitle(s: Settings, now: Long): String {
        val st = SleepSchedule.status(s.schedules, now)
        if (st.active) return if (st.indefinite || st.until == null) "Downtime is on" else "Downtime is on until " + SleepSchedule.formatClock(st.until!!, now)
        val ms = SleepSchedule.msUntilNextChange(s.schedules, now) ?: return "No downtime scheduled"
        return "Next downtime " + SleepSchedule.formatClock(now + ms, now)
    }

    /** Midnight to midnight, with the downtime hours filled in. */
    private inner class DayBar(val from: Int, val to: Int) : View(this@MainActivity) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: android.graphics.Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val r = h / 2f
            paint.color = cFill; c.drawRoundRect(0f, 0f, w, h, r, r, paint)
            val clip = android.graphics.Path().apply { addRoundRect(0f, 0f, w, h, r, r, android.graphics.Path.Direction.CW) }
            c.save(); c.clipPath(clip)
            paint.color = cBlue
            val a = w * from / 1440f; val b = w * to / 1440f
            if (to > from) c.drawRect(a, 0f, b, h, paint) else { c.drawRect(a, 0f, w, h, paint); c.drawRect(0f, 0f, b, h, paint) }
            c.restore()
        }
    }

    private fun pageDowntime(s: Settings) {
        val now = Clock.now()
        section("schedule") {
            val weekly = s.schedules.mapNotNull { e -> if (SleepSchedule.isOneOff(e)) null else SleepSchedule.parseEntry(e)?.let { e to it } }
            header("Schedule", "Edit", cBlue) { open("schedule") }
            if (weekly.isEmpty()) card().add(emptyRow("🌙", "No downtime yet", "Tap Edit to pick days and times."))
            for ((raw, _) in weekly) {
                val f = raw.split("|")
                val times = f.filter { it.contains(":") }.mapNotNull { SleepSchedule.parseHM(it) }
                val c = card()
                c.add(rowShell { open("schedule") }.apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label(SleepSchedule.describe(raw, now), 15f, cLabel, true))
                    if (times.size >= 2) {
                        addView(DayBar(times[0], times[1]), LinearLayout.LayoutParams(match, dp(14)).apply { topMargin = dp(10) })
                        addView(LinearLayout(this@MainActivity).apply {
                            addView(grow(label("00:00", 11f, cSecondary)))
                            addView(grow(label("12:00", 11f, cSecondary).apply { gravity = Gravity.CENTER }))
                            addView(grow(label("24:00", 11f, cSecondary).apply { gravity = Gravity.END }))
                        }, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(4) })
                    }
                })
            }
        }

        fun names(pkgs: List<String>): String = present(pkgs).mapNotNull { appLabel(it) }.sorted().let { n ->
            if (n.isEmpty()) "Nothing" else n.take(3).joinToString(", ") + (if (n.size > 3) "…" else "") }
        section("open") {
            header("What stays open")
            val st = card()
            st.add(iconRow(R.drawable.ic_r_app, "Allowed on schedule", names(s.allowedPackages), "${present(s.allowedPackages).size}") { open("allow_sched") })
        }

        section("while") {
            header("While it runs")
            val wc = card()
            val dims = listOf(Features.DIM_BRIGHT, Features.DIM_EXTRA, Features.DIM_NIGHT, Features.MONO_SCHEDULED).count { s.isOn(it) }
            wc.add(iconRow(R.drawable.ic_r_eye, "Screen", "Dim, night light, black and white", if (dims > 0) "On" else "Off", if (dims > 0) cGreen else cSecondary) { open("dim") })
            val wd = Options.value(s, Options.WD_MIN)
            wc.add(iconRow(R.drawable.ic_r_moon, "Wind-down", "Before downtime starts", if (wd > 0) "$wd m" else "Off") { open("winddown") })
            val mediaOn = s.isOn(Features.PAUSE_MEDIA) || s.isOn(Features.MEDIA_ENFORCE)
            wc.add(iconRow(R.drawable.ic_r_music, "Music and video", "Pause other apps", if (mediaOn) "On" else "Off", if (mediaOn) cGreen else cSecondary) { open("media") })
        }
        dock("Downtime schedules", { open("schedule") })
    }

    // ---------------------------------------------------------------- Rules: Apps
    private fun pageApps(s: Settings) {
        val on = s.isOn(Features.AI)
        section("review") {
            statusCard(
                if (!on) "App review is off" else if (!s.aiReady) "App review needs a key" else "App review is on",
                if (!on) "Tap to turn it on" else if (!s.aiReady) "New apps stay blocked until you add one" else AppReviewer.status(this),
                if (on && s.aiReady) cGreen else cOrange, "Open") { open("review") }
        }
        section("blocked") {
            header("Blocked")
            val b = card()
            b.add(iconRow(R.drawable.ic_r_spark, "By AI", value = "${present(s.aiBlocked).size}", tint = cRed) { open("blocked_ai") })
            b.add(iconRow(R.drawable.ic_r_person, "By you", value = "${s.userBlocked.size}", tint = cRed) { open("blocked_you") })
        }
        section("approved") {
            header("Approved")
            val a = card()
            a.add(iconRow(R.drawable.ic_r_spark, "By AI", value = "${s.aiOk.size}", tint = cGreen) { open("ok_ai") })
            a.add(iconRow(R.drawable.ic_r_person, "By you", value = "${present(s.aiManual).size}", tint = cGreen) { open("ok_you") })
        }
        section("setup") {
            header("Set up")
            val u = card()
            u.add(iconRow(R.drawable.ic_nav_rules, "What to block", "Your categories in plain words") { askAiRules(s) })
            u.add(iconRow(R.drawable.ic_r_key, "AI model and key", "Also in Settings") { open("ai") })
        }
        dock("Check apps now", {
            val cats = RuleEffects.categories(s.rules).isNotEmpty()
            when {
                !s.aiReady -> toast("Add your API key (or a model on this phone) first")
                !on && !cats -> toast("Switch App review on first")
                else -> {
                    if (on) AppReviewer.reviewAsync(this, null, force = true)
                    if (cats) AppReviewer.tagAsync(this, null, force = true)
                    toast("Checking in the background.")
                    handlerPost(3000) { render() }; handlerPost(8000) { render() }
                }
            }
        })
    }

    // ---------------------------------------------------------------- Protection
    private fun healthItems(s: Settings) = Health.check(HealthInput(
        protectionOn = s.protection, accessibilityOn = Watchdog.isServiceEnabled(this), overlayGranted = LockState.overlayGranted(this),
        usageGranted = LockState.usageGranted(this), adminActive = AdminReceiver.isActive(this), debuggingOn = Watchdog.debuggingOn(this),
        developerOptionsOn = developerOptionsOn(), multipleUsers = multipleUsersOn(),
        freezeLockOn = Freeze.configured(s), protectionDelaySeconds = s.delaySeconds(Groups.GUARD)
    ))

    private fun pageProtection(s: Settings) {
        val now = Clock.now()
        val svc = Watchdog.isServiceEnabled(this)
        val overlayOk = LockState.overlayGranted(this)
        val usageOk = LockState.usageGranted(this)
        val adminOn = AdminReceiver.isActive(this)
        val bad = healthItems(s).count { !it.ok && !it.optional }
        val stops = try { AliveLog.recent(this, 7 * 24 * 3600_000L).size } catch (e: Throwable) { 0 }
        section("state") {
            statusCard(if (bad == 0) "All checks pass" else "$bad open " + (if (bad == 1) "gap" else "gaps"),
                "Stopped $stops time" + (if (stops == 1) "" else "s") + " this week", if (bad == 0) cGreen else cOrange, "Details") { open("health") }
            if (s.protection && (!overlayOk || !usageOk)) footer("Turn on the items under Permissions. Until then your apps are covered.", cRed)
            if (s.protection && s.delaySeconds(Groups.GUARD) == 0L) footer("The Protection delay is none, so an unlock is instant and the guard is easy to get round. Set one under Delays.", cOrange)
            if (Watchdog.debuggingOn(this) && s.protection) footer("USB or wireless debugging is on, so a connected computer can remove this app. Turn it off in Developer options.", cOrange)
        }

        section("phone") {
            header("This phone")
            val c = card()
            c.add(toggleRow(s, Features.GUARD))
            val granted = listOf(svc, overlayOk, usageOk).count { it }
            c.add(iconRow(R.drawable.ic_nav_protection, "Permissions", "Accessibility, overlay, usage (admin is optional)",
                if (granted == 3) "All on" else "$granted of 3", if (granted == 3) cGreen else cOrange, if (granted == 3) cGreen else cOrange) { open("permissions") })
            val owner = OwnerMode.isOwner(this)
            c.add(iconRow(R.drawable.ic_r_phone, "Device owner", "Blocks safe mode and factory reset", if (owner) "On" else "Off", if (owner) cGreen else cSecondary, if (owner) cGreen else cBlue) { open("owner") })
            val unlocked = s.unlocked(now)
            c.add(iconRow(R.drawable.ic_r_key, "Unlock for 10 minutes", "To change app settings",
                if (unlocked) Engine.formatSeconds((s.unlockUntil - now) / 1000) + " left" else null, cOrange) {
                if (unlocked) toast("Settings is unlocked.") else go(Change.unlock())
            })
        }

        section("browser") {
            header("Your browser")
            val b = card()
            val beat = ExtServer.beats.values.maxByOrNull { it.at }
            val age = beat?.let { (Clock.now() - it.at) / 1000 }
            b.add(iconRow(R.drawable.ic_r_web, "Browser extension",
                if (age == null) "Not heard from yet" else if (age <= 20) "Connected" else "Heard from " + Engine.formatSeconds(age) + " ago",
                if (age == null) "Pair" else "Paired", if (age == null) cBlue else cGreen, if (age == null) cBlue else cGreen) { open("ext") })
            val cur = RuleEffects.rulesOf(s.rules).firstOrNull { it.action == "require" && it.browserOnly }
            val curName = cur?.targets?.firstOrNull()?.pkg?.let { ExtGuard.knownFor(it)?.label ?: it }
            b.add(iconRow(R.drawable.ic_r_lock, "Only browser", if (curName != null) "Other browsers are blocked" else "Block every other browser", curName ?: "Choose") { showBrowserPicker() })
        }

        section("harder") {
            header("Making loosening harder")
            val m = card()
            m.add(iconRow(R.drawable.ic_r_clock, "Delays", "Set for each group of settings") { open("delays") })
            val friend = s.friendKey.isNotEmpty()
            m.add(iconRow(R.drawable.ic_r_person, "Friend code", "A friend holds the code", if (friend) "On" else "Off", if (friend) cGreen else cSecondary) { open("friend") })
        }
    }

    // ---------------------------------------------------------------- History
    private fun pageHistory(s: Settings) {
        val now = Clock.now()
        val two = try { BlockLog.summary(this, 2).perDay } catch (e: Throwable) { emptyList() }
        val st = Streaks.compute(ReportStore.loosened(this), ReportStore.first(this, now), java.time.LocalDate.now().toEpochDay())
        section("numbers") {
            statCards(
                Triple("Blocks today", (two.lastOrNull()?.second ?: 0).toString(), "yesterday " + (if (two.size > 1) two[two.size - 2].second else 0)) to cLabel,
                Triple("Days without loosening", st.current.toString(), "best ${st.best}") to (if (st.current > 0) cGreen else cLabel))
        }

        section("week") {
            header("Last 7 days", "30 days", cBlue) { open("month") }
            val week = try { BlockLog.summary(this, 7) } catch (e: Throwable) { null }
            val wc = card()
            if (week != null && week.perDay.any { it.second > 0 }) wc.add(BarsView(week.perDay, cBlue, cSecondary))
            else wc.add(emptyRow("🛡", "Nothing blocked yet", "Each block will be counted here."))
        }

        section("recent") {
            val recent = try { BlockLog.entries(this).sortedByDescending { it.at } } catch (e: Throwable) { emptyList() }
            if (recent.isNotEmpty()) {
                header("Recent blocks", "See all", cBlue) { showBlockLog() }
                val rc = card()
                for (e in recent.take(5)) rc.add(rowShell { showText(e.title, e.why) }.apply {
                    val ic = appIconFor(e.pkg, 30)
                    if (ic != null) addView(android.widget.ImageView(this@MainActivity).apply { setImageDrawable(ic) }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(12) })
                    else addView(tintedIcon(R.drawable.ic_r_web, cRed))
                    addView(grow(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(label(e.title, 15f, cLabel))
                        addView(label(e.why.take(60) + (if (e.why.length > 60) "…" else ""), 13f, cSecondary))
                    }))
                    addView(label(SleepSchedule.formatClock(e.at, now), 13f, cSecondary).apply { setPadding(dp(8), 0, 0, 0) })
                })
            }
        }
        section("checked") {
            val (local, claude) = AppReviewer.counts(this)
            if (local + claude > 0) {
                header("Who checked", "last 7 days")
                statCards(Triple("Local model", local.toString(), "free") to cLabel, Triple("Claude", claude.toString(), "costs money") to cLabel)
                val (saved, spent) = AppReviewer.money(this, s)
                if (local > 0 || spent > 0) footer("Estimate, in US dollars: the local model saved about " + AppReview.money(saved) + (if (spent > 0) ", and Claude cost about " + AppReview.money(spent) else "") + ".")
                AppReviewer.lastChecker(this)?.let { (who, at) -> footer("Last AI check: " + who + " at " + SleepSchedule.formatClock(at, now) + ".") }
            }
        }
        section("more") {
            header("More")
            val m = card()
            m.add(iconRow(R.drawable.ic_r_share, "Weekly report", "Share or read your week") {
                AlertDialog.Builder(this, dialogTheme).setTitle("Your week")
                    .setMessage(weeklyReportLines().joinToString("\n") { it.first + ": " + it.second } + "\n\n" + ReportStore.lines(this).joinToString("\n\n"))
                    .setPositiveButton("Share") { _, _ -> shareReport() }.setNeutralButton("Summary") { _, _ -> showWeeklySummary() }
                    .setNegativeButton("Close", null).display()
            })
            m.add(iconRow(R.drawable.ic_r_app, "Every app", "What happens to each app and why") { showAllVerdicts() })
        }
    }

    private fun screenMonth(s: Settings) {
        val month = try { BlockLog.summary(this, 30) } catch (e: Throwable) { null }
        val c = card()
        if (month != null && month.perDay.any { it.second > 0 }) {
            c.add(HeatView(month.perDay, cBlue, cFill))
            footer("One square per day. Darker means more blocks.")
        } else c.add(emptyRow("🛡", "Nothing blocked yet", "Each block will be counted here."))
        try { bits_streak(card()) } catch (e: Throwable) { }
    }

    // ---------------------------------------------------------------- Settings
    private fun pageSettings(s: Settings) {
        section("look") {
            header("Look")
            val l = card()
            l.add(iconRow(R.drawable.ic_r_eye, "Appearance", "Theme, accent, black cards, row size") { open("appearance") })
            l.add(iconRow(R.drawable.ic_r_lock, "Block screen", "Style and your own note") { open("blocklook") })
            l.add(iconRow(R.drawable.ic_nav_rules, "Arrange", "Sections on every page, and the tabs") { showArrangeList() })
        }
        section("ai") {
            header("AI")
            val a = card()
            a.add(iconRow(R.drawable.ic_r_key, "AI model and key", "For command checks and App review",
                if (s.aiReady) "Set" else "Not set", if (s.aiReady) cGreen else cOrange) { open("ai") })
        }
        section("data") {
            header("Data")
            card().add(iconRow(R.drawable.ic_r_share, "Backup and sharing", "Export, import, focus-rules file") { open("backup") })
        }
        section("help") {
            header("Help")
            val h = card()
            h.add(iconRow(R.drawable.ic_r_search, "Search", "Find a setting, command or app") { showSearch() })
            h.add(iconRow(R.drawable.ic_r_help, "Take the tour") { showTour() })
            h.add(iconRow(R.drawable.ic_nav_protection, "How Accessibility is used") { open("a11y") })
            h.add(iconRow(R.drawable.ic_nav_settings, "Advanced", "Screen capture, older switches") { open("advanced") })
        }
        root.addView(label("Focus Filter Suite " + versionName(), 12f, cSecondary).apply { gravity = Gravity.CENTER; setPadding(0, dp(24), 0, 0) })
    }

    // ---------------------------------------------------------------- detail screens

    private fun screenAppearance(s: Settings) {
        fun put(change: android.content.SharedPreferences.Editor.() -> Unit) {
            uiPrefs().edit().apply(change).apply(); loadLook(); render()
        }
        header("Theme")
        val th = card()
        th.add(choiceRow("Appearance", listOf("Auto", "Light", "Dark"), themeMode) { mode ->
            themeMode = mode
            scroll.setBackgroundColor(cBg)
            applyBarStyle()
            render()
        })
        th.add(switchRow("Pure black cards", blackUi, "Dark mode only") { on -> put { putBoolean("black", on) } })
        header("Accent colour", accentNames[accentI])
        val keep = accentI
        val shades = accentNames.indices.map { accentI = it; cBlue }
        accentI = keep
        val ac = card()
        ac.add(ChipFlow(this, dp(10), dp(10)).apply {
            setPadding(dp(14), dp(14), dp(14), dp(14))
            shades.forEachIndexed { i, shade ->
                addView(label(if (i == keep) "✓" else " ", 15f, 0xFFFFFFFF.toInt(), true).apply {
                    gravity = Gravity.CENTER
                    background = fill(shade, 0, true)
                    contentDescription = accentNames[i]
                    width = dp(40); height = dp(40)
                    isClickable = true
                    setOnClickListener { put { putInt("accent", i) } }
                })
            }
        })
        header("Layout")
        val ly = card()
        ly.add(choiceRow("Text size", listOf("Small", "Standard", "Large"), uiPrefs().getInt("textSize", 1)) { i -> put { putInt("textSize", i) } })
        ly.add(choiceRow("Corners", listOf("Square", "Standard", "Round"), cornerStyle) { i -> put { putInt("corners", i) } })
        ly.add(choiceRow("Row spacing", listOf("Compact", "Comfortable"), if (compactUi) 0 else 1) { i -> put { putBoolean("compact", i == 0) } })
        ly.add(switchRow("Icons in lists", listIcons) { on -> put { putBoolean("listIcons", on) } })
        ly.add(switchRow("Names under tab icons", tabLabels) { on -> put { putBoolean("tabLabels", on) } })
    }

    private fun screenBlockLook(s: Settings) {
        val now = Clock.now()
        val ap = card()
        val noteNow = getSharedPreferences("ui", Context.MODE_PRIVATE).getString("note", "") ?: ""
        ap.add(valueRow("Note on the block screen", if (noteNow.isBlank()) "Not set" else "“" + noteNow.take(22) + (if (noteNow.length > 22) "…" else "") + "”", cBlue) { askNote(noteNow) })
        ap.add(valueRow("Block screen style", blockStyleNames[getSharedPreferences("ui", Context.MODE_PRIVATE).getInt("blockStyle", 0).coerceIn(0, 2)], cBlue) {
            AlertDialog.Builder(this, dialogTheme).setTitle("Block screen style").setItems(blockStyleNames.toTypedArray()) { _, i ->
                getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putInt("blockStyle", i).apply(); render()
            }.setNegativeButton("Cancel", null).display()
        })
    }

    private fun screenAi(s: Settings) {
        val now = Clock.now()
        header("Which AI checks your apps")
        val ai = card()
        val usesLocal = s.aiProvider != AppReview.ANTHROPIC
        ai.add(valueRow("Which AI", AppReview.providerLabel(s.aiProvider), cBlue) { askAiProvider(s) })
        ai.add(valueRow("Anthropic API key", if (s.aiKey.isEmpty()) "Not set" else "Set", if (s.aiKey.isEmpty()) cOrange else cGreen) { askAiKey(s) })
        if (usesLocal) {
            ai.add(valueRow("Local address", AppReview.localUrl(s.localAi), cSecondary) { askAiLocal(s, address = true) })
            ai.add(valueRow("Local model", AppReview.localModel(s.localAi), cSecondary) { askAiLocal(s, address = false) })
        }
        ai.add(valueRow("Anthropic model", AppReview.modelLabel(s.aiModel), cSecondary) { askAiModel(s) })
        ai.add(actionRow("Test the AI connection") { AppReviewer.testConnection(this); handlerPost(100) { render() }; handlerPost(2500) { render() }; handlerPost(8000) { render() }; handlerPost(30000) { render() } })
        AppReviewer.testStatus(this)?.let { t -> ai.add(rowShell().apply { addView(grow(label(t, 13f, if (t.startsWith("Test failed")) cRed else cSecondary))) }) }
        footer("The same choices as the Firefox extension. If the local model is off, Anthropic is asked instead, so stopping the server is no way round. That needs your API key. With no key, nothing new is reviewed while the server is off. Asking Anthropic less, or using Haiku instead of Sonnet, waits for the review delay.")
        if (usesLocal) {
            header("Morning reminder")
            val mr = card()
            mr.add(choiceRow("Tell me if it isn't running", MorningCheck.hours.map { if (it == 0) "Off" else "$it:00" }, MorningCheck.hours.indexOf(MorningCheck.hour(this)).coerceAtLeast(0)) { i -> MorningCheck.setHour(this, MorningCheck.hours[i]); render() })
            footer("A notification around this time, once a day. Tapping it opens Termux.")
        }
    }

    private fun screenDelays(s: Settings) {
        val now = Clock.now()
        header("How long loosening waits")
        val c = card()
        c.add(delayRow(s, Groups.RULES, "Commands (including limits)"))
        c.add(delayRow(s, Groups.GUARD, "Protection"))
        c.add(delayRow(s, Groups.SLEEP, "Scheduled downtime"))
        c.add(delayRow(s, Groups.AI, "Allowing blocked apps"))
        c.add(optionRow(s, Options.COOL_S))
        footer("Tightening is always instant. A longer delay applies at once; a shorter one waits out the current delay.")
    }

    private fun screenHealth(s: Settings) {
        val now = Clock.now()
        val svc = Watchdog.isServiceEnabled(this)
        header("Reliability")
        val rel = Reliability.sorted(Reliability.checks(reliabilityFacts(s)))
        val relCard = card()
        relCard.add(rowShell {
            getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putBoolean("relAll", !relAll()).apply(); render()
        }.apply {
            val okN = rel.count { it.ok }
            addView(RingView(okN, rel.size, if (rel.all { it.ok }) cGreen else cOrange, cFill, "$okN/${rel.size}", cLabel), LinearLayout.LayoutParams(dp(64), dp(64)).apply { rightMargin = dp(14) })
            addView(grow(label(Reliability.summary(rel), 17f, if (rel.all { it.ok }) cGreen else cOrange)))
            addView(label(if (relAll()) "Hide ok" else "Show all", 14f, cBlue))
        })
        for (ck in rel.filter { relAll() || !it.ok }) relCard.add(valueRow((if (ck.ok) "✓ " else "✗ ") + ck.name, ck.detail, if (ck.ok) cSecondary else cOrange) { if (ck.name == "Battery" && !ck.ok) requestBatteryUnrestricted() else if (ck.fixHint.isNotEmpty()) showText(ck.name, ck.detail + "\n\n" + ck.fixHint) })
        run {
            val gaps = AliveLog.recent(this, 7 * 24 * 3600_000L)
            relCard.add(valueRow("Times it wasn't running (7 days)", if (gaps.isEmpty()) "None" else "${gaps.size}: tap for the times", if (gaps.isEmpty()) cSecondary else cOrange) {
                showText("Not running", if (gaps.isEmpty()) "Focus Filter has been running the whole time since it was last switched on." else gaps.reversed().joinToString("\n\n") { AliveLog.describe(it) })
            })
        }
        val streakCard = card()
        run {
            val st2 = Streaks.compute(ReportStore.loosened(this), ReportStore.first(this, now), java.time.LocalDate.now().toEpochDay())
            streakCard.add(valueRow("Days without loosening", "${st2.current} (best ${st2.best})", if (st2.current > 0) cGreen else cSecondary))
            streakCard.add(valueRow("Weekly report", "Open", cBlue) { showText("Your week", ReportStore.lines(this).joinToString("\n\n")) })
        }
        header("Ways around protection")
        val health = healthItems(s)
        val hc = card()
        for (h in health) hc.add(valueRow(h.label, if (h.ok) "OK" else if (h.optional) "Optional" else "Fix", if (h.ok) cGreen else if (h.optional) cSecondary else cOrange) {
            toast(if (h.ok) "${h.label}: fine" else h.advice)
        })
        footer("Each orange line is a way around Protection that is open right now. Tap it for what to do. The strongest fix is outside the app: someone else keeps your lock-screen PIN.")
        header("Service")
        val status = card()
        status.add(valueRow("Accessibility service", if (svc) "On" else "Off", if (svc) cGreen else cRed) { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) })
        CrashLog.noteOf(this, "svc-ok")?.let { status.add(valueRow("Last check by the service", it.removeSuffix(" checking"), cSecondary)) }
        status.add(actionRow("Run the self-test") { runSelfTest() })
    }

    private fun screenFriend(s: Settings) {
        val now = Clock.now()
        val fc = card()
        if (s.friendKey.isEmpty()) fc.add(valueRow("Friend code", "Off · set up", cBlue) { startFriendSetup() })
        else fc.add(valueRow("Friend code", "On: loosening needs a code from your friend", cGreen) {
            confirm("Remove the friend code?", "Removing it needs a code from your friend, and then waits for the delay.", "Remove") { go(Change.friendClear()) }
        })
        footer("With a friend code on, anything that loosens (and the break in a strict session) needs a fresh 6-digit code from a friend's authenticator app, on top of its delay. Tightening never needs one.")

    }

    private fun screenExt(s: Settings) {
        val now = Clock.now()
        val extCard = card()
        extCard.add(valueRow("Pairing token", "Tap to copy, then paste it into the extension", cBlue) {
            (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Focus Filter pairing token", ExtServer.token(this)))
            toast("Copied. Paste it into the extension's Pixel pairing box.")
        })
        run {
            val nowE = Clock.now()
            if (ExtServer.beats.isEmpty()) extCard.add(valueRow("Heartbeat", if (ExtServer.port == 0) "Server not running (turn the accessibility service on)" else "None yet (port ${ExtServer.port})", cSecondary))
            for ((ch, b) in ExtServer.beats) {
                val age = (nowE - b.at) / 1000
                extCard.add(valueRow(when (ch) { "nightly" -> "Firefox Nightly"; "beta" -> "Firefox Beta"; "release" -> "Firefox"; "edge" -> "Microsoft Edge"; else -> "Chromium browser" }, (if (age <= 20) "connected" else "last seen " + Engine.formatSeconds(age) + " ago") + (if (!b.privateAllowed) " · NOT allowed in private windows" else "") + (if (b.extVersion.isNotEmpty()) " · v" + b.extVersion else ""), if (age <= 20 && b.privateAllowed) cGreen else cOrange))
            }
            val ca = ExtServer.committedAt(this)
            extCard.add(valueRow("Extension rules kept for reinstalls", if (ca == 0L) "None yet" else "Saved " + SleepSchedule.formatClock(ca, nowE) + (if (ExtServer.hasPending(this)) " · a looser copy is waiting out the delay" else ""), cSecondary))
        }
        run {
            val cur = RuleEffects.rulesOf(s.rules).firstOrNull { it.action == "require" && it.browserOnly }
            val curName = cur?.targets?.firstOrNull()?.pkg?.let { ExtGuard.knownFor(it)?.label ?: it }
            extCard.add(valueRow("Only browser", if (curName != null) "$curName: every other browser, and web pages inside other apps, are blocked" else "None chosen: tap to pick one", if (curName != null) cGreen else cBlue) { showBrowserPicker() })
        }
        footer("Pick one browser with the extension in it: it is then the only way to open web pages (a require browser line in Commands). Or write  require extension firefox-nightly  to guard a browser without blocking the others. A Chromium browser's heartbeat can lag by up to a minute.")

    }

    private fun screenPermissions(s: Settings) {
        val now = Clock.now()
        val svc = Watchdog.isServiceEnabled(this)
        val prot = card()
        prot.add(valueRow("Accessibility service", if (svc) "On" else "Off", if (svc) cGreen else cRed) { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) })
        val overlayOk = LockState.overlayGranted(this)
        val usageOk = LockState.usageGranted(this)
        prot.add(valueRow("Display over other apps", if (overlayOk) "On" else "Needed", if (overlayOk) cGreen else cRed) {
            if (overlayOk) toast("Already on. It can't be switched off while Protection is on.") else LockState.openSettings(this, Need.OVERLAY)
        })
        prot.add(valueRow("Usage access", if (usageOk) "On" else "Needed", if (usageOk) cGreen else cRed) {
            if (usageOk) toast("Already on. It can't be switched off while Protection is on.") else LockState.openSettings(this, Need.USAGE)
        })
        val adminOn = AdminReceiver.isActive(this)
        prot.add(valueRow("Device administrator (optional)", if (adminOn) "On" else "Off", if (adminOn) cGreen else cSecondary) {
            if (adminOn) toast("Already on. Deactivating it is a protected page.") else startActivity(AdminReceiver.activateIntent(this))
        })
        footer("While Protection is on, the app-info page (Uninstall / Force stop), installers, developer options and the clock are blocked. " +
            "Device administrator is optional: it stops the app being uninstalled, including by adb from a computer, until it is deactivated (a protected page). Without it everything else still works. " +
            "If Accessibility, Display over other apps or Usage access gets switched off, your apps are covered until it is back on. " +
            "Calls, the notification shade, Settings, the home screen and this app keep working.")
        if (!svc) footer("On Android 13+ the Accessibility switch can be greyed out: open this app's App info, tap ⋮, then Allow restricted settings.", cRed)
    }

    private fun screenOwner(s: Settings) {
        val now = Clock.now()
        val ownerCard = card()
        val isOwner = OwnerMode.isOwner(this)
        ownerCard.add(valueRow("Device owner", if (isOwner) "Yes" else "No", if (isOwner) cGreen else cSecondary) {
            if (isOwner) toast("The app is the device owner.") else showOwnerSetup()
        })
        if (isOwner && Watchdog.debuggingOn(this)) ownerCard.add(valueRow("USB debugging is still on", "Turn it off now that device owner is set (tap to open Developer options)", cOrange) {
            try { startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } catch (e: Exception) { toast("Open Settings → System → Developer options.") }
        })
        if (isOwner) {
            ownerCard.add(toggleRow(s, Features.OWNER_LOCK, "Android itself refuses: safe mode, factory reset, USB debugging, changing the date and time, Force stop / Clear data, new users, unknown-source installs, and removing apps named by protect lines."))
            ownerCard.add(toggleRow(s, Features.OWNER_SUSPEND, "Blocked apps are suspended by Android and can't start, so there is no screen to get round. You see Android's \"app paused\" box instead of the block screen. System and essential apps are never suspended."))
            val canGive = !s.isOn(Features.OWNER_LOCK) && !s.isOn(Features.OWNER_SUSPEND)
            ownerCard.add(actionRow(if (canGive) "Give up device owner" else "Give up device owner (switch both off first; that waits for the Protection delay)") {
                if (!canGive) toast("Turn both switches off first. Turning them off waits for the delay.")
                else confirm("Give up device owner?", "Android's locks come off and the app is an ordinary app again. Getting it back needs the computer command again.", "Give up") {
                    toast(if (OwnerMode.giveUp(this)) "Done" else "Couldn't give it up")
                    render()
                }
            })
        } else {
            // A live checklist for the one-time computer step. The app can't see accounts, so that step is by hand.
            val unlockedNow = !s.protection || s.unlocked(now)
            ownerCard.add(valueRow("1. Unlock Settings", if (!s.protection) "Protection is off: nothing to unlock" else if (unlockedNow) "Unlocked for " + Engine.formatSeconds((s.unlockUntil - now) / 1000) else "Locked: tap to request (waits for the Protection delay, then 10 minutes)", if (unlockedNow) cGreen else cOrange) {
                if (!unlockedNow) go(Change.unlock()) else toast("Settings is unlocked. Do steps 2 to 5 before the window ends.")
            })
            val dbg = Watchdog.debuggingOn(this)
            ownerCard.add(valueRow("2. USB debugging", if (dbg) "On" else "Off: tap to open Developer options", if (dbg) cGreen else cOrange) {
                if (!unlockedNow) toast("Settings is locked. Request the unlock in step 1 first.")
                else try { startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } catch (e: Exception) { toast("Open Settings → System → Developer options (turn them on by tapping Build number 7 times).") }
            })
            val ticks = backupTicks().size
            ownerCard.add(valueRow("3. Save your data", if (backupDone()) "All ticked" else "$ticks of ${backupItems.size} ticked. Removing an account deletes data kept only on the phone (Google Fit history, chats). Tap to tick them off", if (backupDone()) cGreen else cOrange) { showBackupCheck() })
            val multi = multipleUsersOn()
            ownerCard.add(valueRow("4. Accounts and other users", if (multi) "Other users exist: remove them" else "Remove your Google account (the app can't check this). Tap to open accounts", if (multi) cOrange else cSecondary) {
                val openAccounts = { try { startActivity(Intent(AndroidSettings.ACTION_SYNC_SETTINGS)) } catch (e: Exception) { toast("Open Settings → Passwords & accounts.") } }
                if (backupDone()) openAccounts()
                else confirm("Data not saved yet", "You haven't ticked everything on the save list. Removing an account can delete health history, chats and other data kept only on this phone, and it can't be undone.", "Open accounts anyway") { openAccounts() }
            })
            val cmdLine = OwnerMode.setupCommand(this)
            ownerCard.add(valueRow("5. Run on a computer", "Tap to copy the command; plug in, allow debugging, paste it", cBlue) {
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("command", cmdLine))
                toast("Copied: $cmdLine")
            })
            ownerCard.add(actionRow("Send the command to my computer") {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, cmdLine), "Send the command"))
            })
            ownerCard.add(valueRow("6. Check", "This card turns to Yes when it worked. Then add your accounts back and switch the lock on", cSecondary))
            ownerCard.add(actionRow("Full instructions") { showOwnerSetup() })
        }
        footer("Device owner is what apps like Andoff use to block safe mode, factory reset and uninstalling. It can only be set from a computer, and Android usually insists no accounts are on the phone at that moment. Two things to know first: with the lock on, factory reset and USB debugging are refused until you switch the lock off, which waits for the Protection delay; and only one app can be device owner, so this can't be used together with Andoff. This has not been tried on a real phone.", cOrange)

    }

    private fun screenSchedule(s: Settings) {
        val now = Clock.now()
        header("Schedules")
        val sched = card()
        if (s.schedules.isEmpty()) sched.add(emptyRow("🌙", "No downtime yet", "Pick days and times in the form below, then Add."))
        for (e in s.schedules) {
            val wait = pendingFor(s, Change.SCHED_REMOVE, e)
            sched.add(itemRow(SleepSchedule.describe(e, now), wait?.let { "Removing ${dueText(s, it)}, still active until then" },
                if (wait != null) "Keep" else "Remove", if (wait != null) cGreen else cRed) {
                if (wait != null) keep(wait) else go(Change.removeSchedule(e))
            })
        }
        footer("During downtime every app is blocked except the ones under What stays open.")

        header("Add a schedule")
        val form = card()
        val names = listOf("S", "M", "T", "W", "T", "F", "S")
        val days = rowShell().apply { setPadding(dp(10), dp(10), dp(10), dp(10)) }
        for (d in 0..6) {
            val on = d in formDays
            days.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, wrap, 1f)
                addView(label(names[d], 15f, if (on) 0xFFFFFFFF.toInt() else cLabel, true).apply {
                    gravity = Gravity.CENTER
                    background = fill(if (on) cBlue else cFill, 0, oval = true)
                    layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                    isClickable = true
                    setOnClickListener { if (on) formDays.remove(d) else formDays.add(d); render() }
                })
            })
        }
        form.add(days)
        form.add(valueRow("Starts", formStart, cBlue) { pickTime(formStart) { formStart = it; render() } })
        form.add(valueRow("Ends", formEnd, cBlue) { pickTime(formEnd) { formEnd = it; render() } })
        form.add(actionRow("Add schedule", enabled = formDays.isNotEmpty()) {
            val entry = SleepSchedule.makeRecurring(formDays, formStart, formEnd)
            if (entry == null) toast("Pick at least one day, and different start and end times")
            else {
                val o = Store.request(this, Change.addSchedule(entry))
                if (o !is Outcome.Rejected) formDays.clear()
                report(o)
            }
        })
        footer(if (formDays.isEmpty()) "Tap the days this schedule should repeat on." else "Ends earlier than it starts means it runs overnight.")

        val schedDelay = card().also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(16) }
        schedDelay.add(delayRow(s, Groups.SLEEP, "Delay for removing or allowing (scheduled downtime)"))

    }

    private fun screenAllowSchedule(s: Settings) {
        val now = Clock.now()
        header("Allowed during scheduled downtime")
        appChips(s.allowedPackages, "Allow an app",
            { pkg, name -> confirm("Stop allowing $name?", "It will be blocked during scheduled downtime.", "Remove") { go(Change.disallow(pkg)) } },
            { pickApp(s) })
        footer("Apps that stay usable during the repeating schedules. Removing one is instant; adding one waits for the delay below.")
        val d = card()
        d.add(delayRow(s, Groups.SLEEP, "Delay for removing or allowing"))
    }

    private fun screenDim(s: Settings) {
        val now = Clock.now()
        val xOk = DisplayDim.canWriteSecure(this)
        val bOk = DisplayDim.canWriteBrightness(this)
        val nOk = MediaEnforcer.hasAccess(this)
        // What is set up, at a glance; each pill opens the fix when something is missing.
        chipCard(listOf<Triple<String, Int, () -> Unit>>(
            Triple((if (bOk) "✓ " else "! ") + "Brightness", if (bOk) cGreen else cOrange, {
                if (bOk) toast("Brightness control is allowed.") else startActivity(Intent(android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS, android.net.Uri.parse("package:$packageName")))
            }),
            Triple((if (xOk) "✓ " else "! ") + "Extra dim, Night light, B&W", if (xOk) cGreen else cOrange, {
                if (xOk) toast("Already allowed.") else AlertDialog.Builder(this, dialogTheme)
                    .setTitle("Allow Extra dim, Night light and black and white")
                    .setMessage("Android only lets an app switch these on after a one-time grant from a computer. With the phone connected by USB and USB debugging on, run:\n\n${DisplayDim.GRANT_COMMAND}\n\nBrightness works without this.")
                    .setPositiveButton("Copy command") { _, _ ->
                        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("command", DisplayDim.GRANT_COMMAND))
                        toast("Copied")
                    }
                    .setNegativeButton("Close", null)
                    .display()
                Unit
            }),
            Triple((if (nOk) "✓ " else "! ") + "Notification access", if (nOk) cGreen else cOrange, {
                if (nOk) toast("Already allowed.") else askNotificationAccess()
            })
        ))
        footer("✓ means allowed. Tap a pill marked ! to set it up.")

        val dimCard = card().also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(16) }
        dimCard.add(toggleRow(s, Features.DIM_BRIGHT, "Sets the brightness to the level below while downtime is on, then puts it back."))
        dimCard.add(optionRow(s, Options.DT_BRIGHT))
        dimCard.add(rowShell().apply {
            addView(grow(label(
                if (!bOk) "Brightness needs \"Modify system settings\": tap the Brightness pill above to allow it."
                else (DisplayDim.brightNote(this@MainActivity)?.let { "Last change: $it" } ?: "Nothing changed yet. It applies when downtime starts."), 14f, if (bOk) cSecondary else cOrange)))
        })
        dimCard.add(toggleRow(s, Features.DIM_EXTRA, "Pixel's Extra dim, at full strength."))
        dimCard.add(toggleRow(s, Features.DIM_NIGHT, "Warm, low-blue Night light."))
        dimCard.add(toggleRow(s, Features.MONO_SCHEDULED, "Grayscale during scheduled downtime."))
        dimCard.add(rowShell().apply { addView(grow(label("Right now: " + DisplayDim.status(this@MainActivity), 14f, cSecondary))) })
        dimCard.add(actionRow("Try the three dim options for 6 seconds") {
            if (!xOk && !bOk) toast("Allow brightness or the one-time setup first") else {
                val r = DisplayDim.test(this)
                toast("Now: $r")
                handlerPost(6_500L) { render() }
            }
        })
        footer("These apply during any downtime, switch on and off at once with no delay, and follow a downtime that is already running. While one is on, it is switched back on if something turns it off. Each goes back to how it was when downtime ends.")

        footer("Brightness changes apply at once in both directions, because the notification shade can change it anyway.")
    }

    private fun screenWindDown(s: Settings) {
        val now = Clock.now()
        val wdc = card()
        wdc.add(optionRow(s, Options.WD_MIN))
        wdc.add(optionRow(s, Options.WD_BRIGHT))
        wdc.add(optionRow(s, Options.WD_EXTRA))
        wdc.add(optionRow(s, Options.WD_MONO))
        footer("In the minutes before a scheduled downtime starts, the screen calms down: dimmer, and optionally extra dim and black and white. 0 minutes turns it off. It needs the same permissions as Screen during downtime. A longer wind-down, dimmer screen or an effect switched on applies at once; the opposite waits for the scheduled-downtime delay.")
    }

    private fun screenMedia(s: Settings) {
        val now = Clock.now()
        val media = card()
        media.add(toggleRow(s, Features.PAUSE_MEDIA, "One pause when a block screen covers an app, or when downtime begins."))
        media.add(toggleRow(s, Features.MEDIA_ENFORCE, "Pauses a blocked app again whenever it plays, even from the notification bar. Needs Notification access."))
        footer("Allowed apps are left alone. Turning these two off waits for the scheduled-downtime delay. With Protection on and Notification access granted, the Notification access settings page is guarded too.")

    }

    private fun screenReview(s: Settings) {
        val now = Clock.now()
        val ai = card()
        ai.add(toggleRow(s, Features.AI))
        ai.add(valueRow("Last review", AppReviewer.status(this), cSecondary) { showReviewLog() })
        ai.add(delayRow(s, Groups.AI, "Delay for allowing blocked apps"))
        AppReviewer.status(this).takeIf { it.startsWith("Failed") }?.let { footer(it, cRed) }
        if (s.isOn(Features.AI) && !s.aiReady) footer("Review is on but there is no API key or local model, so every new app stays blocked until you add one.", cOrange)
                footer("Rules: " + s.aiRules)
        footer("When on, an app you install after turning this on is blocked until it has been checked against your rules. " +
            "Only the app's name and package name, its Android category, where it was installed from and whether it is a browser are sent, to Anthropic's API, using your own key (an Anthropic API key from console.anthropic.com, not your claude.ai login). " +
            "If the check can't be done (no internet, wrong key), the new app stays blocked. Apps you already had are left alone until a review decides.")
    }

    private fun screenBlockedAi(s: Settings) {
        val now = Clock.now()
        if (present(s.aiBlocked).isEmpty()) footer("Nothing has been blocked by the review yet.") else {
            chipCard(present(s.aiBlocked).map { (appLabel(it) ?: it) to it }.sortedBy { it.first.lowercase() }.map { (name, pkg) ->
                Triple(name, cLabel, {
                    confirm("Approve $name yourself?", (AppReviewer.reason(this, pkg)?.let { "$it\n\n" } ?: "") + "Approving waits for the delay set for allowing blocked apps.", "Approve") {
                        go(Change.aiAllow(pkg))
                    }
                })
            })
            footer("Tap an app to approve it yourself. That waits for its delay.")
        }
    }

    private fun screenBlockedYou(s: Settings) {
        val now = Clock.now()
        appChips(s.userBlocked, "Block an app",
            { pkg, name ->
                val wait = pendingFor(s, Change.USER_UNBLOCK, pkg)
                if (wait != null) keep(wait)
                else confirm("Unblock $name?", "Unblocking waits for the review delay. The review can't unblock it.", "Unblock") { go(Change.userUnblock(pkg)) }
            },
            { pickUserBlockApp(s) }, keepMissing = true,
            note = { pkg -> pendingFor(s, Change.USER_UNBLOCK, pkg)?.let { "unblocking ${dueText(s, it)}, tap to keep" } })
        footer("Apps you block yourself. The review never changes these, and blocking is instant. Unblocking waits for the review delay. An app stays on this list after it is uninstalled, so installing it again does not unblock it.")
    }

    private fun screenOkAi(s: Settings) {
        val now = Clock.now()
        if (s.aiOk.isEmpty()) footer("Nothing yet.") else {
            chipCard(s.aiOk.map { (appLabel(it) ?: it) to it }.sortedBy { it.first.lowercase() }.map { (name, pkg) ->
                Triple(name, cLabel, {
                    confirm("Block $name?", (AppReviewer.reason(this, pkg)?.let { "The review said: $it\n\n" } ?: "") + "Blocking applies at once and stays under Blocked by you, so a new review can't undo it.", "Block") {
                        go(Change.userBlock(pkg))
                    }
                })
            })
            footer("Tap an app to overrule the review and block it. That is instant.")
        }
    }

    private fun screenOkYou(s: Settings) {
        val now = Clock.now()
        appChips(s.aiManual, "Add an app",
            { pkg, name -> confirm("Take back your approval of $name?", "It will be checked by the review again if it is new.", "Take back") { go(Change.aiDisallow(pkg)) } },
            { pickAiApp(s) })
        footer("The review can never block or change these. Adding an app waits for the review delay; taking one back is instant.")

    }

    private fun screenBackup(s: Settings) {
        val now = Clock.now()
        header("Settings")
        val bk = card()
        bk.add(actionRow("Export settings to a file") {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE, "focus-filter-settings.json"), REQ_EXPORT)
        })
        bk.add(actionRow("Import settings from a file") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT)
        })
        bk.add(actionRow("Import focus-rules.json") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_RULES_IN)
        })
        bk.add(valueRow("focus-rules gist link", if (SharedRulesSync.url(this).isEmpty()) "Not set" else "Set · tap to change or refresh", cBlue) { askRulesGist() })
        bk.add(actionRow("Export focus-rules.json") {
            AlertDialog.Builder(this, dialogTheme).setTitle("Export focus-rules.json")
                .setMessage("Merge into an existing focus-rules.json (keeps the extension's and the Mac app's entries), or write a new file?")
                .setPositiveButton("Merge into a file…") { _, _ -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_RULES_MERGE) }
                .setNeutralButton("New file") { _, _ ->
                    val (out, msg) = SharedRules.export(Store.get(this), null, java.time.Instant.now().toString(), rulesGeneratedBy())
                    if (out == null) toast(msg) else { pendingRulesExport = out; startRulesSave() }
                }
                .setNegativeButton("Cancel", null).display()
        })
    }

    private fun screenAdvanced(s: Settings) {
        val now = Clock.now()
        header("Screen capture")
        val adv = card()
        for (secs in listOf(8, 20, 40)) {
            adv.add(actionRow("Capture next screen (${secs}s)") {
                val g = GuardService.instance
                if (g == null) toast("Accessibility service isn't running") else {
                    g.captureScreenIn(secs * 1000L)
                    toast("Open the app and the screen you want within $secs seconds…")
                    startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            })
        }
        adv.add(actionRow("Share last capture") {
            val d = Store.lastDump(this)
            if (d == null) toast("No capture yet") else
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, d), "Share capture"))
        })
        adv.add(actionRow("Copy last capture") {
            val d = Store.lastDump(this)
            if (d == null) toast("No capture yet") else {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("capture", d))
                toast("Copied")
            }
        })
        footer("Records the layout of the screen you open in the next 8 seconds, so the Instagram and Snapchat rules can be tuned. It contains on-screen text, so check it before sharing.")

        val rs = card()
        val older = Features.blocks.filter { s.isOn(it) }
        if (older.isNotEmpty() || s.blockSchedules.isNotEmpty() || s.limits.isNotEmpty()) {
            rs.add(valueRow("Older switches still on", "${older.size + s.blockSchedules.size + s.limits.size}", cOrange) {
                val lines = RuleText.fromSettings(s).filter { it.startsWith("hide ") || it.startsWith("block ") || it.startsWith("limit ") } + s.blockSchedules.map { "schedule: $it" } + s.limits.map { (k, m) -> "limit ${limitName(k)} $m min a day" }
                showText("Older switches still on", lines.joinToString("\n") + "\n\nThe Instagram, Snapchat and blocking-schedule screens are gone, so write what you want as commands. These older settings still apply until you turn them off.")
            })
            rs.add(actionRow("Turn the older switches off (waits for their delays)") {
                older.forEach { Store.request(this, Change.toggle(it, false)) }
                s.blockSchedules.forEach { Store.request(this, Change.removeBlockSchedule(it)) }
                s.limits.keys.forEach { Store.request(this, Change.limit(it, 0)) }
                render()
            })
        }
    }

    /** Every app with a launcher icon, searchable by name, package or the AI's category; picking one hands back its package name. */
    private fun searchApps(title: String, onPick: (String) -> Unit) {
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val tags = AppReviewer.mergedTags(this)
        val rows: List<Pair<String, String>> = packageManager.queryIntentActivities(launch, 0)
            .map { it.activityInfo.packageName }.distinct()
            .map { it to (appLabel(it) ?: it) }.sortedBy { it.second.lowercase() }
        var shown: List<Pair<String, String>> = rows
        val search = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            hint = "Search by name, package or category"
            isSingleLine = true
            setPadding(dp(22), dp(10), dp(22), dp(10))
        }
        val adapter = object : android.widget.ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_list_item_1, ArrayList<String>()) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(cLabel); v.textSize = 15f
                return v
            }
        }
        fun refresh() {
            val q = search.text.toString().trim().lowercase()
            shown = rows.filter { (pkg, name) -> q.isEmpty() || name.lowercase().contains(q) || pkg.lowercase().contains(q) || tags[pkg].orEmpty().any { it.lowercase().contains(q) } }
            adapter.clear()
            adapter.addAll(shown.map { (pkg, name) -> name + "\n" + pkg + (tags[pkg]?.takeIf { it.isNotEmpty() }?.let { "   · " + it.joinToString(", ") } ?: "") })
            adapter.notifyDataSetChanged()
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { refresh() }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
        val list = android.widget.ListView(this)
        list.adapter = adapter
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(search)
            addView(list, LinearLayout.LayoutParams(match, dp(380)))
        }
        val dlg = AlertDialog.Builder(this, dialogTheme).setTitle(title).setView(box).setNegativeButton("Close", null).create()
        list.setOnItemClickListener { _, _, pos, _ ->
            shown.getOrNull(pos)?.let { dlg.dismiss(); onPick(it.first) }
        }
        refresh()
        dlg.display()
    }

    /** What is known about one app, with a way to copy its package name or block it with one command. */
    private fun appDetails(pkg: String) {
        val s = Store.get(this)
        val tags = AppReviewer.mergedTags(this)[pkg].orEmpty()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(8), dp(22), dp(8)) }
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            appIconFor(pkg, 48)?.let { ic -> addView(android.widget.ImageView(this@MainActivity).apply { setImageDrawable(ic) }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(14) }) }
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(appLabel(pkg) ?: pkg, 18f, cLabel, true))
                addView(label(pkg, 12f, cSecondary))
            })
        })
        val used = screenTimeToday()[pkg]
        col.addView(label("Screen time today: " + (if (used != null) fmtMs(used) else if (LockState.usageGranted(this)) "none" else "turn on usage access to see this"), 14f, cLabel).apply { setPadding(0, dp(14), 0, 0) })
        col.addView(label("Categories: " + (if (tags.isEmpty()) "none known (press Check my apps now)" else tags.joinToString(", ")), 14f, cSecondary).apply { setPadding(0, dp(6), 0, 0) })
        val mine = RuleText.parseAll(s.rules).filter { li -> (li.parsed as? RuleText.Parsed.RuleLine)?.rule?.targets?.any { it.pkg == pkg } == true }.map { it.line }
        col.addView(label("RULES THAT NAME IT", 11f, cSecondary, true).apply { setPadding(0, dp(16), 0, dp(2)); letterSpacing = 0.08f })
        col.addView(label(if (mine.isEmpty()) "None" else mine.joinToString("\n"), 13f, if (mine.isEmpty()) cSecondary else cLabel).apply { if (mine.isNotEmpty()) typeface = Typeface.MONOSPACE })
        col.addView(label("RIGHT NOW", 11f, cSecondary, true).apply { setPadding(0, dp(16), 0, dp(2)); letterSpacing = 0.08f })
        col.addView(label(diagnose(pkg), 14f, cLabel))
        col.addView(label("In a command: block $pkg when 22:00-07:00", 12f, cSecondary).apply { setPadding(0, dp(14), 0, 0) })
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("App")
            .setView(android.widget.ScrollView(this).apply { addView(col) })
            .setPositiveButton("Copy package name") { _, _ ->
                try {
                    (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("package", pkg))
                    toast("Copied $pkg")
                } catch (e: Exception) { toast("Couldn't copy") }
            }
            .setNeutralButton("Block it") { _, _ -> applyEdit(RuleText.Edit(listOf("block $pkg"), emptyList())) }
            .setNegativeButton("Categories…") { _, _ -> editTags(pkg) }
            .display()
    }

    /** Why an app is or isn't being blocked right now, from the same rules the service uses. */
    /** Every app with an icon, with whether it is open or blocked right now and the reason, so no block is a mystery. */
    private fun showAllVerdicts() {
        try {
            val now = Clock.now()
            val st = BlockSchedule.effective(Store.get(this), now)
            val usage = UsageStore.snapshot(this, now)
            val tags = AppReviewer.mergedTags(this, st)
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = packageManager.queryIntentActivities(launcher, 0)
                .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
                .filter { it.first != packageName }.distinctBy { it.first }.sortedBy { it.second.lowercase() }
            val blocked = ArrayList<Triple<String, String, String>>(); val open = ArrayList<Pair<String, String>>(); val never = ArrayList<Pair<String, String>>()
            for ((pkg, name) in apps) {
                val canReview = AppReviewer.isReviewable(this, pkg)
                val reviewable = st.isOn(Features.AI) && canReview
                val v = Policy.forPackage(pkg, st, now, false, reviewable = reviewable,
                    firstInstall = if (reviewable) AppReviewer.firstInstall(this, pkg) else 0L,
                    usage = usage, tags = tags, blockable = pkg in st.userBlocked && canReview)
                if (!canReview && v != Verdict.Allow) { never.add(pkg to name); continue }
                val why = when (v) {
                    is Verdict.Allow -> null
                    is Verdict.AiBlock -> if (v.pending) "being checked by App review" else if (pkg in st.userBlocked) "you blocked it" else "App review: " + (AppReviewer.reason(this, pkg) ?: "it didn't fit your rules")
                    is Verdict.RuleBlock -> "command: " + v.why + (if (v.aiCheck) " (AI category)" else "")
                    is Verdict.Downtime -> "downtime" + (v.until?.let { " until " + SleepSchedule.formatClock(it, now) } ?: "")
                    is Verdict.Scheduled -> "blocking schedule" + (v.until?.let { " until " + SleepSchedule.formatClock(it, now) } ?: "")
                    is Verdict.BlockApp -> "the whole-app block switch"
                    is Verdict.LimitReached -> "daily limit of ${v.minutes} min used"
                    is Verdict.Intent -> if (IntentSessions.active(this, pkg)) null else "asks what you are here for (intent command)"
                    else -> v.toString()
                }
                if (why == null) open.add(pkg to name) else blocked.add(Triple(pkg, name, why.replaceFirstChar { it.uppercase() }))
            }
            val p = page("Every app")
            if (!Watchdog.isServiceEnabled(this)) p.body.pageText("The accessibility service is off, so nothing is being blocked.", cRed)
            val downtime = SleepSchedule.status(st.schedules, now).active
            val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            fun render(q: String) {
                list.removeAllViews()
                fun match(n: String, pkg: String) = q.isBlank() || n.contains(q.trim(), true) || pkg.contains(q.trim(), true)
                fun group(title: String, rows: List<Triple<String, String, String?>>, trailing: String, color: Int) {
                    if (rows.isEmpty()) return
                    list.pageHeading("$title · ${rows.size}")
                    val c = list.pageCard()
                    rows.forEach { (pkg, name, why) -> c.add(appRow(pkg, name, why, trailing, color) { appDetails(pkg) }) }
                }
                group("Blocked now", blocked.filter { match(it.second, it.first) }, "Blocked", cRed)
                group("Open now", open.filter { match(it.second, it.first) }.map { Triple(it.first, it.second, null) }, "Open", cGreen)
                group("System apps a rule can't stop", never.filter { match(it.second, it.first) }.map { Triple(it.first, it.second, null) }, "System", cSecondary)
            }
            p.body.pageText(if (downtime) "Downtime is on. Tap an app for more." else "Tap an app for more.", cSecondary, 13f)
            p.body.addView(searchBox("Search apps") { render(it) })
            p.body.addView(list)
            render("")
        } catch (e: Throwable) { showText("Every app", "Couldn't list the apps: " + e.message) }
    }

    private fun diagnose(pkg: String): String {
        return try {
            val now = Clock.now()
            val st = BlockSchedule.effective(Store.get(this), now)
            val canReview = AppReviewer.isReviewable(this, pkg)
            val reviewable = st.isOn(Features.AI) && canReview
            val v = Policy.forPackage(pkg, st, now, false, reviewable = reviewable,
                firstInstall = if (reviewable) AppReviewer.firstInstall(this, pkg) else 0L,
                usage = UsageStore.snapshot(this, now),
                tags = AppReviewer.mergedTags(this, st),
                blockable = pkg in st.userBlocked && canReview)
            val lines = ArrayList<String>()
            lines.add("Right now: " + when (v) {
                is Verdict.Allow -> "NOT blocked"
                is Verdict.AiBlock -> "blocked (App review or by you)"
                is Verdict.RuleBlock -> "blocked by a command"
                is Verdict.Downtime -> "blocked by downtime"
                is Verdict.Scheduled -> "blocked by a blocking schedule"
                is Verdict.BlockApp -> "blocked (whole app)"
                is Verdict.LimitReached -> "blocked (time limit reached)"
                is Verdict.Intent -> if (IntentSessions.active(this, pkg)) "open: an intent session is running" else "asks what you are here for (intent command)"
                else -> v.toString()
            })
            lines.add("Can Focus Filter block it: " + (if (canReview) "yes" else "no (system, essential or no launcher icon)"))
            lines.add("App review switch: " + (if (st.isOn(Features.AI)) "on" else "off, so review blocks aren't enforced"))
            lines.add("On your blocked list: " + (if (pkg in st.userBlocked) "yes" else "no") + " · review blocked: " + (if (pkg in st.aiBlocked) "yes" else "no") + " · approved: " + (if (pkg in st.aiOk || pkg in st.aiManual) "yes" else "no"))
            val last = CrashLog.noteOf(this, "svc-ok")
            lines.add("Service last checked: " + (last?.removeSuffix(" checking") ?: "never (is the accessibility service on?)"))
            lines.joinToString("\n")
        } catch (e: Throwable) { "Couldn't work out why: " + e.message }
    }

    /** Correct the AI's categories for one app. Changes go through the delay for AI settings, like any loosening. */
    private fun editTags(pkg: String) {
        val s = Store.get(this)
        val current = AppReviewer.mergedTags(this, s)[pkg].orEmpty()
        val et = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            hint = "Add a category, e.g. games"
            setPadding(dp(24), dp(14), dp(24), dp(14))
        }
        val b = AlertDialog.Builder(this, dialogTheme)
            .setTitle((appLabel(pkg) ?: pkg) + ": categories")
            .setMessage(if (current.isEmpty()) "No categories yet." else "Now: " + current.joinToString(", ") + "\n\nChanges wait for the AI delay, so a wrong tag can't be wiped quickly to dodge a rule.")
            .setView(et)
            .setPositiveButton("Add") { _, _ ->
                val c = et.text.toString().trim().lowercase()
                if (c.isEmpty()) return@setPositiveButton
                // Putting back a tag you had taken off just removes that correction.
                val undo = Tags.remove(pkg, c)
                go(if (undo in s.tags) Change.removeTag(undo) else Change.addTag(Tags.add(pkg, c)))
                render()
            }
            .setNegativeButton("Close", null)
        if (current.isNotEmpty()) b.setNeutralButton("Remove one…") { _, _ ->
            AlertDialog.Builder(this, dialogTheme).setTitle("Remove which?")
                .setItems(current.toTypedArray()) { _, i ->
                    val c = current[i]
                    val mine = Tags.add(pkg, c)
                    go(if (mine in s.tags) Change.removeTag(mine) else Change.addTag(Tags.remove(pkg, c)))
                    render()
                }.setNegativeButton("Cancel", null).display()
        }
        b.display()
    }

    // ---------------------------------------------------------------- full-screen pages (long reading, lists, the editor)
    private class Page(val dialog: android.app.Dialog, val body: LinearLayout, val close: () -> Unit)

    /**
     * A page that slides up over the app, with a title bar. [body] scrolls unless [scrolls] is off (the editor fills
     * the screen itself). [onBack] replaces closing, so unsaved text can be asked about first.
     */
    private fun page(title: String, left: String = "Done", right: String? = null, onRight: (() -> Unit)? = null, scrolls: Boolean = true, onBack: (() -> Unit)? = null): Page {
        // A full-screen theme, not the pop-up one, so the page reaches the edges and moves with the keyboard.
        val dlg = android.app.Dialog(this, if (dark) android.R.style.Theme_DeviceDefault_NoActionBar else android.R.style.Theme_DeviceDefault_Light_NoActionBar)
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(cBg) }
        outer.setOnApplyWindowInsetsListener { v, ins ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, b.bottom)
            } else @Suppress("DEPRECATION") v.setPadding(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom)
            ins
        }
        var closing = false
        fun close() {
            if (closing) return
            closing = true
            outer.animate().translationY(dp(56).toFloat()).alpha(0f).setDuration(160).withEndAction { try { dlg.dismiss() } catch (e: Throwable) { } }.start()
        }
        val back: () -> Unit = onBack ?: { close() }
        fun barButton(text: String, strong: Boolean, end: Boolean, run: () -> Unit) = label(text, 16f, cBlue, strong).apply {
            minWidth = dp(76); minHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL or (if (end) Gravity.END else Gravity.START)
            setPadding(dp(16), 0, dp(16), 0)
            isClickable = true; setOnClickListener { run() }
        }
        outer.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            addView(barButton(left, false, false, back))
            addView(label(title, 17f, cLabel, true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, wrap, 1f))
            addView(if (right != null) barButton(right, true, true) { onRight?.invoke() } else View(this@MainActivity).apply { minimumWidth = dp(76) })
        })
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (scrolls) {
            body.setPadding(0, 0, 0, dp(28))
            outer.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(match, 0, 1f))
        } else outer.addView(body, LinearLayout.LayoutParams(match, 0, 1f))
        dlg.setContentView(outer)
        dlg.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply { setColor(cBg) })
            decorView.setPadding(0, 0, 0, 0)
            setLayout(match, match)
            if (Build.VERSION.SDK_INT >= 30) setDecorFitsSystemWindows(false)
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        if (Build.VERSION.SDK_INT >= 33) dlg.onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
        dlg.setOnKeyListener { _, key, ev -> if (key == android.view.KeyEvent.KEYCODE_BACK) { if (ev.action == android.view.KeyEvent.ACTION_UP) back(); true } else false }
        outer.alpha = 0f
        outer.translationY = dp(56).toFloat()
        dlg.show()
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            dlg.window?.insetsController?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
        }
        outer.animate().translationY(0f).alpha(1f).setDuration(220).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        return Page(dlg, body) { close() }
    }

    private fun LinearLayout.pageHeading(text: String) =
        addView(label(text, 13f, cSecondary, true).apply { setPadding(dp(22), dp(16), dp(22), dp(4)) })

    private fun LinearLayout.pageCard(): LinearLayout {
        val c = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; background = fill(cCard, 16); clipToOutline = true }
        addView(c, LinearLayout.LayoutParams(match, wrap).apply { setMargins(dp(16), dp(4), dp(16), dp(4)) })
        return c
    }

    private fun LinearLayout.pageText(text: String, color: Int = cLabel, size: Float = 15f) =
        pageCard().addView(label(text, size, color).apply { setPadding(dp(16), dp(14), dp(16), dp(14)); setLineSpacing(dp(3).toFloat(), 1f); setTextIsSelectable(true) })

    /** An app's icon, its name, a line or two under it, and something short on the right. */
    private fun appRow(pkg: String?, title: String, sub: String?, trailing: String? = null, trailingColor: Int = cSecondary, onClick: (() -> Unit)? = null): LinearLayout =
        rowShell(onClick).apply {
            val icon = pkg?.let { appIconFor(it, 32) }
            addView(android.widget.ImageView(this@MainActivity).apply { if (icon != null) setImageDrawable(icon) }, LinearLayout.LayoutParams(dp(32), dp(32)).apply { rightMargin = dp(12) })
            addView(grow(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(title, 15f, cLabel, true))
                if (!sub.isNullOrBlank()) addView(label(sub, 13f, cSecondary).apply { setPadding(0, dp(2), 0, 0) })
            }))
            if (trailing != null) addView(label(trailing, 13f, trailingColor, true).apply { setPadding(dp(10), 0, 0, 0) })
        }

    private fun searchBox(hintText: String, onChange: (String) -> Unit): View {
        val et = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            hint = hintText
            textSize = 16f * textScale
            isSingleLine = true
            background = fill(cCard, 14)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        et.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) { onChange(e?.toString().orEmpty()) }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
        return LinearLayout(this).apply { setPadding(dp(16), dp(4), dp(16), dp(6)); addView(et, LinearLayout.LayoutParams(match, wrap)) }
    }

    private fun showText(title: String, text: String) {
        val p = page(title)
        for (para in text.split("\n\n")) if (para.isNotBlank()) p.body.pageText(para.trim('\n'))
    }

    /** The manual: sections that open and close, a search box, and examples you can copy with a tap. */
    private fun showManual() {
        val p = page("Manual")
        val sections = ManualPages.parse(RuleManual.text)
        val open = HashSet<String>().apply { add(sections.first().title) }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var query = ""
        fun copy(text: String) {
            try {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("command", text))
                toast("Copied")
            } catch (e: Exception) { toast("Couldn't copy") }
        }
        fun codeBox(text: String): View = label(text, 13f, cLabel).apply {
            typeface = Typeface.MONOSPACE
            background = fill(cFill, 10)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            isClickable = true; setOnClickListener { copy(text) }
            layoutParams = LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(6) }
        }
        fun entry(e: ManualPages.Entry): View = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(11), dp(16), dp(11))
            when (e.kind) {
                "term" -> {
                    addView(label(e.head, 14f, cBlue, true).apply { typeface = Typeface.MONOSPACE })
                    addView(label(e.body, 14f, cLabel).apply { setPadding(0, dp(3), 0, 0) })
                }
                "example" -> {
                    addView(label(e.head, 14f, cLabel, true))
                    addView(codeBox(e.body))
                    if (e.note.isNotEmpty()) addView(label(e.note, 12f, cSecondary).apply { setPadding(0, dp(5), 0, 0) })
                }
                "code" -> addView(codeBox(e.body))
                else -> addView(label(e.body, 14f, cLabel))
            }
        }
        fun render() {
            list.removeAllViews()
            val shown = ManualPages.search(sections, query)
            if (shown.isEmpty()) list.addView(label("Nothing found for “$query”", 15f, cSecondary).apply { gravity = Gravity.CENTER; setPadding(dp(22), dp(36), dp(22), dp(12)) })
            for (sec in shown) {
                val expanded = query.isNotBlank() || sec.title in open
                val c = list.pageCard()
                c.addView(rowShell { if (!open.remove(sec.title)) open.add(sec.title); render() }.apply {
                    addView(grow(label(sec.title, 16f, cLabel, true)))
                    addView(label(if (expanded) "▾" else "▸", 16f, cSecondary))
                })
                if (expanded) sec.entries.forEach { c.add(entry(it)) }
            }
        }
        p.body.addView(searchBox("Search the manual") { query = it; render() })
        p.body.addView(label("Tap an example to copy it.", 13f, cSecondary).apply { setPadding(dp(22), dp(2), dp(22), dp(4)) })
        p.body.addView(list)
        render()
    }

    /** The Accessibility disclosure, laid out in parts. The words are the ones in [ACCESSIBILITY_TEXT]. */
    private fun accessibilityCards() {
        fun words(t: String) = label(t, 15f).apply { setPadding(dp(16), dp(14), dp(16), dp(14)); setLineSpacing(dp(3).toFloat(), 1f) }
        val parts = ACCESSIBILITY_TEXT.split("\n\n")
        card().add(words(parts.first()))
        for (part in parts.drop(1)) {
            val lines = part.split("\n")
            if (lines.first().startsWith("It uses this")) {
                header(lines.first().removeSuffix(":"))
                val c = card()
                lines.drop(1).forEach { l ->
                    c.add(rowShell().apply {
                        addView(label("•", 18f, cBlue, true).apply { setPadding(0, 0, dp(12), 0) })
                        addView(grow(label(l.removePrefix("•").trim().replaceFirstChar { it.uppercase() }, 14f)))
                    })
                }
            } else {
                when {
                    part.startsWith("What the Accessibility") -> header("Your privacy")
                    part.startsWith("When it finds") -> header("What happens")
                    part.startsWith("The service stays") -> header("Off until you turn it on")
                }
                card().add(words(part))
            }
        }
    }
    private fun applyEdit(whole: RuleText.Edit) {
        val (edit, pauses) = RuleText.splitPauses(whole)
        val cur = Store.get(this)
        // A line replaced by the same rule with a longer (or equal) delay is tightening: it isn't held back or asked about.
        val removes = edit.removes.filter { !Engine.coveredByStricterDelay(cur, it, edit.adds) }
        gated(edit.adds.map { Change.addRule(it) } + removes.map { Change.removeRule(it) } + pauses.map { Change.pauseRule(it) }) { applyEditNow(edit, pauses) }
    }

    private fun applyEditNow(edit: RuleText.Edit, pauses: List<String> = emptyList()) {
        var applied = 0; var queued = 0; val refused = ArrayList<String>()
        fun note(o: Outcome, l: String) {
            when (o) {
                is Outcome.Applied -> applied++
                is Outcome.Queued -> queued++
                is Outcome.Unchanged -> {}
                is Outcome.Rejected -> refused.add(l.take(40) + ": " + o.message)
            }
        }
        for (l in edit.adds) note(Store.request(this, Change.addRule(l)), l)
        for (l in edit.removes) note(Store.request(this, Change.removeRule(l)), l)
        for (l in pauses) note(Store.request(this, Change.pauseRule(l)), l)
        toast(listOfNotNull(
            if (applied > 0) "$applied applied" else null,
            if (queued > 0) "$queued waiting for the delay" else null,
            if (refused.isNotEmpty()) "refused: " + refused.joinToString("; ").take(200) else null
        ).joinToString(". ").ifEmpty { "No changes" })
        if (RuleEffects.categories(Store.get(this).rules).isNotEmpty()) AppReviewer.tagAsync(this)
        render()
    }

    /** One command per line, like the rules box in the Firefox extension. Saving compares with the current lines: new lines are added, missing ones removed, each through the delay engine. */
    private fun editRules(s: Settings) {
        val et = CodeEdit(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            background = null
            gutter = dp(26); numberColor = cDisabled
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            hint = "block \"games\" when sat 15:00-16:00"
            setText(RuleText.collapse(s.rules).joinToString("\n"))
            minLines = 8
            gravity = Gravity.TOP or Gravity.START
            typeface = Typeface.MONOSPACE
            textSize = 14f
            setPadding(dp(36), dp(14), dp(14), dp(14))
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        val problems = label("", 13f, cRed).apply { setPadding(dp(14), dp(10), dp(14), dp(10)); background = fill(tint(cRed), 12); visibility = View.GONE }
        fun highlight() {
            val e = et.text ?: return
            for (sp in e.getSpans(0, e.length, android.text.style.ForegroundColorSpan::class.java)) e.removeSpan(sp)
            for (sp in e.getSpans(0, e.length, android.text.style.BackgroundColorSpan::class.java)) e.removeSpan(sp)
            val full = e.toString()
            val errLines = RuleHighlight.errors(full)
            var off = 0
            for ((i, ln) in full.split("\n").withIndex()) {
                for (sp in RuleHighlight.spans(ln)) {
                    val c = when (sp.kind) {
                        RuleHighlight.Kind.BLOCK -> cRed
                        RuleHighlight.Kind.ALLOW -> cGreen
                        RuleHighlight.Kind.ACTION -> cBlue
                        RuleHighlight.Kind.KEYWORD -> cOrange
                        RuleHighlight.Kind.STRING -> cGreen
                        RuleHighlight.Kind.NUMBER -> cBlue
                        RuleHighlight.Kind.COMMENT -> cSecondary
                    }
                    e.setSpan(android.text.style.ForegroundColorSpan(c), off + sp.start, off + sp.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (errLines.containsKey(i) && ln.isNotEmpty())
                    e.setSpan(android.text.style.BackgroundColorSpan((cRed and 0x00FFFFFF) or 0x33000000), off, off + ln.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                off += ln.length + 1
            }
        }
        fun refresh() {
            highlight()
            val full = et.text.toString()
            val grp = RuleText.expand(full.lines())
            val lineErrs = RuleHighlight.errors(full).map { (i, m) -> "• Line ${i + 1}: $m" }
            val groupErrs = RuleText.parseAll(RuleText.linesOf(grp.lines.joinToString("\n"))).filter { it.parsed is RuleText.Parsed.Error && it.line.contains("# [") }
                .map { "• " + it.line.take(48) + " — " + (it.parsed as RuleText.Parsed.Error).message }
            problems.text = (grp.errors.map { "• $it" } + lineErrs + groupErrs).take(3).joinToString("\n")
            problems.visibility = if (problems.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { refresh() }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
        refresh()
        val find = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            hint = "Find in commands"
            isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(22), dp(10), dp(8), dp(10))
        }
        val found = label("", 12f, cSecondary).apply { setPadding(dp(22), 0, dp(22), dp(4)) }
        fun matchCount(): Int {
            val q = find.text.toString()
            return if (q.isEmpty()) 0 else Regex(Regex.escape(q), RegexOption.IGNORE_CASE).findAll(et.text.toString()).count()
        }
        fun findNext() {
            val q = find.text.toString()
            if (q.isEmpty()) { found.text = ""; return }
            val text = et.text.toString()
            var i = text.indexOf(q, et.selectionEnd.coerceAtLeast(0), ignoreCase = true)
            if (i < 0) i = text.indexOf(q, 0, ignoreCase = true)
            val n = matchCount()
            found.text = if (i < 0) "No match" else "$n match" + (if (n == 1) "" else "es")
            if (i >= 0) { et.requestFocus(); et.setSelection(i, i + q.length) }
        }
        find.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { val n = matchCount(); found.text = if (find.text.isNullOrEmpty()) "" else if (n == 0) "No match" else "$n match" + (if (n == 1) "" else "es") }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
        find.setOnEditorActionListener { _, _, _ -> findNext(); true }
        fun chip(text: String, onClick: () -> Unit): View = label(text, 14f, cBlue, true).apply {
            background = fill(cFill, 9)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(wrap, wrap).apply { rightMargin = dp(8) }
        }
        val findRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(find, LinearLayout.LayoutParams(0, wrap, 1f))
            addView(chip("Next") { findNext() })
        }
        val toolRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun insertText(snippet: String, ownLine: Boolean) {
            val e = et.text ?: return
            val full = e.toString()
            val pos = et.selectionStart.coerceIn(0, full.length)
            val lineStart = full.lastIndexOf('\n', (pos - 1).coerceAtLeast(0)).let { if (pos == 0) 0 else it + 1 }
            if (ownLine) {
                val blankSoFar = full.substring(lineStart, pos).isBlank()
                if (blankSoFar) { e.insert(pos, snippet); et.setSelection(pos + snippet.length) }
                else {
                    val lineEnd = full.indexOf('\n', pos).let { if (it < 0) full.length else it }
                    e.insert(lineEnd, "\n" + snippet); et.setSelection(lineEnd + 1 + snippet.length)
                }
            } else {
                val lead = if (pos > 0 && !full[pos - 1].isWhitespace()) " " else ""
                e.insert(pos, lead + snippet); et.setSelection(pos + lead.length + snippet.length)
            }
            et.requestFocus()
        }
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(18), dp(4), dp(8), dp(4))
            for (a in listOf("block", "allow", "limit", "check", "intent", "session", "pause", "mute", "open", "lock", "protect", "keepalive", "downtime", "define")) addView(chip(a) { insertText("$a ", true) })
            for (c in listOf("when ", "wifi \"Name\"", "near 51.5,-0.12 200m", "focus", "charging", "driving", "calendar", "bluetooth \"Car\"", "start 09:00 weekdays", "break 5m", "delay 1h", "trial 7d", "priority 5", "strikes  over 5", "per week")) addView(chip(c.trim()) { insertText(c, false) })
            addView(chip("group") { insertText("group name when weekdays:\n    ", true) })
        }
        val chipScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipRow) }
        val installed = launcherApps()
        val suggestRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(18), dp(2), dp(8), dp(2)) }
        val suggestScroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(suggestRow); visibility = View.GONE }
        fun updateSuggestions() {
            suggestRow.removeAllViews()
            val pos = et.selectionStart
            if (pos < 0 || et.selectionEnd != pos) { suggestScroll.visibility = View.GONE; return }
            val text = et.text.toString()
            val line = text.substring(text.lastIndexOf('\n', pos - 1) + 1, pos).trimStart()
            val cands = ArrayList<Pair<String, String>>()
            if (!line.startsWith("#")) {
                val tokens = line.split(" ")
                val last = tokens.last().lowercase()
                val first = tokens.first().lowercase()
                if (tokens.size == 1) {
                    if (last.isNotEmpty()) RuleText.ACTIONS.filter { it.startsWith(last) && it != last }.forEach { cands.add(it to it) }
                } else if (tokens.size == 2 && last.isNotEmpty() && first in setOf("block", "allow", "unblock", "unallow", "limit", "mute", "intent", "pause", "protect", "keepalive", "check", "uncheck")) {
                    installed.filter { it.second.lowercase().contains(last) || it.first.lowercase().contains(last) }.sortedBy { it.second.lowercase() }.take(8).forEach { cands.add(it.second to it.first) }
                } else if (tokens.size == 2 && first == "require" && last.isNotEmpty()) {
                    listOf("extension", "browser").filter { it.startsWith(last) && it != last }.forEach { cands.add(it to it) }
                } else if (tokens.size >= 3 && last.isNotEmpty()) {
                    listOf("when", "delay", "except").filter { it.startsWith(last) && it != last }.forEach { cands.add(it to it) }
                }
                for ((label, ins) in cands) suggestRow.addView(chip(label) {
                    val e = et.text ?: return@chip
                    val at = et.selectionStart.coerceIn(0, e.length)
                    e.replace((at - tokens.last().length).coerceAtLeast(0), at, "$ins ")
                })
            }
            suggestScroll.visibility = if (cands.isEmpty()) View.GONE else View.VISIBLE
        }
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { updateSuggestions() }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
        val before = RuleText.collapse(s.rules).joinToString("\n")
        lateinit var p: Page
        fun leave() {
            if (et.text.toString() == before) p.close()
            else confirm("Discard your changes?", "Nothing has been saved.", "Discard") { p.close() }
        }
        fun save() {
            val grp = RuleText.expand(et.text.toString().lines())
            val stampNow = Clock.now(this)
            val lines = RuleText.linesOf(grp.lines.joinToString("\n")).map { RuleText.stampTrial(it, stampNow) }.distinct()
            val errs = RuleText.parseAll(lines).filter { it.parsed is RuleText.Parsed.Error }
            if (grp.errors.isNotEmpty()) { toast(grp.errors.first()); return }
            if (errs.isNotEmpty()) { toast("Fix the marked line" + (if (errs.size == 1) "" else "s") + " first"); return }
            val edit = RuleText.diff(Store.get(this).rules, lines)
            if (edit.adds.isEmpty() && edit.removes.isEmpty()) { p.close(); toast("No changes"); return }
            val risks = RuleText.risks(edit.adds, lines) + RuleText.conflicts(lines, Store.get(this).schedules.isNotEmpty()).filter { n -> n.line in edit.adds }.map { it.line + ": " + it.text }
            fun commit() {
                if (risks.isEmpty()) { p.close(); applyEdit(edit) }
                else confirm("Risky edit", risks.joinToString("\n\n") + "\n\nSave anyway?", "Save anyway") { p.close(); applyEdit(edit) }
            }
            val newCats = AppReviewer.categoriesToAsk(this, RuleEffects.categories(edit.adds))
            if (newCats.isNotEmpty() && Store.get(this).aiReady) previewThen(newCats) { commit() } else commit()
        }
        p = page("Commands", left = "Cancel", right = "Save", onRight = { save() }, scrolls = false, onBack = { leave() })
        val editorCard = LinearLayout(this).apply {
            background = fill(cCard, 16); clipToOutline = true
            addView(et, LinearLayout.LayoutParams(match, match))
        }
        p.body.addView(editorCard, LinearLayout.LayoutParams(match, 0, 1f).apply { setMargins(dp(12), dp(2), dp(12), dp(6)) })
        p.body.addView(problems, LinearLayout.LayoutParams(match, wrap).apply { setMargins(dp(12), 0, dp(12), dp(6)) })
        findRow.visibility = View.GONE
        found.visibility = View.GONE
        fun tool(text: String, run: () -> Unit) = label(text, 14f, cBlue, true).apply {
            gravity = Gravity.CENTER; minHeight = dp(44)
            isClickable = true; setOnClickListener { run() }
            layoutParams = LinearLayout.LayoutParams(0, wrap, 1f)
        }
        toolRow.removeAllViews()
        toolRow.setPadding(dp(8), 0, dp(8), dp(2))
        toolRow.addView(tool("＋ App") { searchApps("Insert an app") { pkg -> et.text.insert(et.selectionStart.coerceAtLeast(0), pkg); et.requestFocus() } })
        toolRow.addView(tool("Examples") {
            val ex = RuleManual.examples
            AlertDialog.Builder(this, dialogTheme).setTitle("Insert an example")
                .setItems(ex.toTypedArray()) { _, i -> insertText(ex[i], true) }
                .setNegativeButton("Cancel", null).display()
        })
        toolRow.addView(tool("Find") {
            val show = findRow.visibility != View.VISIBLE
            findRow.visibility = if (show) View.VISIBLE else View.GONE
            found.visibility = findRow.visibility
            if (show) find.requestFocus() else et.requestFocus()
        })
        toolRow.addView(tool("Manual") { showManual() })
        p.body.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cCard)
            setPadding(0, dp(4), 0, 0)
            addView(suggestScroll); addView(findRow); addView(found); addView(chipScroll); addView(toolRow)
        })
    }

    private class Hit(val tab: String, val rules: Int?, val screen: String?, val place: String, val text: String)

    /** Builds every screen once and reads its text, so search covers what is really there. */
    private fun searchIndex(): List<Hit> {
        val s = Store.get(this)
        val out = ArrayList<Hit>()
        val keepPage = page; val keepOpen = openScreen
        val keepTab = rulesTab()
        fun take(tab: String, rules: Int?, screen: String?, place: String) {
            fun walk(v: View) {
                if (v is TextView) { if (v.text.length >= 3 && v !is EditText) out.add(Hit(tab, rules, screen, place, v.text.toString().trim())); return }
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(root)
        }
        fun build(tab: String, rules: Int?, screen: String?, place: String, draw: () -> Unit) {
            root.removeAllViews(); curBody = null
            try { draw(); take(tab, rules, screen, place) } catch (e: Throwable) { }
        }
        for ((key, name) in pages) {
            if (key == "rules") {
                build(key, 0, null, "Rules · Commands") { pageCommands(s) }
                build(key, 1, null, "Rules · Downtime") { pageDowntime(s) }
                build(key, 2, null, "Rules · Apps") { pageApps(s) }
            } else build(key, null, null, name) {
                page = key
                buildTab(s)
            }
        }
        for ((id, t) in screenTitles) {
            val tab = pages.first { it.first == t.first }.second
            build(t.first, null, id, "$tab · ${t.second}") {
                largeTitle(t.second, null)
                buildScreen(id, s)
            }
        }
        page = keepPage; openScreen = keepOpen
        uiPrefs().edit().putInt("rulesTab", keepTab).apply()
        render()
        return out
    }

    private fun showSearch() {
        val index = searchIndex()
        val dlg = android.app.Dialog(this, dialogTheme)
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val page0 = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(cBg) }
        page0.setOnApplyWindowInsetsListener { v, ins -> @Suppress("DEPRECATION") v.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom); ins }
        val et = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            hint = "Search"
            textSize = 17f * textScale
            isSingleLine = true
            background = null
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        }
        val clear = label("✕", 16f, cSecondary).apply {
            setPadding(dp(12), dp(12), dp(14), dp(12)); visibility = View.GONE; contentDescription = "Clear"
            isClickable = true; setOnClickListener { et.setText("") }
        }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(6), dp(8))
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = fill(cCard, 14)
                setPadding(dp(12), 0, 0, 0)
                addView(android.widget.ImageView(this@MainActivity).apply { setImageResource(R.drawable.ic_r_search); setColorFilter(cSecondary) }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(8) })
                addView(et, LinearLayout.LayoutParams(0, dp(48), 1f))
                addView(clear)
            }, LinearLayout.LayoutParams(0, wrap, 1f))
            addView(label("Cancel", 16f, cBlue).apply { setPadding(dp(12), dp(12), dp(10), dp(12)); isClickable = true; setOnClickListener { dlg.dismiss() } })
        }
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(24)) }
        page0.addView(bar)
        page0.addView(ScrollView(this).apply { addView(results) }, LinearLayout.LayoutParams(match, 0, 1f))

        fun heading(t: String) = results.addView(label(t, 13f, cSecondary, true).apply { setPadding(dp(22), dp(14), dp(22), dp(4)) })
        fun box(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = fill(cCard, 16); clipToOutline = true
            results.addView(this, LinearLayout.LayoutParams(match, wrap).apply { setMargins(dp(16), dp(2), dp(16), dp(2)) })
        }
        fun entry(into: LinearLayout, text: CharSequence, run: () -> Unit) {
            into.add(rowShell { dlg.dismiss(); run() }.apply {
                addView(grow(label("", 15f, cLabel).apply { this.text = text }))
                addView(label("  ›", 20f, cDisabled))
            })
        }
        fun marked(t: String, words: List<String>): CharSequence {
            val out = android.text.SpannableString(t)
            val low = t.lowercase()
            for (w in words) {
                val at = low.indexOf(w)
                if (at >= 0 && at + w.length <= out.length) out.setSpan(android.text.style.ForegroundColorSpan(cBlue), at, at + w.length, 0)
            }
            return out
        }
        fun show(q: String) {
            results.removeAllViews()
            clear.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
            val words = q.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                heading("Go to")
                val c = box()
                for ((title, id) in listOf("Downtime schedules" to "schedule", "App review" to "review", "Delays" to "delays",
                        "Health checks" to "health", "AI model and key" to "ai", "Appearance" to "appearance", "Backup and sharing" to "backup"))
                    entry(c, title) { goTab(screenTitles.getValue(id).first); open(id) }
                return
            }
            val hits = index.filter { h -> val hay = (h.place + " " + h.text).lowercase(); words.all { it in hay } }
                .distinctBy { it.place + "|" + it.text }.take(30)
            if (hits.isEmpty()) results.addView(label("Nothing found for “$q”", 15f, cSecondary).apply { gravity = Gravity.CENTER; setPadding(dp(22), dp(40), dp(22), dp(12)) })
            for ((place, group) in hits.groupBy { it.place }) {
                heading(place)
                val c = box()
                for (h in group) entry(c, marked(h.text.lineSequence().first().take(80), words)) {
                    if (h.screen != null) { goTab(h.tab); open(h.screen) } else goTab(h.tab, h.rules)
                    scroll.postDelayed({
                        fun find(v: View): View? = if (v is TextView && v.text.toString().trim() == h.text) v
                            else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
                        find(root)?.let { scrollToView(it) }
                    }, 200)
                }
            }
        }
        et.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) { show(e?.toString().orEmpty()) }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
        show("")
        dlg.setContentView(page0)
        dlg.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply { setColor(cBg) })
            decorView.setPadding(0, 0, 0, 0)
            setLayout(match, match)
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        }
        dlg.show()
        et.requestFocus()
    }

    private fun scrollToView(v: View) {
        var y = 0
        var c: View? = v
        val top = scroll.getChildAt(0)
        while (c != null && c !== top) { y += c.top; c = c.parent as? View }
        scroll.smoothScrollTo(0, (y - dp(80)).coerceAtLeast(0))
    }

    /** Tap on a session that isn't running: start it, or (for an `only` session) change which apps it lets through. */
    private fun sessionMenu(name: String, minutes: Int, strict: Boolean, line: String) {
        val b = AlertDialog.Builder(this, dialogTheme).setTitle(name)
            .setMessage("$minutes minutes." + (if (strict) " Strict: once started it can't be ended early." else " Ending it early waits for the delay."))
            .setPositiveButton("Start") { _, _ -> go(Change.sessionStart(name)) }
            .setNegativeButton("Cancel", null)
        val words = line.trim().split(Regex("\\s+"))
        val from = words.indexOfFirst { it.equals("only", true) }
        if (from >= 0) b.setNeutralButton("Allowed apps") { _, _ ->
            // Only plain app names after `only` can be edited with taps; anything else is edited as text.
            val tail = words.drop(from + 1)
            val apps = tail.takeWhile { '.' in it }
            if (apps.size != tail.size) editRules(Store.get(this))
            else pickSessionApps(apps.toSet()) { picked ->
                if (picked.isEmpty()) toast("Keep at least one app")
                else applyEdit(RuleText.Edit(listOf((words.take(from + 1) + picked).joinToString(" ")), listOf(line)))
            }
        }
        b.display()
    }

    private fun pickSessionApps(chosen: Set<String>, done: (List<String>) -> Unit) {
        val apps = (launcherApps().filter { it.first != packageName } + chosen.map { it to (appLabel(it) ?: it) })
            .distinctBy { it.first }.sortedWith(compareBy({ it.first !in chosen }, { it.second.lowercase() }))
        val on = BooleanArray(apps.size) { apps[it].first in chosen }
        AlertDialog.Builder(this, dialogTheme).setTitle("Apps allowed during the session")
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), on) { _, i, v -> on[i] = v }
            .setPositiveButton("Done") { _, _ -> done(apps.indices.filter { on[it] }.map { apps[it].first }) }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun newSession(s: Settings) {
        val taken = RuleEffects.rulesOf(s.rules).filter { it.action == "session" }.mapNotNull { it.name }.toSet()
        val lengths = listOf(25, 45, 60, 90, 120)
        var minutes = 45
        var apps = emptyList<String>()
        val name = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary); isSingleLine = true
            hint = "Name, e.g. study"
            setText(if ("study" in taken) "" else "study")
        }
        val strict = Switch(this).apply { text = "Strict (can't be ended early)"; setTextColor(cLabel); setPadding(0, dp(12), 0, dp(12)) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(8), dp(22), 0) }
        fun draw() {
            box.removeAllViews()
            box.addView(name)
            box.addView(choiceRow("Length in minutes", lengths.map { it.toString() }, lengths.indexOf(minutes)) { minutes = lengths[it]; draw() }.apply { setPadding(0, dp(12), 0, 0) })
            box.addView(strict)
            box.addView(label(if (apps.isEmpty()) "Choose allowed apps  ›" else "Allowed: " + apps.joinToString(", ") { appLabel(it) ?: it } + "  ›", 16f, cBlue, true).apply {
                setPadding(0, dp(8), 0, dp(12)); isClickable = true
                setOnClickListener { pickSessionApps(apps.toSet()) { apps = it; draw() } }
            })
        }
        draw()
        val dlg = AlertDialog.Builder(this, dialogTheme).setTitle("New focus session").setView(box)
            .setPositiveButton("Create", null).setNegativeButton("Cancel", null).create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = name.text.toString().trim().lowercase().replace(' ', '-')
                if (!Regex("^[a-z][a-z0-9_-]*$").matches(n)) { toast("Give it a one-word name, starting with a letter"); return@setOnClickListener }
                if (n in taken) { toast("There is already a session called $n"); return@setOnClickListener }
                if (apps.isEmpty()) { toast("Choose at least one allowed app"); return@setOnClickListener }
                val line = "session $n ${minutes}m" + (if (strict.isChecked) " strict" else "") + " only " + apps.joinToString(" ")
                val bad = RuleText.parseLine(line, RuleText.buildDefs(s.rules)) as? RuleText.Parsed.Error
                if (bad != null) { toast(bad.message); return@setOnClickListener }
                dlg.dismiss()
                applyEdit(RuleText.Edit(listOf(line), emptyList()))
            }
        }
        dlg.display()
    }

    private fun startSessionDialog(name: String, minutes: Int, strict: Boolean) {
        confirm("Start \"$name\"?", "$minutes minutes." + (if (strict) " It is strict: once started it can't be ended early." else " Ending it early waits for the delay."), "Start") { go(Change.sessionStart(name)) }
    }

    /** Things that live only on the phone or only in the accounts about to be removed. Ticks are remembered; the app can't check any of them. */
    private val backupItems = listOf(
        "Google Fit or Health: turn on syncing to Health Connect, and export with Google Takeout",
        "WhatsApp and other chat apps: make a chat backup (and check it finished)",
        "Photos and files that are only on this phone",
        "Authenticator apps and codes: move them or save the backup codes",
        "Anything else saved only on the phone (notes, game progress, offline maps)"
    )
    private fun backupTicks(): Set<String> = getSharedPreferences("ui", Context.MODE_PRIVATE).getStringSet("backupTicks", emptySet()) ?: emptySet()
    private fun backupDone(): Boolean = backupTicks().size >= backupItems.size

    /** An interactive list: tick each thing once it is saved somewhere safe. Removing an account deletes what was kept only on the phone. */
    private fun showBackupCheck(then: (() -> Unit)? = null) {
        val ticked = BooleanArray(backupItems.size) { backupTicks().contains(it.toString()) }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Save your data first")
            .setMultiChoiceItems(backupItems.toTypedArray(), ticked) { _, i, on -> ticked[i] = on }
            .setPositiveButton("Save ticks") { _, _ ->
                val set = HashSet<String>(); for (i in ticked.indices) if (ticked[i]) set.add(i.toString())
                getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putStringSet("backupTicks", set).apply()
                toast(if (set.size >= backupItems.size) "All ticked. You can remove the accounts." else "${set.size} of ${backupItems.size} ticked")
                render(); then?.invoke()
            }
            .setNeutralButton("Open Takeout") { _, _ ->
                try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://takeout.google.com"))) } catch (e: Exception) { toast("Go to takeout.google.com in a browser.") }
            }
            .setNegativeButton("Close", null)
            .display()
    }

    private fun showOwnerSetup() {
        val cmd = OwnerMode.setupCommand(this)
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Make this app the device owner")
            .setMessage("0. Save your data first. Removing an account deletes what is kept only on the phone, such as Google Fit history or chat backups that never finished. Use the Save your data list on this screen.\n" +
                "1. Remove your Google (and any other) accounts from the phone for now: Android refuses otherwise. You add them back afterwards.\n" +
                "2. Turn on Developer options and USB debugging, and plug the phone into a computer with adb.\n" +
                "3. Run:\n\n$cmd\n\n" +
                "4. Come back here: this row should say Yes. Add your accounts back, then switch the lock on.\n\n" +
                "Once the lock is on, USB debugging is refused until the lock is switched off (which waits for the delay), so finish everything you need adb for first. If Android says the device is already set up or has accounts, it will not work on this phone without a factory reset. I could not test this on Android 17.")
            .setPositiveButton("Copy command") { _, _ ->
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("command", cmd))
                toast("Copied")
            }
            .setNeutralButton("Save list") { _, _ -> showBackupCheck() }
            .setNegativeButton("Close", null)
            .display()
    }

    /** Before saving a line that names a new category: offer to show which of the installed apps the AI would put in it. Nothing is stored by the preview. */
    private fun previewThen(cats: List<String>, save: () -> Unit) {
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Preview the check?")
            .setMessage("These lines name " + cats.joinToString(", ") { "\"$it\"" } + ", which the AI hasn't sorted your apps into yet. Preview shows which apps it would catch before you save. It asks the AI once now (about one request per ${AppReview.MAX_BATCH} apps) and saves nothing.")
            .setPositiveButton("Preview") { _, _ ->
                toast("Asking…")
                AppReviewer.previewTags(this, cats) { found, err ->
                    if (found == null) {
                        confirm("Preview failed", (err ?: "") + "\n\nSave the lines anyway?", "Save anyway") { save() }
                    } else {
                        val text = if (found.isEmpty()) "No installed app would be caught right now. (New apps are checked as they appear.)"
                            else found.joinToString("\n") { it.first + "  (" + it.second.joinToString(", ") + ")" }
                        AlertDialog.Builder(this, dialogTheme)
                            .setTitle("Would catch ${found.size} app" + (if (found.size == 1) "" else "s"))
                            .setMessage(text)
                            .setPositiveButton("Save the lines") { _, _ -> save() }
                            .setNegativeButton("Back to editing", null)
                            .display()
                    }
                }
            }
            .setNeutralButton("Save without preview") { _, _ -> save() }
            .setNegativeButton("Cancel", null)
            .display()
    }

    /** Lines that clash, repeat or can never take effect, with the reason. */
    private fun showRuleChecks(s: Settings) {
        val notes = RuleText.conflicts(s.rules, s.schedules.isNotEmpty())
        val risks = RuleText.risks(s.rules, s.rules)
        val sb = StringBuilder()
        if (notes.isEmpty() && risks.isEmpty()) sb.append("No clashes found among ${s.rules.size} line(s).\n\nThis only reports clear cases: nothing listed does not prove every line works as you meant. Use \"Test an app or category\" to check one.")
        for (n in notes) sb.append(n.line).append("\n   ").append(n.text).append("\n\n")
        for (r in risks) sb.append("Careful: ").append(r.replace("`", "")).append("\n\n")
        showText("Check my commands", sb.toString().trim())
    }

    /** "What applies to this app right now (or at a time I name)?" */
    private fun testRules(s: Settings) {
        val target = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            hint = "instagram, instagram/reels or a package name"
            setPadding(dp(24), dp(14), dp(24), dp(6))
        }
        val at = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            hint = "Pretend it is… (sat 16:00, mon, 22:30) — blank is now"
            setPadding(dp(24), dp(6), dp(24), dp(14))
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(target); addView(at) }
        fun run(down: Boolean?) {
            val zone = java.time.ZoneId.systemDefault()
            val when_ = RuleText.parsePretend(at.text.toString(), Clock.now(), zone)
            if (when_ == null) { toast("Didn't understand that time. Try: sat 16:00"); return }
            val st = Store.get(this)
            showText("What applies", RuleText.explain(st, target.text.toString().trim(), when_, zone, down, UsageStore.snapshot(this, Clock.now())))
        }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Test an app")
            .setView(box)
            .setPositiveButton("Test") { _, _ -> run(null) }
            .setNeutralButton("Test in downtime") { _, _ -> run(true) }
            .setNegativeButton("Cancel", null)
            .display()
    }

    @Suppress("UNUSED_PARAMETER")

    /** One command laid out as a row: a coloured action word over the command itself. */
    private fun ruleRow(rawLine: String, command: String, paused: Boolean): View {
        val s0 = Store.get(this)
        var state: Pair<String, Int> = "Paused" to cSecondary
        if (!paused) state = try { commandState(s0, command) } catch (e: Throwable) { "On" to cSecondary }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(label(command, 13f, if (paused) cSecondary else cLabel).apply { typeface = Typeface.MONOSPACE })
        try { Plain.describe(command) { appLabel(it) ?: it } } catch (e: Throwable) { null }?.let { body.addView(label(it, 12f, cSecondary)) }
        val stateView = label(state.first, 12f, state.second).apply { setPadding(dp(10), 0, 0, 0) }
        try {
            val waiting = s0.pending.firstOrNull { (it.change.kind == Change.RULE_REMOVE || it.change.kind == Change.RULE_PAUSE || it.change.kind == Change.RULE_ADD) && (it.change.value.trim() == command.trim() || it.change.value.trim() == rawLine.trim()) }
            if (waiting != null) {
                val verb = when (waiting.change.kind) { Change.RULE_REMOVE -> "removes"; Change.RULE_PAUSE -> "pauses"; else -> "starts" }
                val chipText = { "$verb in " + Engine.formatSeconds(((Engine.dueAt(s0, waiting) - Clock.now()) / 1000).coerceAtLeast(0)) }
                body.addView(label(chipText(), 12f, cOrange).apply { live.add(this to chipText) })
            }
        } catch (e: Throwable) { }
        try {
            val rl = (RuleText.parseLine(command, RuleText.buildDefs(s0.rules)) as? RuleText.Parsed.RuleLine)?.rule
            val lt = rl?.limitTarget
            if (rl != null && lt != null && rl.action == "limit" && !paused && rl.minutes > 0) {
                val used = UsageStore.snapshot(this, Clock.now())[lt.key] ?: 0L
                val frac = (used.toFloat() / (rl.minutes * 60_000f)).coerceIn(0f, 1f)
                body.addView(BarView(frac, if (frac >= 1f) cRed else if (frac >= 0.8f) cOrange else cGreen, cFill), LinearLayout.LayoutParams(match, dp(5)).apply { topMargin = dp(4) })
            }
        } catch (e: Throwable) { }
        return rowShell { ruleDialog(rawLine, command, paused) }.apply {
            addView(View(this@MainActivity).apply { background = fill(if (paused) cDisabled else state.second, 4, oval = true) },
                LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(10) })
            addView(grow(body))
            addView(stateView)
            swipeable(this,
                { applyEdit(if (paused) RuleText.Edit(listOf(command), listOf(rawLine)) else RuleText.Edit(listOf("# $rawLine"), listOf(rawLine))) },
                { confirm("Remove this command?", command, "Remove") { applyEdit(RuleText.Edit(emptyList(), listOf(rawLine))) } })
        }
    }

    private fun showTools(s: Settings) {
        val names = arrayOf("Find an app", "Starter templates", "Manual", "Test an app or category", "Check my commands")
        AlertDialog.Builder(this, dialogTheme).setTitle("Command tools").setItems(names) { _, i ->
            when (i) {
                0 -> searchApps("Apps on this phone") { pkg -> appDetails(pkg) }
                1 -> showTemplates()
                2 -> showManual()
                3 -> testRules(s)
                else -> showRuleChecks(s)
            }
        }.setNegativeButton("Close", null).display()
    }

    private fun ruleDialog(rawLine: String, command: String, paused: Boolean) {
        val b = AlertDialog.Builder(this, dialogTheme).setTitle(command)
            .setPositiveButton(if (paused) "Bring back" else "Pause") { _, _ ->
                applyEdit(if (paused) RuleText.Edit(listOf(command), listOf(rawLine)) else RuleText.Edit(listOf("# $rawLine"), listOf(rawLine)))
            }
            .setNegativeButton("Remove") { _, _ -> confirm("Remove this command?", command, "Remove") { applyEdit(RuleText.Edit(emptyList(), listOf(rawLine))) } }
            .setNeutralButton("Edit") { _, _ -> editRules(Store.get(this)) }
        b.display()
    }

    private fun runSelfTest() {
        val lines = ArrayList<String>()
        fun line(ok: Boolean?, text: String) { lines.add((when (ok) { true -> "✓ "; false -> "✗ "; null -> "– " }) + text) }
        val now = Clock.now()
        val s = Store.get(this)
        val enabled = Watchdog.isServiceEnabled(this)
        val running = GuardService.instance != null
        line(enabled, "Accessibility service switched on")
        line(running, "Accessibility service running" + if (enabled && !running) " (switched on but not running: restart it from Accessibility settings, or see the self-restart note)" else "")
        val last = GuardService.lastEvalEpoch
        val age = if (last == 0L) null else (now - last) / 1000
        line(age != null && age < 120, "Service checking recently" + (if (age == null) " (no check yet since the app started)" else " (last check ${age}s ago)"))
        line(LockState.overlayGranted(this), "Display over other apps")
        line(LockState.usageGranted(this), "Usage access")
        line(DisplayDim.canWriteBrightness(this), "Modify system settings (brightness)")
        val secure = checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == android.content.pm.PackageManager.PERMISSION_GRANTED
        line(secure, "One-time grant for Extra dim, Night light and self-restart" + if (secure) "" else " (${DisplayDim.GRANT_COMMAND})")
        line(MediaEnforcer.hasAccess(this), "Notification access (stops music and video)")
        val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        line(pm.isIgnoringBatteryOptimizations(packageName), "Battery set to Unrestricted" + if (pm.isIgnoringBatteryOptimizations(packageName)) "" else " (Android may put the service to sleep overnight; open App info, Battery, Unrestricted)")
        line(if (!s.aiReady) null else true, if (!s.aiReady) "AI key not set (only needed for App review and categories)" else "AI key set (use Test the AI connection to check it works)")
        // The rule engine: a throwaway rule must produce a block.
        val verdict = try {
            Policy.forPackage("com.example.selftest", s.copy(rules = listOf("block com.example.selftest")), now, false,
                reviewable = false, firstInstall = 0L, usage = emptyMap(), tags = emptyMap(), blockable = false)
        } catch (e: Throwable) { null }
        line(verdict is Verdict.RuleBlock, "Rule engine blocks a test rule" + if (verdict is Verdict.RuleBlock) "" else " (got $verdict)")
        val problems = listOf("eval", "rules", "screen", "dim", "media", "pip", "close", "event", "install").mapNotNull { k -> CrashLog.noteOf(this, "svc-$k")?.let { "$k: $it" } }
        line(problems.isEmpty(), if (problems.isEmpty()) "No problems recorded by the service" else "Problems recorded (see Status): " + problems.joinToString("; ").take(160))
        line(CrashLog.last(this) == null, if (CrashLog.last(this) == null) "No crash recorded" else "A crash was recorded: " + CrashLog.last(this)!!.lines().first())
        val overlayResult = GuardService.instance?.selfTestOverlay()
        line(if (overlayResult == null) null else overlayResult == "ok", if (overlayResult == null) "Block screen test skipped (service not running)" else if (overlayResult == "ok") "Block screen drew (it closes by itself)" else "Block screen $overlayResult")
        showText("Self-test", lines.joinToString("\n\n") + "\n\n✓ fine · ✗ needs fixing · – optional or skipped")
    }

    private fun showWeeklySummary() {
        val sm14 = BlockLog.summary(this, 14)
        val sm = sm14.copy(perDay = sm14.perDay.takeLast(7))
        val total = sm.perDay.sumOf { it.second }
        val fmt = java.time.format.DateTimeFormatter.ofPattern("EEE d")
        val max = (sm.perDay.maxOfOrNull { it.second } ?: 0).coerceAtLeast(1)
        val ans = BlockLog.answers(this)
        val s = Store.get(this)
        val p = page("Weekly report")
        val tiles = LinearLayout(this).apply { setPadding(dp(12), dp(4), dp(12), dp(4)) }
        fun tile(value: String, what: String) = tiles.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = fill(cCard, 16)
            setPadding(dp(8), dp(14), dp(8), dp(14))
            addView(label(value, 26f, cLabel, true).apply { gravity = Gravity.CENTER })
            addView(label(what, 12f, cSecondary).apply { gravity = Gravity.CENTER })
        }, LinearLayout.LayoutParams(0, match, 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
        tile("$total", "blocks in 7 days")
        tile("${Insights.streak(sm14.perDay)}", "block-free days in a row")
        tile("${BlockLog.walkAways(this)}", "times you walked away")
        p.body.addView(tiles)
        val trend = Insights.trend(sm14.perDay)?.let { (now7, before7) -> "This week $now7 blocks, the week before $before7. " }.orEmpty()
        p.body.addView(label(trend + "Best run in 14 days: ${Insights.bestStreak(sm14.perDay)}.", 13f, cSecondary).apply { setPadding(dp(22), dp(6), dp(22), 0) })

        fun barRow(name: String, frac: Float, value: String) = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(9), dp(16), dp(9))
            addView(label(name, 13f, cSecondary), LinearLayout.LayoutParams(dp(64), wrap))
            addView(BarView(frac, cBlue, cFill), LinearLayout.LayoutParams(0, dp(8), 1f))
            addView(label(value, 13f, cLabel, true).apply { gravity = Gravity.END; minWidth = dp(40) })
        }
        p.body.pageHeading("Blocks each day")
        val days = p.body.pageCard()
        for ((d, n) in sm.perDay) days.addView(barRow(java.time.LocalDate.parse(d).format(fmt), n.toFloat() / max, "$n"))

        if (sm.apps.isNotEmpty()) {
            p.body.pageHeading("Most blocked apps")
            val c = p.body.pageCard()
            for ((k, n) in sm.apps) c.add(appRow(k.takeIf { it != "?" }, if (k == "?") "Unknown" else (appLabel(k) ?: k), null, "$n"))
        }
        fun counted(title: String, rows: List<Pair<String, String>>) {
            if (rows.isEmpty()) return
            p.body.pageHeading(title)
            val c = p.body.pageCard()
            rows.forEach { (what, n) -> c.add(rowShell().apply { addView(grow(label(what, 14f))); addView(label(n, 14f, cSecondary, true).apply { setPadding(dp(10), 0, 0, 0) }) }) }
        }
        counted("Why you opened blocked apps", ans.map { (k, n) -> k.toString() to n.toString() })
        counted("Most common reasons", sm.reasons.map { (k, n) -> k.toString() to n.toString() })
        val used = UsageStore.snapshot(this, Clock.now()).filter { it.key.startsWith("w:") && it.value >= 60_000L }.entries.sortedByDescending { it.value }.take(5)
        counted("Time in limited apps and sections", used.map { (k, ms) -> limitName(k.removePrefix("w:")) to fmtMs(ms) })
        val warn = RuleHealthStore.warnings(this, s)
        if (warn.isNotEmpty()) {
            p.body.pageHeading("Worth checking")
            warn.forEach { p.body.pageText(it.toString(), cOrange, 14f) }
        }
        val sug = Insights.suggestions(sm.perDay, sm.hours, ans, sm.apps.map { (k, n) -> (if (k == "?") "An unknown app" else (appLabel(k) ?: k)) to n }, s)
        if (sug.isNotEmpty()) {
            p.body.pageHeading("Suggestions")
            for (x in sug) {
                val c = p.body.pageCard()
                c.add(label(x.text, 14f).apply { setPadding(dp(16), dp(14), dp(16), dp(14)) })
                if (x.rule != null || x.change != null) c.add(actionRow(x.label ?: "Add") {
                    p.close()
                    if (x.rule != null) { go(Change.addRule(x.rule)); if (x.rule.startsWith("downtime ")) go(Change.addRule("block everything when downtime")) } else x.change?.let { go(it) }
                })
            }
        }
    }

    /** The last blocks and the reason the block screen gave. */
    private fun showBlockLog() {
        val fmt = java.text.SimpleDateFormat("EEE d MMM, HH:mm", java.util.Locale.getDefault())
        val list = BlockLog.entries(this)
        lateinit var p: Page
        p = page("Recent blocks", right = if (list.isEmpty()) null else "Clear", onRight = { confirm("Clear this list?", null, "Clear") { BlockLog.clear(this); p.close() } })
        if (list.isEmpty()) p.body.pageText("Nothing has been blocked yet. When something is, the reason is kept here.", cSecondary)
        for (e in list) {
            val c = p.body.pageCard()
            c.add(appRow(e.pkg, e.pkg?.let { appLabel(it) ?: it } ?: "Unknown", fmt.format(java.util.Date(e.at))))
            c.add(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(10), dp(16), dp(12))
                addView(label(e.title, 14f, cLabel, true))
                addView(label(e.why, 13f, cSecondary).apply { setPadding(0, dp(3), 0, 0) })
            })
        }
    }

    /** What the review decided for each app, so a wrong call is easy to spot. */
    private fun showReviewLog() {
        val d = AppReviewer.decisions(this)
        val p = page("Review decisions")
        if (d.isEmpty()) { p.body.pageText("No decisions yet. Press \"Review installed apps now\".", cSecondary); return }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun render(q: String) {
            list.removeAllViews()
            val shown = d.filter { (pkg, _, _) -> q.isBlank() || (appLabel(pkg) ?: pkg).contains(q.trim(), true) }
            for (allowed in listOf(false, true)) {
                val part = shown.filter { it.second == allowed }
                if (part.isEmpty()) continue
                list.pageHeading((if (allowed) "Approved" else "Blocked") + " · " + part.size)
                val c = list.pageCard()
                part.forEach { (pkg, ok, why) -> c.add(appRow(pkg, appLabel(pkg) ?: pkg, why, if (ok) "✓" else "✕", if (ok) cGreen else cRed) { appDetails(pkg) }) }
            }
        }
        p.body.addView(searchBox("Search apps") { render(it) })
        p.body.addView(list)
        render("")
    }

    private fun limitName(key: String): String =
        Limits.sectionLabel(key) ?: (Limits.packageOf(key)?.let { appLabel(it) ?: it } ?: key)

    private fun askLimit(key: String, name: String, current: Int) {
        val et = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "Minutes per day"
            if (current > 0) setText(current.toString())
            setPadding(dp(24), dp(14), dp(24), dp(14))
        }
        val b = AlertDialog.Builder(this, dialogTheme)
            .setTitle("Daily limit: $name")
            .setMessage("Minutes per day, from 1 to 1440. Lowering applies at once; raising or removing waits for the delay." +
                (if (Limits.overriddenBySwitch(Store.get(this), key)) "\n\nNote: a block switch is already on for this, so it is blocked outright and the limit does nothing until the block is turned off." else ""))
            .setView(et)
            .setPositiveButton("Save") { _, _ ->
                val m = et.text.toString().trim().toIntOrNull()
                if (m == null || m < 1) toast("Enter a number of minutes") else go(Change.limit(key, m))
            }
            .setNegativeButton("Cancel", null)
        if (current > 0) b.setNeutralButton("Remove") { _, _ -> go(Change.limit(key, 0)) }
        b.display()
    }

    private fun pickLimitSection(s: Settings) {
        val keys = Limits.sectionKeys.filter { it !in s.limits }
        if (keys.isEmpty()) { toast("Every section already has a limit"); return }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Limit a section")
            .setItems(keys.map { Limits.sectionLabel(it) ?: it }.toTypedArray()) { _, idx ->
                val key = keys[idx]
                val name = Limits.sectionLabel(key) ?: key
                if (Limits.overriddenBySwitch(s, key)) {
                    AlertDialog.Builder(this, dialogTheme)
                        .setTitle("$name is blocked outright")
                        .setMessage("Its block switch is on, so a time limit would do nothing. To use a limit instead, turn the block off (that waits for its delay) and set the limit as well.")
                        .setPositiveButton("Turn block off + set limit") { _, _ ->
                            if (s.isOn(key)) go(Change.toggle(key, false))
                            askLimit(key, name, 0)
                        }
                        .setNeutralButton("Set limit only") { _, _ -> askLimit(key, name, 0) }
                        .setNegativeButton("Cancel", null)
                        .display()
                } else askLimit(key, name, 0)
            }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun pickLimitApp(s: Settings) {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(i, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }
            .filter { Limits.appKey(it.first) !in s.limits && it.first != packageName }
            .sortedBy { it.second.lowercase() }
        if (apps.isEmpty()) { toast("No apps to add"); return }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Limit an app")
            .setItems(apps.map { it.second }.toTypedArray()) { _, idx -> askLimit(Limits.appKey(apps[idx].first), apps[idx].second, 0) }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun targetLabel(target: String): String =
        if (BlockSchedule.isFeature(target)) Features.label(target).removePrefix("Block ") else (appLabel(target) ?: target)

    /** What a blocking schedule applies to: one of the Instagram / Snapchat switches, or any app. */
    private fun pickBlockTarget(s: Settings) {
        val keys = Features.blocks
        val items = keys.map { (if (it.startsWith("ig.")) "Instagram: " else "Snapchat: ") + targetLabel(it) } + "Another app…"
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Block")
            .setItems(items.toTypedArray()) { _, idx ->
                if (idx < keys.size) { bsTarget = keys[idx]; render() } else pickBlockApp()
            }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun pickBlockApp() {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(i, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }
            .filter { it.first != packageName }
            .sortedBy { it.second.lowercase() }
        if (apps.isEmpty()) { toast("No apps found"); return }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Block an app on a schedule")
            .setItems(apps.map { it.second }.toTypedArray()) { _, idx -> bsTarget = apps[idx].first; render() }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun pickUserBlockApp(s: Settings) {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(i, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }
            .filter { it.first !in s.userBlocked && it.first != packageName && it.first != Packages.INSTAGRAM && it.first != Packages.SNAPCHAT }
            .sortedBy { it.second.lowercase() }
        if (apps.isEmpty()) { toast("No apps to add"); return }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Block an app")
            .setItems(apps.map { it.second }.toTypedArray()) { _, idx -> go(Change.userBlock(apps[idx].first)) }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun pickAiApp(s: Settings) {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(i, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }
            .filter { it.first !in s.aiManual && it.first != packageName }
            .sortedBy { it.second.lowercase() }
        if (apps.isEmpty()) { toast("No apps to add"); return }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Approve an app yourself")
            .setItems(apps.map { it.second }.toTypedArray()) { _, idx -> go(Change.aiAllow(apps[idx].first)) }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun askAiKey(s: Settings) {
        val et = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "sk-ant-…"
            setPadding(dp(24), dp(14), dp(24), dp(14))
        }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Anthropic API key")
            .setMessage("Stored only on this phone and sent only to Anthropic. Replacing it applies at once; removing it waits for the delay. Leave empty to remove.")
            .setView(et)
            .setPositiveButton("Save") { _, _ -> go(Change.aiKey(et.text.toString().trim())) }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun askAiProvider(s: Settings) {
        val opts = AppReview.providers
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Which AI checks your apps")
            .setSingleChoiceItems(opts.map { it.second }.toTypedArray(), opts.indexOfFirst { it.first == s.aiProvider }.coerceAtLeast(0)) { d, idx ->
                d.dismiss()
                go(Change.aiProvider(opts[idx].first))
            }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun askAiLocal(s: Settings, address: Boolean) {
        val url = AppReview.localUrl(s.localAi)
        val model = AppReview.localModel(s.localAi)
        val et = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            inputType = InputType.TYPE_CLASS_TEXT
            hint = if (address) AppReview.DEFAULT_LOCAL_URL else AppReview.DEFAULT_LOCAL_MODEL
            setText(if (address) url else model)
            setPadding(dp(22), dp(12), dp(22), dp(12))
        }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle(if (address) "Local address" else "Local model")
            .setMessage(if (address) "The chat server on this phone, such as Ollama in Termux. Only this phone's own address works." else "The model's name, as the server knows it.")
            .setView(et)
            .setPositiveButton("Save") { _, _ ->
                val v = et.text.toString().trim()
                val next = if (address) v.ifEmpty { AppReview.DEFAULT_LOCAL_URL } + " " + model else url + " " + v.ifEmpty { AppReview.DEFAULT_LOCAL_MODEL }
                go(Change.aiLocal(next))
            }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun askAiModel(s: Settings) {
        val opts = AppReview.models
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Anthropic model")
            .setSingleChoiceItems(opts.map { it.name + "\n" + it.blurb }.toTypedArray(), AppReview.tier(s.aiModel).coerceAtLeast(0)) { d, idx ->
                d.dismiss()
                go(Change.aiModel(opts[idx].id))
            }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun askAiRules(s: Settings) {
        val et = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setText(s.aiRules)
            minLines = 5
            gravity = Gravity.TOP
            setPadding(dp(24), dp(14), dp(24), dp(14))
        }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("What counts as appropriate")
            .setMessage("Written in your own words. Changing it waits for the delay.")
            .setView(et)
            .setPositiveButton("Save") { _, _ -> go(Change.aiRules(et.text.toString().trim())) }
            .setNeutralButton("Reset") { _, _ -> go(Change.aiRules(AppReview.DEFAULT_RULES)) }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun pickTime(current: String, done: (String) -> Unit) {
        val m = SleepSchedule.parseHM(current) ?: 0
        TimePickerDialog(this, if (dark) android.R.style.Theme_DeviceDefault_Dialog else android.R.style.Theme_DeviceDefault_Light_Dialog, { _, h, min -> done(SleepSchedule.fmtHM(h * 60 + min)) }, m / 60, m % 60, true).display()
    }

    private fun isInstalled(pkg: String): Boolean = try {
        packageManager.getPackageInfo(pkg, 0); true
    } catch (e: Exception) { false }

    /** Apps in a list the person keeps, minus ones that have since been uninstalled (the entry itself is kept, so a reinstall is still covered). */
    private fun present(pkgs: List<String>): List<String> = pkgs.filter { isInstalled(it) }

    private fun appLabel(pkg: String): String? = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { null }

    private fun pickApp(s: Settings) {
        val current = s.allowedPackages
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(i, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }
            .filter { it.first !in current && it.first != packageName }
            .sortedBy { it.second.lowercase() }
        if (apps.isEmpty()) { toast("No apps to add"); return }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Allow during scheduled downtime")
            .setItems(apps.map { it.second }.toTypedArray()) { _, idx ->
                val pkg = apps[idx].first
                go(Change.allow(pkg))
            }
            .setNegativeButton("Cancel", null)
            .display()
    }

    // ---------------------------------------------------------------- first run, templates, friend code, reliability
    private var firstRunShown = false

    /** The first time the app opens with nothing set up: offer starter templates. Anyone who already has commands is left alone. */
    private fun maybeFirstRun() {
        val ui = getSharedPreferences("ui", Context.MODE_PRIVATE)
        if (firstRunShown || ui.getBoolean("onboarded", false)) return
        val s = Store.get(this)
        if (s.rules.isNotEmpty() || s.schedules.isNotEmpty() || s.limits.isNotEmpty() || s.blockSchedules.isNotEmpty() || Features.blocks.any { s.isOn(it) }) { ui.edit().putBoolean("onboarded", true).apply(); return }
        firstRunShown = true
        showTemplates(firstRun = true)
    }

    /** Browsers on the supported list that are installed right now. */
    private fun installedKnownBrowsers(): List<ExtGuard.Known> {
        val have: Set<String> = try {
            val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("http://www.example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
            packageManager.queryIntentActivities(i, 0).map { it.activityInfo.packageName }.toSet()
        } catch (e: Exception) { emptySet() }
        return ExtGuard.known.filter { it.pkg in have }
    }

    /** Choose the one browser that may open web pages. Changing it from another one waits for the commands delay, like any loosening. */
    private fun showBrowserPicker() {
        val options = installedKnownBrowsers()
        if (options.isEmpty()) {
            AlertDialog.Builder(this, dialogTheme).setTitle("No supported browser installed")
                .setMessage("Install one that can run the Focus Filter extension: Firefox Nightly, Firefox, Firefox Beta, Microsoft Edge or Quetta. Then come back here.")
                .setPositiveButton("OK", null).display()
            return
        }
        val s = Store.get(this)
        val current = RuleEffects.rulesOf(s.rules).filter { it.action == "require" && it.browserOnly }
        val currentPkg = current.firstOrNull()?.targets?.firstOrNull()?.pkg
        var picked = options.indexOfFirst { it.pkg == currentPkg }.coerceAtLeast(0)
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Only browser")
            .setSingleChoiceItems(options.map { it.label + if (it.chromium) "  (Chromium)" else "" }.toTypedArray(), picked) { _, i -> picked = i }
            .setPositiveButton("Use this browser") { _, _ ->
                val k = options[picked]
                val line = "require browser " + k.alias
                val removes = current.map { it.text }.filter { it != line }
                if (currentPkg == k.pkg && removes.isEmpty()) { toast("Already set"); return@setPositiveButton }
                applyEdit(RuleText.Edit(listOf(line), removes))
                if (!OwnerMode.isOwner(this)) toast("Links opened from other apps may still try another browser; they are blocked, not redirected. Device owner mode can make " + k.label + " the forced default.")
            }
            .setNeutralButton("Remove") { _, _ ->
                if (current.isEmpty()) toast("Nothing to remove") else applyEdit(RuleText.Edit(emptyList(), current.map { it.text }))
            }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun bits_streak(c: LinearLayout) {
        c.add(valueRow("Block-free days in a row", Insights.streak(BlockLog.summary(this, 14).perDay).toString(), cSecondary))
    }

    /** Picks a rule type, an app and the number it needs, then writes the command line. For the first weeks before the syntax is familiar. */
    private fun showRuleBuilder() {
        val kinds = listOf("Block an app", "Limit an app per day", "Pause before opening an app", "Silence an app's notifications", "Block an app during set hours")
        AlertDialog.Builder(this, dialogTheme).setTitle("New command").setItems(kinds.toTypedArray()) { _, k ->
            val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = packageManager.queryIntentActivities(i, 0).map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
                .distinctBy { it.first }.filter { it.first != packageName }.sortedBy { it.second.lowercase() }
            if (apps.isEmpty()) { toast("No apps found"); return@setItems }
            AlertDialog.Builder(this, dialogTheme).setTitle(kinds[k]).setItems(apps.map { it.second }.toTypedArray()) { _, a ->
                val pkg = apps[a].first
                fun finish(line: String) {
                    val plain = Plain.describe(line) { appLabel(it) ?: it }
                    confirm("Add this rule?", line + (if (plain != null) "\n\n" + plain else "") + "\n\nAdding a restriction applies instantly. Removing it later waits for your delay.", "Add") { applyEdit(RuleText.Edit(listOf(line), emptyList())) }
                }
                fun ask(title: String, hint: String, numeric: Boolean, make: (String) -> String?) {
                    val et = EditText(this).apply {
                        setTextColor(cLabel); setHintTextColor(cSecondary); this.hint = hint
                        if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
                        setPadding(dp(24), dp(14), dp(24), dp(14))
                    }
                    AlertDialog.Builder(this, dialogTheme).setTitle(title).setView(et)
                        .setPositiveButton("Next") { _, _ -> val line = make(et.text.toString().trim()); if (line == null) toast("That doesn't look right") else finish(line) }
                        .setNegativeButton("Cancel", null).display()
                }
                when (k) {
                    0 -> finish("block $pkg")
                    1 -> ask("Minutes per day", "e.g. 30", true) { v -> v.toIntOrNull()?.takeIf { it in 1..1440 }?.let { "limit $pkg ${it}m" } }
                    2 -> ask("Seconds to wait before it opens", "e.g. 15", true) { v -> v.toIntOrNull()?.takeIf { it in 1..600 }?.let { "pause $pkg ${it}s" } }
                    3 -> finish("mute $pkg")
                    else -> ask("Hours to block it", "e.g. 22:00-06:00", false) { v -> if (Regex("\\d{1,2}:\\d{2}-\\d{1,2}:\\d{2}").matches(v)) "block $pkg when $v" else null }
                }
            }.setNegativeButton("Cancel", null).display()
        }.setNegativeButton("Cancel", null).display()
    }

    private fun showTemplates(firstRun: Boolean = false) {
        val ts = Templates.all
        val picked = BooleanArray(ts.size)
        val gallery = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        val tiles = ArrayList<LinearLayout>()
        fun paintTile(i: Int) {
            tiles[i].background = fill(if (picked[i]) mix(cCard, cBlue, 0.28f) else cFill, 16)
            (tiles[i].getChildAt(0) as TextView).text = (if (picked[i]) "✓  " else "") + ts[i].title
        }
        ts.chunked(2).forEachIndexed { r, pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { c, tpl ->
                val i = r * 2 + c
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    isClickable = true
                    addView(label(tpl.title, 15f, cLabel, true))
                    addView(label(tpl.blurb, 12f, cSecondary).apply { setPadding(0, dp(4), 0, dp(6)) })
                    addView(label(tpl.lines.first().take(56), 11f, cSecondary).apply { typeface = Typeface.MONOSPACE })
                    setOnClickListener { picked[i] = !picked[i]; paintTile(i) }
                }
                tiles.add(tile)
                row.addView(tile, LinearLayout.LayoutParams(0, match, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            }
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            gallery.addView(row)
        }
        for (i in tiles.indices) paintTile(i)
        val done = { getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putBoolean("onboarded", true).apply() }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle(if (firstRun) "Welcome: pick a starting point" else "Starter templates")
            .setView(android.widget.ScrollView(this).apply { addView(gallery) })
            .setPositiveButton("Add selected") { _, _ ->
                var added = 0; var skipped = 0
                for ((i, t) in ts.withIndex()) if (picked[i]) for (l in t.lines) {
                    when (Store.request(this, Change.addRule(l))) { is Outcome.Applied -> added++; else -> skipped++ }
                }
                done()
                toast(if (added == 0 && skipped == 0) "Nothing picked" else "Added $added line" + (if (added == 1) "" else "s") + (if (skipped > 0) " ($skipped already there or refused)" else "") + ". Edit them any time in Commands.")
                if (firstRun && !Watchdog.isServiceEnabled(this)) AlertDialog.Builder(this, dialogTheme)
                    .setTitle("One more switch")
                    .setMessage("Nothing is blocked until Focus Filter Suite is turned on under Accessibility: that is how the app sees which app and screen is in front. Android shows its own warning there; that is normal for any app that does this. If the switch is greyed out on Android 13 or newer, open this app's App info, tap the three dots, then Allow restricted settings.")
                    .setPositiveButton("Open Accessibility") { _, _ -> try { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Exception) { } }
                    .setNegativeButton("Later", null)
                    .display()
                render()
            }
            .setNegativeButton(if (firstRun) "Skip" else "Cancel") { _, _ -> if (firstRun) done() }
            .setOnCancelListener { if (firstRun) done() }
            .display()
    }

    private fun askFriendCode(then: () -> Unit) {
        val et = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary); hint = "6-digit code"
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(android.text.InputFilter.LengthFilter(6))
            setPadding(dp(24), dp(14), dp(24), dp(14))
        }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Friend code")
            .setMessage("This loosens something. Ask your friend for the 6-digit code from their authenticator app.")
            .setView(et)
            .setPositiveButton("Continue") { _, _ -> Store.setCode(et.text.toString().trim()); then() }
            .setNegativeButton("Cancel", null)
            .display()
    }

    private fun startFriendSetup() {
        val secret = Totp.newSecret()
        val text = "Focus Filter friend code key: $secret\n\nAdd it to an authenticator app (Google Authenticator, Aegis, 2FA…): choose 'enter a setup key', type 'time based'.\n(Or open this link on a phone with one: ${Totp.uri(secret)})"
        val dlg = AlertDialog.Builder(this, dialogTheme)
            .setTitle("Set up a friend code")
            .setMessage("1. Send this key to your friend now (Share), then do NOT add it to your own authenticator: this phone can't stop you, only you can.\n\n2. Tap Turn on. From then on, anything that loosens needs a code from your friend, as well as its delay.\n\n" + secret.chunked(4).joinToString(" "))
            .setPositiveButton("Turn on") { _, _ -> go(Change.friendSet(secret)) }
            .setNeutralButton("Share", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.display()
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Send the key to your friend"))
        }
    }

    private fun reliabilityFacts(s: Settings): Reliability.Facts {
        val now = Clock.now()
        val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        val last = GuardService.lastEvalEpoch
        val locOk = has(Manifest.permission.ACCESS_FINE_LOCATION) && (Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
        val needsNotif = s.rules.any { it.trimStart().startsWith("mute", ignoreCase = true) } || s.isOn(Features.PAUSE_MEDIA)
        val backup = Store.lastBackupAt(this)
        val extPkgs = try { RuleEffects.rulesOf(s.rules).filter { it.action == "require" }.flatMap { r -> r.targets.orEmpty().map { it.pkg } } } catch (e: Throwable) { emptyList() }
        return Reliability.Facts(
            accessibilityOn = Watchdog.isServiceEnabled(this) && GuardService.instance != null,
            overlayAllowed = LockState.overlayGranted(this),
            batteryUnrestricted = pm.isIgnoringBatteryOptimizations(packageName),
            notificationAccess = MediaEnforcer.hasAccess(this), needsNotificationAccess = needsNotif,
            locationNeeded = PlaceProbe.placeNeeded(s), locationOk = locOk,
            calendarNeeded = PlaceProbe.calendarNeeded(s), calendarOk = has(Manifest.permission.READ_CALENDAR),
            bluetoothNeeded = PlaceProbe.bluetoothNeeded(s), bluetoothOk = Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT),
            lastTickAgeMs = if (last == 0L) -1L else now - last,
            crashesRecent = if (CrashLog.last(this) == null) 0 else 1,
            clockTrusted = Clock.lastMovedAt == 0L,
            deviceOwner = OwnerMode.isOwner(this),
            lastBackupAgeMs = if (backup == 0L) -1L else now - backup,
            selfTestPassed = null,
            extRequired = extPkgs.isNotEmpty(),
            extOk = extPkgs.all { ExtGuard.ok(ExtServer.beats, it, now, now) }
        )
    }

    // ---------------------------------------------------------------- focus-rules file
    private fun rulesGeneratedBy(): String = "focus-filter-android " + (try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" })

    private fun startRulesSave() {
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE, "focus-rules.json"), REQ_RULES_OUT)
    }

    /** Shows what reading a focus-rules file would do, then does it. Tightening is instant; loosening waits the normal delay. */
    private fun showRulesPlan(plan: SharedRules.Plan) {
        if (plan.error != null) { toast(plan.error); return }
        val s = Store.get(this)
        val prevText = getSharedPreferences("focus_rules_sync", Context.MODE_PRIVATE).getString("imported", "") ?: ""
        val cs = SharedRules.changes(s, plan, prevText.split('\n').filter { it.isNotBlank() }.toSet())
        val adds = cs.filter { it.kind == Change.RULE_ADD }; val rems = cs.filter { it.kind == Change.RULE_REMOVE }
        val sb = StringBuilder()
        if (cs.isEmpty()) sb.append("Nothing to change: everything usable in this file is already here.")
        else {
            sb.append("Adds ${adds.size} line" + (if (adds.size == 1) "" else "s") + " (instant):\n").append(adds.joinToString("\n") { "  " + it.value })
            if (rems.isNotEmpty()) sb.append("\n\nRemoves ${rems.size} line" + (if (rems.size == 1) "" else "s") + " an earlier import added and the file no longer has (each waits the normal delay):\n").append(rems.joinToString("\n") { "  " + it.value })
        }
        if (plan.skipped.isNotEmpty()) sb.append("\n\nSkipped ${plan.skipped.size}:\n").append(plan.skipped.take(8).joinToString("\n") { "  " + it }).append(if (plan.skipped.size > 8) "\n  …and ${plan.skipped.size - 8} more" else "")
        val b = AlertDialog.Builder(this, dialogTheme).setTitle("Read focus-rules").setMessage(sb.toString()).setNegativeButton("Cancel", null)
        if (cs.isNotEmpty()) b.setPositiveButton("Apply") { _, _ ->
            gated(cs) {
                val r = SharedRulesSync.apply(this, plan)
                toast("${r.applied} applied, ${r.queued} waiting" + (if (r.refused > 0) ", ${r.refused} refused" else ""))
                render()
            }
        }
        b.display()
    }

    private fun askRulesGist() {
        val et = EditText(this).apply {
            setTextColor(cLabel); setHintTextColor(cSecondary); hint = "https://gist.githubusercontent.com/…/raw/focus-rules.json"
            setText(SharedRulesSync.url(this@MainActivity)); setSingleLine(true)
            setPadding(dp(24), dp(14), dp(24), dp(14))
        }
        AlertDialog.Builder(this, dialogTheme).setTitle("focus-rules gist link")
            .setMessage("Paste the raw link of focus-rules.json from your gist. It is re-read every few hours; anything it would loosen waits the usual delay. Only https links to gist.githubusercontent.com or raw.githubusercontent.com are accepted.")
            .setView(et)
            .setPositiveButton("Save and read now") { _, _ ->
                val u = et.text.toString().trim()
                if (u.isEmpty()) { SharedRulesSync.setUrl(this, ""); render(); return@setPositiveButton }
                if (!SharedRulesSync.validUrl(u)) { toast("That isn't a raw gist link."); return@setPositiveButton }
                SharedRulesSync.setUrl(this, u)
                toast("Fetching…")
                SharedRulesSync.fetch(u) { text, err -> handler.post { if (text == null) toast(err ?: "Failed") else showRulesPlan(SharedRules.parse(text)) } }
            }
            .setNegativeButton("Cancel", null).display()
    }

    /** Asks for "Unrestricted" battery with Android's own prompt, so it works even when the App info page is locked by `protect`. */
    private fun requestBatteryUnrestricted() {
        try {
            startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            try { startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e2: Exception) { toast("Couldn't open the battery settings") }
        }
    }
}
