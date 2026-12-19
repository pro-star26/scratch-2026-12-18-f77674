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
    internal lateinit var root: LinearLayout
    internal lateinit var scroll: ScrollView
    internal lateinit var container: LinearLayout
    internal lateinit var bottomBar: LinearLayout
    internal lateinit var noticeBar: LinearLayout
    internal lateinit var dockBar: LinearLayout
    internal var noticeHide: Runnable? = null
    internal val live = ArrayList<Pair<TextView, () -> String>>()
    internal var curBody: LinearLayout? = null
    internal val handler = Handler(Looper.getMainLooper())
    internal var lastSig: String? = null

    internal val refresher = object : Runnable {
        override fun run() {
            if (currentFocus !is EditText) refreshIfChanged()
            tickLive()
            handler.postDelayed(this, 3000)
        }
    }

    // Form state lives here so it survives a rebuild of the screen. Everything starts empty on purpose:
    internal val formDays = mutableSetOf<Int>()
    internal var formStart = "22:00"
    internal var formEnd = "07:00"
    internal var bsTarget = Features.IG_REELS
    internal val bsDays = mutableSetOf<Int>()
    internal var bsStart = "20:00"
    internal var bsEnd = "23:00"

    // ---------------------------------------------------------------- palette (follows light / dark)
    /** 0 = follow the phone, 1 = always light, 2 = always dark. A display choice, so it needs no delay. */
    internal var themeMode: Int
        get() = getSharedPreferences("ui", Context.MODE_PRIVATE).getInt("theme_mode", 0)
        set(v) { getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putInt("theme_mode", v).apply() }
    internal val dark: Boolean
        get() = when (themeMode) {
            1 -> false
            2 -> true
            else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
    /** Dialogs, pickers and the time picker follow the same choice as the rest of the screen. */
    internal val dialogTheme: Int
        get() = if (dark) AlertDialog.THEME_DEVICE_DEFAULT_DARK else AlertDialog.THEME_DEVICE_DEFAULT_LIGHT
    /** The suite palette for the current light / dark choice (SUITE-SPEC §3). */
    internal val pal get() = SuiteColors.of(dark)
    internal val cBg get() = pal.background
    internal val cCard get() = pal.surface
    internal val cLabel get() = pal.text
    internal val cSecondary get() = pal.muted
    internal val cSeparator get() = pal.line
    internal var accentI = 0
    internal var compactUi = false
    internal var textScale = 1f
    internal var cornerStyle = 1
    internal var listIcons = true
    internal var tabLabels = true
    internal var lastHeader: LinearLayout? = null
    internal var lastCard: LinearLayout? = null
    internal var slideDir = 0
    internal var bounceNext = false
    internal var swipeConsumed = false
    internal var swipeX = 0f
    internal var swipeY = 0f
    internal var screenTimeCache: Map<String, Long>? = null
    internal val accentNames = Look.accents.map { it.name }
    /** The accent (selection, primary buttons): the suite's blue unless another of its colours was picked. */
    internal val cBlue get() = Look.accentColor(accentI, dark)
    internal val cGreen get() = pal.green
    internal val cRed get() = pal.red
    internal val cOrange get() = pal.orange
    internal val cFill get() = pal.fill
    internal val cDisabled get() = pal.disabled

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadLook()
        CrashLog.install(this)
        title = getString(R.string.ui_focus_filter_suite_2)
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
    internal fun applyBarStyle() {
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
        // Opening the app is a moment to make sure blocking is really running (and to put it right if it isn't).
        try { GuardHealth.check(this, getString(R.string.ui_app_opened)) } catch (e: Throwable) { }
        handler.postDelayed(refresher, 3000)
        try { GistSync.tick(this) } catch (e: Throwable) { }
        maybeFirstRun()
        maybeTour()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refresher)
    }

    internal val match = ViewGroup.LayoutParams.MATCH_PARENT
    internal val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

    /** The same pages, names and order as the browser extension and FocusLock on the Mac. */
    internal val pages = listOf("today" to "Today", "rules" to "Rules", "protection" to "Protection", "history" to "History", "settings" to "Settings")
    internal var page: String = "today"

    internal inner class BarView(val frac: Float, val fillColor: Int, val trackColor: Int) : View(this@MainActivity) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: android.graphics.Canvas) {
            val r = height / 2f
            paint.color = trackColor; c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
            val w = if (frac <= 0f) 0f else maxOf(height.toFloat(), width * frac.coerceIn(0f, 1f))
            paint.color = fillColor; if (w > 0f) c.drawRoundRect(0f, 0f, w, height.toFloat(), r, r, paint)
        }
    }

    /** One square per day (columns are weeks, rows Monday to Sunday); darker means more blocks. */
    internal inner class HeatView(val data: List<Pair<String, Int>>, val hot: Int, val cold: Int) : View(this@MainActivity) {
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

    internal fun setupShortcuts() {
        if (Build.VERSION.SDK_INT < 25) return
        try {
            val sm = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
            fun sc(id: String, label: String, action: String) = android.content.pm.ShortcutInfo.Builder(this, id)
                .setShortLabel(label)
                .setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra("shortcut", action))
                .build()
            sm.setDynamicShortcuts(listOf(sc("why", getString(R.string.ui_why_was_this_blocked), "why"), sc("search", getString(R.string.ui_search), "search"), sc("downtime", getString(R.string.ui_downtime), "downtime")))
        } catch (e: Throwable) { }
    }

    internal fun handleShortcut(i: Intent?) {
        // Long-press on a Quick Settings tile opens Today (SUITE-SPEC §10).
        if (i?.action == android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES) { i.action = null; goTab("today"); return }
        val what = i?.getStringExtra("shortcut") ?: return
        i?.removeExtra("shortcut")
        when (what) {
            "today" -> goTab("today")
            "why" -> showBlockLog()
            "more" -> i?.getStringExtra("pkg")?.takeIf { it.isNotEmpty() }?.let { appDetails(it) } ?: showBlockLog()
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

    /** Swipe the page sideways to move between the five pages (not from the screen edges, which belong to Back). */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        try {
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { swipeX = ev.rawX; swipeY = ev.rawY; swipeConsumed = false; touching = true }
                android.view.MotionEvent.ACTION_CANCEL -> touching = false
                android.view.MotionEvent.ACTION_UP -> {
                    touching = false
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

    /** The system's text size, for text drawn by hand (TextViews follow it by themselves); capped so it still fits. */
    internal val drawnTextScale get() = resources.configuration.fontScale.coerceIn(0.85f, 1.3f)

    /** "Remove animations" (Accessibility) or animations off in Developer options: nothing slides, bounces or breathes. */
    internal val reducedMotion get() = try { AndroidSettings.Global.getFloat(contentResolver, AndroidSettings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f } catch (e: Throwable) { false }

    /**
     * After each render (SUITE-SPEC §10, accessibility): pictures with no words of their own are hidden from TalkBack
     * (the row's text says it all), and so are the "›" and "●" marks.
     */
    internal fun a11yPass(v: View) {
        when (v) {
            is android.widget.ImageView -> if (v.contentDescription.isNullOrEmpty()) v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            is android.widget.TextView -> if (v.text.toString().trim() in setOf("›", "●", "·")) v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            is android.view.ViewGroup -> for (i in 0 until v.childCount) a11yPass(v.getChildAt(i))
        }
    }

    internal inner class CountdownView(val arcColor: Int, val trackColor: Int, val textColor: Int, val subColor: Int) : View(this@MainActivity) {
        var frac = 0f
        var big = ""; set(x) { field = x; contentDescription = "$x $small".trim() }
        var small = ""; set(x) { field = x; contentDescription = "$big $x".trim() }
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onMeasure(w: Int, h: Int) { setMeasuredDimension(dp(260), dp(260)) }
        override fun onDraw(c: android.graphics.Canvas) {
            val sw = dp(14).toFloat()
            val r = android.graphics.RectF(sw / 2, sw / 2, width - sw / 2, height - sw / 2)
            paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = sw; paint.strokeCap = android.graphics.Paint.Cap.ROUND
            paint.color = trackColor; c.drawArc(r, 0f, 360f, false, paint)
            paint.color = arcColor; c.drawArc(r, -90f, 360f * frac.coerceIn(0f, 1f), false, paint)
            paint.style = android.graphics.Paint.Style.FILL; paint.textAlign = android.graphics.Paint.Align.CENTER
            paint.typeface = Typeface.DEFAULT_BOLD; paint.color = textColor; paint.textSize = dp(46) * drawnTextScale
            c.drawText(big, width / 2f, height / 2f + dp(8), paint)
            paint.typeface = Typeface.DEFAULT; paint.color = subColor; paint.textSize = dp(14) * drawnTextScale
            c.drawText(small, width / 2f, height / 2f + dp(38), paint)
        }
    }

    internal fun loadLook() {
        val ui = getSharedPreferences("ui", Context.MODE_PRIVATE)
        // SUITE-SPEC §8: theme, accent and text size only. "accent3" is the five-accent list; older saved accents
        // ("accent2", "accent") become Blue. Saved corner, row-size, icon and tab-label choices are ignored.
        accentI = Look.savedAccent(if (ui.contains("accent3")) ui.getInt("accent3", 0) else null, null, null)
        compactUi = false
        textScale = Look.textScales[ui.getInt("textSize", 1).coerceIn(0, 2)]
        cornerStyle = 1
        listIcons = true
        tabLabels = true
    }

    internal inner class RingView(val done: Int, val total: Int, val arcColor: Int, val trackColor: Int, val txt: String, val textColor: Int) : View(this@MainActivity) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        init { contentDescription = "$done of $total" }
        override fun onMeasure(w: Int, h: Int) { setMeasuredDimension(dp(64), dp(64)) }
        override fun onDraw(c: android.graphics.Canvas) {
            val sw = dp(7).toFloat()
            val r = android.graphics.RectF(sw / 2, sw / 2, width - sw / 2, height - sw / 2)
            paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = sw; paint.strokeCap = android.graphics.Paint.Cap.ROUND
            paint.color = trackColor; c.drawArc(r, 0f, 360f, false, paint)
            paint.color = arcColor; c.drawArc(r, -90f, if (total <= 0) 0f else 360f * done / total, false, paint)
            paint.style = android.graphics.Paint.Style.FILL; paint.color = textColor; paint.textSize = dp(15) * drawnTextScale
            paint.textAlign = android.graphics.Paint.Align.CENTER; paint.typeface = Typeface.DEFAULT_BOLD
            c.drawText(txt, width / 2f, height / 2f + dp(5), paint)
        }
    }

    internal fun buildBottomBar(s: Settings, setupOpen: Int) {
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
                contentDescription = name + (if (on) ", " + getString(R.string.a11y_selected) else "") + (if (attention) ", " + getString(R.string.a11y_needs_attention) else "")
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
            if (on && bounceNext && !reducedMotion) {
                item.scaleX = 0.85f; item.scaleY = 0.85f
                item.animate().scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
            }
            bottomBar.addView(item, LinearLayout.LayoutParams(0, wrap, 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        bounceNext = false
    }

    internal val WHATS_NEW =
        "• A morning notification if the local model isn't running.\n" +
        "• History estimates what the local model saved you.\n" +
        "• Every page's sections can be moved, and Today warns you when the local model is off."

    /** Blocks per day as bars, with the day's initial under each. */
    internal inner class BarsView(val data: List<Pair<String, Int>>, val barColor: Int, val textColor: Int) : View(this@MainActivity) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        init {
            // TalkBack reads the numbers behind the bars: "Fri 3, Sat 0, …".
            contentDescription = data.joinToString(", ") { (d, v) ->
                (try { java.time.LocalDate.parse(d).dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault()) } catch (e: Throwable) { d }) + " " + v
            }
        }
        override fun onMeasure(w: Int, h: Int) { setMeasuredDimension(View.MeasureSpec.getSize(w), dp(130)) }
        override fun onDraw(c: android.graphics.Canvas) {
            val n = data.size.coerceAtLeast(1)
            val max = (data.maxOfOrNull { it.second } ?: 0).coerceAtLeast(1)
            val padL = dp(16).toFloat(); val gap = dp(8).toFloat()
            val bw = (width - 2 * padL - gap * (n - 1)) / n
            val base = height - dp(24).toFloat(); val top = dp(18).toFloat()
            paint.textSize = dp(11) * drawnTextScale; paint.textAlign = android.graphics.Paint.Align.CENTER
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

    /**
     * The clean-day calendar (SUITE-SPEC §10): a month grid, clean days in green, others muted, today outlined. A screen
     * reader hears one sentence for the whole grid ([Streaks.monthSummary]); each day's state is also said by its colour
     * AND its shape (clean days are filled, loosened ones get a dot), so colour is never the only sign.
     */
    internal inner class MonthGridView(val grid: List<List<app.focusfilter.core.Streaks.Cell?>>, summary: String) : View(this@MainActivity) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        init { contentDescription = summary; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES }
        private val cell get() = (width - dp(32)) / 7f
        override fun onMeasure(w: Int, h: Int) {
            val width = View.MeasureSpec.getSize(w)
            val c = (width - dp(32)) / 7f
            setMeasuredDimension(width, (dp(26) + c * grid.size + dp(8)).toInt())
        }
        override fun onDraw(c: android.graphics.Canvas) {
            val size = cell; val left = dp(16).toFloat(); val top = dp(26).toFloat()
            val scale = resources.configuration.fontScale.coerceIn(0.85f, 1.6f)
            paint.textAlign = android.graphics.Paint.Align.CENTER
            paint.textSize = dp(11) * scale
            paint.color = cSecondary
            val first = java.time.DayOfWeek.MONDAY
            for (i in 0 until 7) {
                val name = first.plus(i.toLong()).getDisplayName(java.time.format.TextStyle.NARROW, java.util.Locale.getDefault())
                c.drawText(name, left + size * i + size / 2, dp(16).toFloat(), paint)
            }
            paint.textSize = dp(13) * scale
            grid.forEachIndexed { row, week -> week.forEachIndexed { col, d ->
                if (d == null) return@forEachIndexed
                val cx = left + size * col + size / 2; val cy = top + size * row + size / 2
                val r = size * 0.42f
                paint.style = android.graphics.Paint.Style.FILL
                when (d.state) {
                    app.focusfilter.core.Streaks.Day.CLEAN -> { paint.color = cGreen; c.drawCircle(cx, cy, r, paint); paint.color = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
                    app.focusfilter.core.Streaks.Day.LOOSENED -> { paint.color = cFill; c.drawCircle(cx, cy, r, paint); paint.color = cSecondary; c.drawCircle(cx, cy + r * 0.62f, dp(2).toFloat(), paint); paint.color = cLabel }
                    app.focusfilter.core.Streaks.Day.NONE -> paint.color = cSecondary
                }
                val fm = paint.fontMetrics
                c.drawText(d.day.toString(), cx, cy - (fm.ascent + fm.descent) / 2, paint)
                if (d.today) {
                    paint.style = android.graphics.Paint.Style.STROKE; paint.strokeWidth = dp(2).toFloat(); paint.color = cLabel
                    c.drawCircle(cx, cy, r + dp(2), paint)
                    paint.style = android.graphics.Paint.Style.FILL
                }
            } }
        }
    }

    internal fun tickLive() {
        for ((tv, f) in live) try { val x = f(); if (tv.text.toString() != x) tv.text = x } catch (e: Throwable) { }
    }

    internal fun AlertDialog.Builder.display(): AlertDialog { val d = create(); d.show(); styleDialog(d); return d }
    internal fun <T : android.app.Dialog> T.display(): T { show(); styleDialog(this); return this }

    internal val panelColor get() = pal.panel

    /** Adds [v] to [card], with a hairline divider above it when it is not the first row. */
    internal fun LinearLayout.add(v: View): LinearLayout {
        if (childCount > 0) {
            addView(View(this@MainActivity).apply {
                setBackgroundColor(cSeparator)
                layoutParams = LinearLayout.LayoutParams(match, 1).apply { leftMargin = dp(16) }
            })
        }
        addView(v)
        return this
    }

    internal val REQ_EXPORT = 7101
    internal val REQ_IMPORT = 7102
    internal val REQ_RULES_IN = 7103
    internal val REQ_RULES_OUT = 7104
    internal val REQ_RULES_MERGE = 7105
    internal var pendingRulesExport: String? = null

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
                toast(getString(R.string.ui_focus_rules_json_saved))
                return
            }
            if (requestCode == REQ_EXPORT) {
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(Transfer.export(Store.get(this)).toByteArray(Charsets.UTF_8)) }
                toast(getString(R.string.ui_settings_saved_the_api_key_is))
            } else if (requestCode == REQ_IMPORT) {
                val text = contentResolver.openInputStream(uri)?.use { it.readBytes().take(200_000).toByteArray().toString(Charsets.UTF_8) } ?: ""
                val want = Transfer.read(text)
                if (want == null) { toast("That isn't a Focus Filter Suite settings file"); return }
                val cs = Transfer.changes(Store.get(this), want)
                if (cs.isEmpty()) { toast(getString(R.string.ui_nothing_to_change_these_settings_are)); return }
                AlertDialog.Builder(this, dialogTheme)
                    .setTitle("Import ${cs.size} change" + (if (cs.size == 1) "" else "s") + "?")
                    .setMessage(getString(R.string.ui_stricter_settings_apply_at_once_anything))
                    .setPositiveButton(getString(R.string.ui_import)) { _, _ ->
                        var done = 0; var queued = 0; var refused = 0
                        for (c in cs) when (Store.request(this, c)) {
                            is Outcome.Applied -> done++
                            is Outcome.Queued -> queued++
                            is Outcome.Rejected -> refused++
                            else -> {}
                        }
                        toast(getString(R.string.ui_imported_applied_waiting, done, queued) + (if (refused > 0) getString(R.string.ui_refused, refused) else ""))
                        render()
                    }
                    .setNegativeButton(getString(R.string.ui_cancel), null)
                    .display()
            }
        } catch (e: Exception) {
            toast(getString(R.string.ui_that_didn_t_work) + (e.message ?: e.javaClass.simpleName).take(60))
        }
    }

    // ---------------------------------------------------------------- rendering
    internal fun consented(): Boolean = getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean("disclosure_ok", false)

    internal fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (e: Exception) { "" }

    /** What the screen shows, boiled down: if it is unchanged there is no need to rebuild. */
    internal fun signature(): String =
        "${Store.get(this).hashCode()}|${Watchdog.isServiceEnabled(this)}|${Watchdog.debuggingOn(this)}|" +
            "${LockState.overlayGranted(this)}|${LockState.usageGranted(this)}|${MediaEnforcer.hasAccess(this)}|${DisplayDim.canWriteSecure(this)}|${DisplayDim.status(this)}|${AppReviewer.status(this)}|${AppReviewer.tagStatus(this)}|" +
            "${Clock.now() / 60_000}|$dark|${consented()}|${UsageStore.snapshot(this, Clock.now()).values.sum() / 60_000}"

    /** A finger is down: the screen isn't redrawn under it, so a tap is never lost to a background refresh. */
    internal var touching = false

    internal fun refreshIfChanged() {
        if (safeShown || touching) return
        val sig = try { signature() } catch (e: Throwable) { return }
        if (sig != lastSig) render()
    }

    /**
     * Google Play requires an in-app disclosure, with an explicit choice, before an app that is not an
     * accessibility tool asks for the Accessibility Service. Nothing else in the app is shown, and the
     * button that opens Accessibility settings does not exist, until this has been accepted.
     */
    internal val ACCESSIBILITY_TEXT =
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

    internal fun renderDisclosure() {
        bottomBar.visibility = View.GONE
        dockBar.visibility = View.GONE
        root.removeAllViews()
        curBody = null
        largeTitle(getString(R.string.ui_focus_filter_suite_2), getString(R.string.ui_before_you_continue))
        header(getString(R.string.ui_how_this_app_uses_accessibility))
        accessibilityCards()
        root.addView(pill(getString(R.string.ui_agree_and_continue)) {
            getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putBoolean("disclosure_ok", true).apply()
            render()
        })
        root.addView(pill(getString(R.string.ui_decline), filled = false) { finish() })
        footer(getString(R.string.ui_if_you_decline_the_app_closes))
        lastSig = signature()
    }

    internal var safeShown = false

    internal fun render() {
        safeShown = false
        live.clear()
        screenTimeCache = null
        loadLook()
        try {
            renderFull()
            a11yPass(root); a11yPass(bottomBar); a11yPass(dockBar)
        } catch (e: Throwable) {
            try { CrashLog.record(this, e) } catch (x: Throwable) { }
            renderSafe(e)
        }
    }

    /** What is shown when drawing the screen failed: the error, to copy, instead of the app closing. */
    internal fun renderSafe(e: Throwable) {
        safeShown = true
        bottomBar.visibility = View.GONE
        dockBar.visibility = View.GONE
        root.removeAllViews()
        curBody = null
        root.addView(label(getString(R.string.ui_something_went_wrong_drawing_this_screen), 22f, cLabel, true).apply { setPadding(dp(20), dp(24), dp(20), dp(8)) })
        root.addView(label(getString(R.string.ui_nothing_was_lost_and_blocking_keeps), 14f, cSecondary).apply { setPadding(dp(20), 0, dp(20), dp(12)) })
        val text = (CrashLog.last(this) ?: e.toString())
        root.addView(label(text, 11f).apply { setPadding(dp(20), dp(4), dp(20), dp(12)); typeface = Typeface.MONOSPACE; setTextIsSelectable(true) })
        root.addView(pill(getString(R.string.ui_copy_the_error)) {
            try {
                (getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Focus Filter Suite error", text))
                toast(getString(R.string.ui_copied_2))
            } catch (x: Exception) { toast(getString(R.string.ui_couldn_t_copy_select_the_text)) }
        })
        root.addView(pill(getString(R.string.ui_try_again), filled = false) { render() })
        root.addView(pill("Open Accessibility settings", filled = false) { startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS)) })
    }

    // ---------------------------------------------------------------- screens
    /** Which detail screen is open over the current tab; null means the tab itself. */
    internal var openScreen: String? = null
    internal var shownScreen: String? = null
    internal var returnScroll = 0

    internal fun uiPrefs() = getSharedPreferences("ui", Context.MODE_PRIVATE)
    internal fun rulesTab(): Int = uiPrefs().getInt("rulesTab", 0).coerceIn(0, 2)

    internal val screenTitles = linkedMapOf(
        "appearance" to Pair("settings", "Look"), "ai" to Pair("settings", "AI model and key"),
        "backup" to Pair("settings", "Backup and sharing"), "sync" to Pair("settings", "Sync"), "a11y" to Pair("settings", "How Accessibility is used"), "advanced" to Pair("settings", "Advanced"),
        "delays" to Pair("protection", "Delays"), "health" to Pair("protection", "Health checks"), "friend" to Pair("protection", "Friend code"),
        "ext" to Pair("protection", "Browser extension"), "permissions" to Pair("protection", "Permissions"), "owner" to Pair("protection", "Device owner"),
        "schedule" to Pair("rules", "Schedules"), "allow_sched" to Pair("rules", "Allowed on schedule"),
        "dim" to Pair("rules", "Screen"), "winddown" to Pair("rules", "Wind-down"), "media" to Pair("rules", "Music and video"),
        "review" to Pair("rules", "App review"), "blocked_ai" to Pair("rules", "Blocked by AI"), "blocked_you" to Pair("rules", "Blocked by you"),
        "ok_ai" to Pair("rules", "Approved by AI"), "ok_you" to Pair("rules", "Approved by you"),
        "month" to Pair("history", "Last 30 days")
    )

    internal fun open(id: String) {
        if (id !in screenTitles) return
        if (openScreen == null) returnScroll = scroll.scrollY
        openScreen = id
        render()
        scroll.scrollTo(0, 0)
    }

    internal fun closeScreen() {
        openScreen = null
        render()
        val y = returnScroll
        scroll.post { scroll.scrollTo(0, y) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (openScreen != null) closeScreen() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    internal fun goTab(tab: String, rules: Int? = null) {
        openScreen = null
        uiPrefs().edit().putString("page", tab).apply { if (rules != null) putInt("rulesTab", rules) }.apply()
        render()
        scroll.scrollTo(0, 0)
    }

    internal fun renderFull() {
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
        if (shownScreen != null && shownScreen != key && !reducedMotion) {
            root.alpha = 0f; root.translationX = dp(28) * slideDir.toFloat()
            root.animate().alpha(1f).translationX(0f).setDuration(180).start()
        } else { root.alpha = 1f; root.translationX = 0f }
        shownScreen = key
        lastSig = signature()
    }

    internal fun buildTab(s: Settings) {
        val now = Clock.now()
        drawn.clear()
        largeTitle(pages.first { it.first == page }.second, when (page) {
            "today" -> java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern(getString(R.string.ui_eeee_d_mmmm)))
            "rules" -> when (rulesTab()) { 0 -> getString(R.string.ui_tightening_is_instant_loosening_waits); 1 -> downtimeSubtitle(s, now); else -> getString(R.string.ui_new_apps_are_held_until_checked) }
            "protection" -> getString(R.string.ui_what_stops_you_undoing_your_rules)
            "history" -> getString(R.string.ui_what_was_blocked_and_why)
            else -> getString(R.string.ui_look_ai_and_backup)
        })
        when (page) {
            "today" -> pageToday(s)
            "rules" -> {
                root.addView(subTabs(listOf(getString(R.string.ui_written), getString(R.string.ui_downtime), getString(R.string.ui_apps)), rulesTab()) { i ->
                    slideDir = if (i > rulesTab()) 1 else -1
                    goTab("rules", i)
                }, LinearLayout.LayoutParams(match, wrap).apply { setMargins(dp(20), dp(4), dp(20), dp(8)) })
                when (rulesTab()) { 0 -> pageCommands(s); 1 -> pageDowntime(s); else -> pageApps(s) }
            }
            "protection" -> pageProtection(s)
            "history" -> pageHistory(s)
            else -> pageSettings(s)
        }
        arrange(if (page == "rules") listOf("rules", "downtime", "apps")[rulesTab()] else page)
    }

    internal fun buildScreen(id: String, s: Settings) {
        when (id) {
            "appearance" -> screenAppearance(s)
            "ai" -> screenAi(s)
            "backup" -> screenBackup(s)
            "sync" -> screenSync(s)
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
    internal val pageSections = linkedMapOf(
        "today" to ("Today" to listOf("hero" to "Status at a glance", "setup" to "Guided setup", "devices" to "All devices", "status" to "Status", "stats" to "Next downtime and blocks", "waiting" to "Waiting to apply", "partner" to "Waiting for the partner on other devices", "screen" to "Screen time today", "quick" to "Quick actions", "weekly" to "Weekly report (Sundays)")),
        "rules" to ("Rules: Written" to listOf("sessions" to "Focus sessions", "rules" to "Rules that are on", "paused" to "Paused rules", "foreign" to "Not on this device")),
        "downtime" to ("Rules: Downtime" to listOf("schedule" to "Schedule", "open" to "What stays open", "while" to "While it runs")),
        "apps" to ("Rules: Apps" to listOf("review" to "App review", "blocked" to "Blocked", "approved" to "Approved", "setup" to "Set up")),
        "protection" to ("Protection" to listOf("state" to "Checks", "phone" to "This device", "browser" to "Browsers", "partner" to "Partner", "harder" to "Making loosening harder")),
        "history" to ("History" to listOf("numbers" to "Today's numbers", "calendar" to "Clean days", "alldevices" to "This week, all devices", "week" to "Last 7 days", "recent" to "Recent blocks", "checked" to "Who checked", "more" to "More")),
        "settings" to ("Settings" to listOf("look" to "Look", "sync" to "Sync", "ai" to "AI", "data" to "Data", "help" to "Help")),
        "tabs" to ("Tabs along the bottom" to pages)
    )
    internal val drawn = ArrayList<Pair<String, List<View>>>()

    /** Midnight to midnight, with the downtime hours filled in. */
    internal inner class DayBar(val from: Int, val to: Int) : View(this@MainActivity) {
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

    // ---------------------------------------------------------------- full-screen pages (long reading, lists, the editor)

    /**
     * A page that slides up over the app, with a title bar. [body] scrolls unless [scrolls] is off (the editor fills
     * the screen itself). [onBack] replaces closing, so unsaved text can be asked about first.
     */
    internal fun page(title: String, left: String = "Done", right: String? = null, onRight: (() -> Unit)? = null, scrolls: Boolean = true, onBack: (() -> Unit)? = null): Page {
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
            outer.animate().translationY(dp(56).toFloat()).alpha(0f).setDuration(if (reducedMotion) 0L else 160L).withEndAction { try { dlg.dismiss() } catch (e: Throwable) { } }.start()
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
        outer.animate().translationY(0f).alpha(1f).setDuration(if (reducedMotion) 0L else 220L).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        return Page(dlg, body) { close() }
    }

    internal fun LinearLayout.pageHeading(text: String) =
        addView(label(text, 13f, cSecondary, true).apply { setPadding(dp(22), dp(16), dp(22), dp(4)) })

    internal fun LinearLayout.pageCard(): LinearLayout {
        val c = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL; background = fill(cCard, 16); clipToOutline = true }
        addView(c, LinearLayout.LayoutParams(match, wrap).apply { setMargins(dp(16), dp(4), dp(16), dp(4)) })
        return c
    }

    internal fun LinearLayout.pageText(text: String, color: Int = cLabel, size: Float = 15f) =
        pageCard().addView(label(text, size, color).apply { setPadding(dp(16), dp(14), dp(16), dp(14)); setLineSpacing(dp(3).toFloat(), 1f); setTextIsSelectable(true) })


    /** Things that live only on the phone or only in the accounts about to be removed. Ticks are remembered; the app can't check any of them. */
    internal val backupItems = listOf(
        "Google Fit or Health: turn on syncing to Health Connect, and export with Google Takeout",
        "WhatsApp and other chat apps: make a chat backup (and check it finished)",
        "Photos and files that are only on this phone",
        "Authenticator apps and codes: move them or save the backup codes",
        "Anything else saved only on the phone (notes, game progress, offline maps)"
    )
    // ---------------------------------------------------------------- first run, templates, friend code, reliability
    internal var firstRunShown = false

}
