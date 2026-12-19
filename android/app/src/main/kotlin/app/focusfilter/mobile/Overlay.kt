package app.focusfilter.mobile

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import app.focusfilter.core.SuiteColors
import app.focusfilter.core.Look
import app.focusfilter.core.Durations

/**
 * The full-screen block screen. [windowType] is TYPE_ACCESSIBILITY_OVERLAY when the accessibility service draws it,
 * and TYPE_APPLICATION_OVERLAY ("Display over other apps") when the lock service draws it with the service off.
 * [goHome] is what the plain "Go to home screen" button does; [show] can add more buttons above it.
 */
/** The block screens are always drawn in the suite's dark colours. */
private val D = SuiteColors.DARK

class BlockOverlay(
    private val ctx: Context,
    private val windowType: Int,
    private val goHome: () -> Unit
) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: android.view.View? = null
    private var msgView: TextView? = null
    private var reasonView: TextView? = null

    /** The reason line: the first paragraph of the explanation (the rest is behind Why). */
    private fun reasonOf(message: String): String = message.trim().substringBefore("\n\n").trim()

    /** "Why did you open this?": one tap, noted for the weekly report. It never unblocks anything. */
    private fun askView(ask: (String) -> Unit): LinearLayout {
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val q = TextView(ctx).apply {
            text = "Why did you open this?"
            textSize = Look.BODY
            setTextColor(D.text)
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(8))
        }
        col.addView(q)
        val rows = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        fun chip(label: String) = Button(ctx).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            setTextColor(D.text)
            background = GradientDrawable().apply { setColor(D.line); cornerRadius = dp(99).toFloat() }
            setPadding(dp(16), dp(6), dp(16), dp(6))
            minHeight = 0; minimumHeight = 0
            setOnClickListener {
                try { ask(label) } catch (e: Throwable) { }
                col.removeView(rows)
                q.text = "Noted: $label. It stays blocked."
                q.setTextColor(D.muted)
            }
        }
        listOf("Bored", "Habit", "Stressed", "Need it for something", "Just checking").chunked(3).forEach { rowChoices ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            rowChoices.forEach { c -> row.addView(chip(c), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }) }
            rows.addView(row)
        }
        col.addView(rows)
        return col
    }
    private var breathing: android.animation.ValueAnimator? = null
    private var shownKey: String? = null
    val isShown get() = root != null

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    /** The content sits in a scroll view, so a long reason or a row of choices never pushes the buttons off the screen. */
    private fun host(layout: LinearLayout): android.widget.ScrollView = android.widget.ScrollView(ctx).apply {
        setBackgroundColor((layout.background as? android.graphics.drawable.ColorDrawable)?.color ?: D.background)
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        isClickable = true
        addView(layout, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun pill(label: String, filled: Boolean, onClick: () -> Unit) = Button(ctx).apply {
        text = label
        isAllCaps = false
        textSize = 17f
        setTextColor(D.text)
        background = GradientDrawable().apply {
            setColor(if (filled) accent() else D.line)
            cornerRadius = dp(Look.CONTROL_RADIUS).toFloat()
        }
        setPadding(dp(28), dp(14), dp(28), dp(14))
        setOnClickListener { onClick() }
    }

    /** The accent chosen under Look, in its dark shade (the block screen is always dark). */
    private fun accent(): Int = try {
        Look.accentColor(ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getInt("accent3", 0), true)
    } catch (e: Throwable) { D.accent }

    /** The line you wrote for yourself (Settings → Personal), shown on the block screen. */
    private fun noteView(): TextView? {
        val note = try { ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getString("note", "") ?: "" } catch (e: Throwable) { "" }
        if (note.isBlank()) return null
        return TextView(ctx).apply {
            text = "“" + note.trim() + "”"
            textSize = 16f
            setTypeface(typeface, Typeface.ITALIC)
            setTextColor(D.text)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(18), dp(8), 0)
        }
    }

    /** Time left, large and thin, counting down like the lock screen on the Mac. */
    private fun countdownView(until: Long): TextView = TextView(ctx).apply {
        textSize = Look.TITLE
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(0, dp(14), 0, 0)
        fontFeatureSettings = "tnum"
        setTextColor(D.text)
        gravity = Gravity.CENTER
        val view = this
        val tick = object : Runnable {
            override fun run() {
                val left = (until - Clock.now()).coerceAtLeast(0L)
                view.text = Durations.format(left)
                if (left > 0) view.postDelayed(this, 1000L)
            }
        }
        tick.run()
    }

    /** The reason, in a box of its own under a small heading. */
    private fun whyBox(heading: String, message: String): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { setColor(D.surface); cornerRadius = dp(14).toFloat() }
        setPadding(dp(18), dp(14), dp(18), dp(14))
        addView(TextView(ctx).apply {
            text = heading
            textSize = Look.CAPTION
            setTextColor(D.muted)
            setPadding(0, 0, 0, dp(6))
        })
        addView(TextView(ctx).apply {
            text = message
            textSize = 16f
            setTextColor(D.text)
        })
    }

    /**
     * The `intent` prompt: pick what you are here for and for how long, then Start. [headline] says whether this is the
     * first ask or the time is up. Nothing here lets a blocked app through; it only starts a timed session.
     */
    /** A `pause` command: a countdown before the app opens. Continue only works once it reaches zero. */
    fun showPause(headline: String, rule: String, seconds: Int, onContinue: () -> Unit) {
        val key = "pause\u0000$headline\u0000$rule"
        if (root != null && key == shownKey) return
        hide()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(D.background)
            setPadding(dp(32), dp(32), dp(32), dp(32))
            isClickable = true
        }
        layout.addView(TextView(ctx).apply {
            text = headline
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(D.text)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        })
        layout.addView(whyBox("Your rule", rule))
        noteView()?.let { layout.addView(it) }
        val count = TextView(ctx).apply { text = "$seconds"; textSize = 96f; typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL); fontFeatureSettings = "tnum"; setTextColor(D.text); gravity = Gravity.CENTER; setPadding(0, dp(18), 0, dp(6)) }
        layout.addView(count)
        var ready = false
        val cont = pill("Continue", true) { }
        cont.alpha = 0.4f
        cont.setOnClickListener { if (ready) { hide(); onContinue() } }
        layout.addView(cont, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        layout.addView(pill("Go to home screen", false, goHome), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, windowType,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.OPAQUE
        )
        val hostP = host(layout)
        try { wm.addView(hostP, lp); root = hostP; shownKey = key } catch (e: Exception) { root = null; shownKey = null; return }
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        var left = seconds
        val tick = object : Runnable {
            override fun run() {
                if (root !== hostP) return
                left--
                if (left > 0) { count.text = "$left"; h.postDelayed(this, 1000) } else { count.text = "✓"; cont.alpha = 1f; ready = true }
            }
        }
        h.postDelayed(tick, 1000)
    }

    fun showIntent(headline: String, rule: String, purposes: List<String>, minutes: List<Int>, onStart: (String, Int) -> Unit) {
        val key = "intent\u0000$headline\u0000$rule"
        if (root != null && key == shownKey) return
        hide()
        var purpose: String? = null
        var mins: Int? = null
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(D.background)
            setPadding(dp(32), dp(32), dp(32), dp(32))
            isClickable = true
        }
        layout.addView(TextView(ctx).apply {
            text = headline
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(D.text)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        })
        layout.addView(whyBox("Your rule", rule))
        val start = pill("Start", true) { }
        fun refresh() { start.alpha = if (purpose != null && mins != null) 1f else 0.4f }
        fun chips(labels: List<String>, pick: (Int) -> Unit): LinearLayout {
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            val all = ArrayList<Button>()
            labels.chunked(2).forEach { rowLabels ->
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
                rowLabels.forEach { l ->
                    val i = labels.indexOf(l)
                    val b = Button(ctx).apply {
                        text = l; isAllCaps = false; textSize = 14f; setTextColor(D.text)
                        minHeight = 0; minimumHeight = 0
                        setPadding(dp(16), dp(6), dp(16), dp(6))
                    }
                    fun paint(sel: Boolean) { b.background = GradientDrawable().apply { setColor(if (sel) D.accent else D.line); cornerRadius = dp(18).toFloat() } }
                    paint(false)
                    b.setOnClickListener { pick(i); all.forEach { x -> x.background = GradientDrawable().apply { setColor(D.line); cornerRadius = dp(18).toFloat() } }; paint(true); refresh() }
                    all.add(b)
                    row.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
                }
                col.addView(row)
            }
            return col
        }
        layout.addView(TextView(ctx).apply { text = "What are you here for?"; textSize = 16f; setTypeface(typeface, Typeface.BOLD); setTextColor(D.text); gravity = Gravity.CENTER; setPadding(0, dp(20), 0, dp(6)) })
        layout.addView(chips(purposes) { purpose = purposes[it] })
        layout.addView(TextView(ctx).apply { text = "For how long?"; textSize = 16f; setTypeface(typeface, Typeface.BOLD); setTextColor(D.text); gravity = Gravity.CENTER; setPadding(0, dp(14), 0, dp(6)) })
        layout.addView(chips(minutes.map { "$it min" }) { mins = minutes[it] })
        start.setOnClickListener { val p0 = purpose; val m0 = mins; if (p0 != null && m0 != null) { hide(); onStart(p0, m0) } }
        refresh()
        layout.addView(start, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(22) })
        layout.addView(pill("Go to home screen", false, goHome), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, windowType,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.OPAQUE
        )
        val hostI = host(layout)
        try { wm.addView(hostI, lp); root = hostI; shownKey = key } catch (e: Exception) { root = null; shownKey = null }
    }

    /**
     * The block screen (SUITE-SPEC §8), the same on all three apps: the suite's dark background (pure black if chosen
     * under Look), centred: the app's icon, the headline, the reason in muted body text, time left in title size with
     * tabular digits, then Go back (primary) and Why (secondary), and one quiet link, Ask for more time, which opens
     * the app where a loosening request waits its delay as usual. Why shows the whole explanation, and the "why did you
     * open this?" choices. Repair actions (the lock service's) show as extra buttons.
     */
    fun show(title: String, message: String, actions: List<Pair<String, () -> Unit>> = emptyList(), ask: ((String) -> Unit)? = null, boxTitle: String = "Why this is blocked", iconPkg: String? = null, until: Long? = null, askMore: (() -> Unit)? = null) {
        // The wording can change every minute (a countdown); when only that changed, update the text in place so the screen doesn't flicker or lose a tapped answer.
        val key = title + "\u0000" + actions.joinToString("\u0001") { it.first } + (if (ask != null) "\u0002ask" else "")
        if (root != null && key == shownKey) { msgView?.text = message; reasonView?.text = reasonOf(message); return }
        hide()
        val pureBlack = try { ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean("pureBlack", false) } catch (e: Throwable) { false }
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            isClickable = true // swallow touches so nothing underneath can be tapped
            setBackgroundColor(if (pureBlack) SuiteColors.BLACK else D.background)
        }
        val appIcon = try { if (iconPkg != null) ctx.packageManager.getApplicationIcon(iconPkg) else null } catch (e: Throwable) { null }
        layout.addView(android.widget.ImageView(ctx).apply {
            if (appIcon != null) setImageDrawable(appIcon) else { setImageResource(R.drawable.ic_r_lock); setColorFilter(D.muted) }
        }, LinearLayout.LayoutParams(dp(64), dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        layout.addView(TextView(ctx).apply {
            this.text = title
            textSize = Look.HEADLINE
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(D.text)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(6))
        })
        val reason = TextView(ctx).apply {
            text = reasonOf(message)
            textSize = Look.BODY
            setTextColor(D.muted)
            gravity = Gravity.CENTER
        }
        reasonView = reason
        layout.addView(reason)
        if (until != null) layout.addView(countdownView(until))
        val lpBtn = { top: Int -> LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) } }
        // Go back: a section block's own "Continue" (to a safe tab) when there is one, otherwise the home screen.
        val back = actions.firstOrNull { it.first == "Continue" }?.second ?: goHome
        layout.addView(pill("Go back", true, back), lpBtn(28))
        for (a in actions) if (a.first != "Continue") layout.addView(pill(a.first, false, a.second), lpBtn(10))
        // Why: the whole explanation, and the "why did you open this?" choices, shown in place.
        val why = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = android.view.View.GONE }
        val box = whyBox(boxTitle, message)
        msgView = box.getChildAt(1) as? TextView
        why.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        if (ask != null) why.addView(askView(ask))
        layout.addView(pill("Why", false) { why.visibility = if (why.visibility == android.view.View.VISIBLE) android.view.View.GONE else android.view.View.VISIBLE }, lpBtn(10))
        layout.addView(why)
        if (askMore != null) layout.addView(TextView(ctx).apply {
            text = "Ask for more time"
            textSize = Look.CAPTION
            setTextColor(D.muted)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(18), dp(12), dp(12))
            isClickable = true
            setOnClickListener { askMore() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_HORIZONTAL })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            windowType,
            // Not focusable: the block screen never becomes the "active window", so the app underneath stays the one being read.
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.OPAQUE
        )
        try {
            val hostS = host(layout)
            wm.addView(hostS, lp)
            root = hostS
            shownKey = key
        } catch (e: Exception) {
            root = null
            shownKey = null
        }
    }

    fun hide() {
        val r = root ?: return
        try {
            wm.removeView(r)
        } catch (e: Exception) {
            // already gone
        }
        root = null
        msgView = null
        reasonView = null
        breathing?.cancel(); breathing = null
        shownKey = null
    }
}


/**
 * A cover over one rectangle of the screen (the public part of Snapchat's Stories page), drawn by the accessibility
 * service. It swallows touches, so nothing underneath can be tapped, and is moved as the page scrolls.
 */
class RegionCover(private val ctx: Context, private val windowType: Int) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: TextView? = null
    private var lp: WindowManager.LayoutParams? = null
    val isShown get() = view != null

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun show(left: Int, top: Int, right: Int, bottom: Int, message: String) {
        val w = (right - left).coerceAtLeast(1)
        val h = (bottom - top).coerceAtLeast(1)
        val existing = view
        val params = lp
        if (existing != null && params != null) {
            if (params.x != left || params.y != top || params.width != w || params.height != h) {
                params.x = left; params.y = top; params.width = w; params.height = h
                try { wm.updateViewLayout(existing, params) } catch (e: Exception) { hide() }
            }
            return
        }
        val v = TextView(ctx).apply {
            text = message
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(D.muted)
            gravity = Gravity.CENTER
            setBackgroundColor(D.background)
            setPadding(dp(24), dp(24), dp(24), dp(24))
            isClickable = true
        }
        val p = WindowManager.LayoutParams(
            w, h, windowType,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.OPAQUE
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = left
            y = top
        }
        try {
            wm.addView(v, p)
            view = v
            lp = p
        } catch (e: Exception) {
            view = null
            lp = null
        }
    }

    fun hide() {
        val v = view ?: return
        try { wm.removeView(v) } catch (e: Exception) { }
        view = null
        lp = null
    }
}
