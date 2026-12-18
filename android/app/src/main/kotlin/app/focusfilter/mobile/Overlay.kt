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
            setColor(if (filled) D.accent else D.line)
            cornerRadius = dp(8).toFloat()
        }
        setPadding(dp(28), dp(14), dp(28), dp(14))
        setOnClickListener { onClick() }
    }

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
        textSize = 72f
        typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
        setTextColor(D.text)
        gravity = Gravity.CENTER
        val view = this
        val tick = object : Runnable {
            override fun run() {
                val t = ((until - Clock.now()) / 1000L).coerceAtLeast(0L)
                val h = t / 3600; val m = t % 3600 / 60; val sec = t % 60
                view.text = if (h >= 48) "${h / 24}d ${h % 24}h" else if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
                if (t > 0) view.postDelayed(this, 1000L)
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
            text = heading.uppercase()
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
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

    fun show(title: String, message: String, actions: List<Pair<String, () -> Unit>> = emptyList(), ask: ((String) -> Unit)? = null, boxTitle: String = "Why this is blocked", iconPkg: String? = null, until: Long? = null) {
        // The wording can change every minute (a countdown); when only that changed, update the text in place so the screen doesn't flicker or lose a tapped answer.
        val key = title + "\u0000" + actions.joinToString("\u0001") { it.first } + (if (ask != null) "\u0002ask" else "")
        if (root != null && key == shownKey) { msgView?.text = message; return }
        hide()
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            isClickable = true // swallow touches so nothing underneath can be tapped
        }
        val style = try { ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getInt("blockStyle", 0) } catch (e: Throwable) { 0 }
        // "Minimal (plain black)" is black by choice; the other styles use the suite's dark background.
        layout.setBackgroundColor(if (style == 1) SuiteColors.BLACK else D.background)
        val appIcon = try { if (iconPkg != null && style != 1) ctx.packageManager.getApplicationIcon(iconPkg) else null } catch (e: Throwable) { null }
        if (style == 2) {
            val circle = android.view.View(ctx).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor((D.accent and 0x00FFFFFF) or 0x55000000) } }
            layout.addView(circle, LinearLayout.LayoutParams(dp(110), dp(110)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(8) })
            breathing = android.animation.ValueAnimator.ofFloat(0.7f, 1.15f).apply {
                duration = 4000L; repeatMode = android.animation.ValueAnimator.REVERSE; repeatCount = android.animation.ValueAnimator.INFINITE
                addUpdateListener { circle.scaleX = it.animatedValue as Float; circle.scaleY = it.animatedValue as Float }
                start()
            }
            layout.addView(TextView(ctx).apply { text = "Breathe in… and out…"; textSize = 13f; setTextColor(D.muted); gravity = Gravity.CENTER })
        } else if (style == 1) {
            // plain black: no icon, no emoji
        } else if (appIcon != null) {
            layout.addView(android.widget.ImageView(ctx).apply { setImageDrawable(appIcon) },
                LinearLayout.LayoutParams(dp(72), dp(72)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        }
        layout.addView(TextView(ctx).apply {
            this.text = title
            textSize = 28f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(D.text)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(8))
        })
        if (until != null) layout.addView(countdownView(until))
        val box = whyBox(boxTitle, message)
        msgView = box.getChildAt(1) as? TextView
        layout.addView(box)
        noteView()?.let { layout.addView(it) }
        if (ask != null) {
            val q = TextView(ctx).apply {
                text = "Why did you open this?"
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(D.text)
                gravity = Gravity.CENTER
                setPadding(0, dp(24), 0, dp(8))
            }
            layout.addView(q)
            val rows = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            fun chip(label: String) = Button(ctx).apply {
                text = label
                isAllCaps = false
                textSize = 14f
                setTextColor(D.text)
                background = GradientDrawable().apply { setColor(D.line); cornerRadius = dp(18).toFloat() }
                setPadding(dp(16), dp(6), dp(16), dp(6))
                minHeight = 0; minimumHeight = 0
                setOnClickListener {
                    try { ask(label) } catch (e: Throwable) { }
                    layout.removeView(rows)
                    q.text = "Noted: $label. It stays blocked."
                    q.setTypeface(null, Typeface.NORMAL)
                    q.setTextColor(D.muted)
                }
            }
            val choices = listOf("Bored", "Habit", "Stressed", "Need it for something", "Just checking")
            choices.chunked(3).forEach { rowChoices ->
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
                rowChoices.forEach { c -> row.addView(chip(c), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }) }
                rows.addView(row)
            }
            layout.addView(rows)
        }
        val lpBtn = {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(16)
            }
        }
        actions.forEachIndexed { i, a -> layout.addView(pill(a.first, i == 0, a.second), lpBtn().apply { if (i == 0) topMargin = dp(28) }) }
        layout.addView(pill("Go to home screen", actions.isEmpty(), goHome), lpBtn().apply { if (actions.isEmpty()) topMargin = dp(28) })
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
