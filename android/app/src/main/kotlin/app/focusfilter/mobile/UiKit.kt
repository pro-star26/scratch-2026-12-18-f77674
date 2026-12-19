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

// Shared UI helpers for MainActivity's tabs: rows, cards, headers, help text, dialogs.
// These are extension functions on MainActivity, split out of it with no change in behaviour.

// ---------------------------------------------------------------- small building blocks
internal fun MainActivity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

/** A status message in the one status bar (SUITE-SPEC §8), with no action. No toasts. */
internal fun MainActivity.toast(s: String) = showNotice(s, null, null)

internal fun MainActivity.label(s: String, size: Float, color: Int = cLabel, medium: Boolean = false): TextView =
    TextView(this).apply {
        text = s
        textSize = size * textScale
        setTextColor(color)
        if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

internal fun MainActivity.fill(color: Int, radiusDp: Int, oval: Boolean = false): GradientDrawable =
    GradientDrawable().apply {
        // SUITE-SPEC §8 radii: cards 14, controls 10, chips fully round (asked for with a radius of 99 or more).
        if (oval) shape = GradientDrawable.OVAL else cornerRadius = dp(when {
            radiusDp <= 0 -> 0
            radiusDp >= 99 -> 999
            radiusDp >= Look.CARD_RADIUS -> Look.CARD_RADIUS
            else -> Look.CONTROL_RADIUS
        }).toFloat()
        setColor(color)
    }

internal fun MainActivity.pressable(v: View) {
    val tv = TypedValue()
    if (theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true) && Build.VERSION.SDK_INT >= 23) {
        v.foreground = getDrawable(tv.resourceId)
    }
}

internal fun MainActivity.largeTitle(s: String, sub: String?) {
    curBody = null
    root.addView(label(s, Look.TITLE, cLabel).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(20), dp(8), dp(20), 0)
    })
    if (sub != null) root.addView(label(sub, 15f, cSecondary).apply { setPadding(dp(20), dp(2), dp(20), dp(4)) })
}

internal fun MainActivity.launcherApps(): List<Pair<String, String>> = try {
    packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
        .filter { it.first != packageName }.distinctBy { it.first }
} catch (e: Throwable) { emptyList() }

internal fun MainActivity.fmtMs(ms: Long): String = Durations.format(ms)

/** Foreground time per app since midnight, from Android's usage stats (needs Usage access). */
internal fun MainActivity.screenTimeToday(): Map<String, Long> {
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

internal fun MainActivity.usageRow(pkg: String, ms: Long, max: Long): View = rowShell { appDetails(pkg) }.apply {
    appIconFor(pkg, 30)?.let { ic -> addView(android.widget.ImageView(this@usageRow).apply { setImageDrawable(ic) }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(12) }) }
    addView(grow(LinearLayout(this@usageRow).apply {
        orientation = LinearLayout.VERTICAL
        addView(label(appLabel(pkg) ?: pkg, 15f, cLabel, true))
        addView(BarView(ms.toFloat() / max.coerceAtLeast(1L), accentOf("history"), cFill), LinearLayout.LayoutParams(match, dp(6)).apply { topMargin = dp(5) })
    }))
    addView(label(fmtMs(ms), 14f, cSecondary).apply { setPadding(dp(12), 0, 0, 0) })
}

/** A small bar above the tabs: what just happened and one action (for a queued change, Cancel). */
/**
 * The one status bar (SUITE-SPEC §8), where a Snackbar sits: a message and at most one action (Undo or Cancel). A new
 * message replaces the one showing. It goes after a few seconds, or longer when it has an action to take.
 */
internal fun MainActivity.showNotice(text: String, action: String?, onAction: (() -> Unit)?) {
    if (text.isBlank()) return
    noticeBar.removeAllViews()
    noticeBar.background = fill(if (dark) pal.line else pal.text, Look.CONTROL_RADIUS)
    noticeBar.setPadding(dp(16), dp(6), dp(8), dp(6))
    val fg = if (dark) pal.text else pal.surface
    noticeBar.addView(label(text, 14f, fg).apply { setPadding(0, dp(8), dp(8), dp(8)) }, LinearLayout.LayoutParams(0, wrap, 1f))
    if (action != null && onAction != null) noticeBar.addView(label(action, 14f, Look.accentColor(accentI, !dark), true).apply {
        setPadding(dp(14), dp(10), dp(14), dp(10)); isClickable = true
        setOnClickListener { noticeBar.visibility = View.GONE; onAction() }
    })
    noticeBar.visibility = View.VISIBLE
    noticeHide?.let { handler.removeCallbacks(it) }
    val r = Runnable { noticeBar.visibility = View.GONE }
    noticeHide = r
    handler.postDelayed(r, if (action != null) 8000L else 4000L)
}

/** Distinct feedback: a firm tick when something applied now, a light one when it was queued, a reject buzz when refused. */
internal fun MainActivity.haptic(kind: Int) {
    try {
        val c = when (kind) {
            0 -> if (Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.CONFIRM else android.view.HapticFeedbackConstants.KEYBOARD_TAP
            1 -> android.view.HapticFeedbackConstants.CLOCK_TICK
            else -> if (Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.REJECT else android.view.HapticFeedbackConstants.LONG_PRESS
        }
        container.performHapticFeedback(c)
    } catch (e: Throwable) { }
}

internal fun MainActivity.appIconFor(pkg: String?, sizeDp: Int): android.graphics.drawable.Drawable? {
    if (pkg.isNullOrEmpty()) return null
    return try {
        val d = packageManager.getApplicationIcon(pkg)
        val copy = d.constantState?.newDrawable()?.mutate() ?: d
        copy.setBounds(0, 0, dp(sizeDp), dp(sizeDp))
        copy
    } catch (e: Throwable) { null }
}

/** An empty state (SUITE-SPEC §8): one sentence, and one button that opens the matching editor. No templates. */
internal fun MainActivity.emptyRow(sentence: String, button: String? = null, onClick: (() -> Unit)? = null): View = rowShell().apply {
    orientation = LinearLayout.VERTICAL
    gravity = Gravity.CENTER_HORIZONTAL
    setPadding(dp(16), dp(18), dp(16), dp(14))
    addView(label(sentence, Look.BODY, cSecondary).apply { gravity = Gravity.CENTER })
    if (button != null && onClick != null) addView(label(button, Look.BODY, cBlue, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(44); setPadding(dp(16), dp(10), dp(16), 0)
        isClickable = true; setOnClickListener { onClick() }
    })
}

/** Drag a row sideways: right does [onRight], left does [onLeft], once it passes a threshold. A plain tap still opens the row. */
internal fun MainActivity.swipeable(v: View, onRight: () -> Unit, onLeft: () -> Unit) {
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

internal fun MainActivity.styleDialog(d: android.app.Dialog) {
    try {
        d.window?.setBackgroundDrawable(android.graphics.drawable.InsetDrawable(fill(cCard, 22), dp(12)))
        if (d is AlertDialog) for (b in intArrayOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) d.getButton(b)?.setTextColor(cBlue)
    } catch (e: Throwable) { }
}

internal fun MainActivity.mix(a: Int, b: Int, t: Float): Int {
    fun ch(sh: Int) = (((a shr sh) and 255) * (1f - t) + ((b shr sh) and 255) * t).toInt().coerceIn(0, 255)
    return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

internal fun MainActivity.relAll(): Boolean = getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean("relAll", false)

internal fun MainActivity.tint(c: Int): Int = (c and 0x00FFFFFF) or ((if (dark) 0x26 else 0x22) shl 24)

/** One accent for the whole app; green, orange and red are kept for meaning (fine, careful, stop). */
@Suppress("UNUSED_PARAMETER")
internal fun MainActivity.accentOf(id: String): Int = cBlue

/**
 * Help text: one plain sentence, then "More" for the rest (SUITE-SPEC §8). A one-sentence note shows as it is; a longer
 * one shows its first sentence with "More ›", which opens the rest. It goes exactly where it is called. (It used to be
 * moved onto the info icon of whatever heading sat above the last card, which could file a note under another
 * section's heading, or drop it, so an icon could open the wrong text or none.)
 */
internal fun MainActivity.footer(s: String, color: Int = cSecondary) {
    val host = curBody ?: root
    val (first, rest) = HelpText.split(s)
    if (rest.isEmpty()) {
        host.addView(label(s, 13f, color).apply { setPadding(dp(22), dp(6), dp(22), dp(2)) })
        return
    }
    val title = (lastHeader?.getChildAt(0) as? TextView)?.text?.toString()?.takeIf { it.isNotBlank() } ?: getString(R.string.ui_more)
    host.addView(moreLine(first, color) { showHelp(title, s) })
}

/** Help from [HelpTexts] by key, where it is called: its first sentence and "More ›". */
internal fun MainActivity.help(key: String) {
    val e = HelpTexts.entry(key) ?: return
    val (first, _) = HelpText.split(e.text)
    (curBody ?: root).addView(moreLine(first, cSecondary) { showHelp(e.title, e.text) })
}

/** "First sentence.  More ›": the whole line is the tap target. */
internal fun MainActivity.moreLine(first: String, color: Int, onMore: () -> Unit): View =
    label("", 13f, color).apply {
        val more = getString(R.string.ui_more_2)
        text = android.text.SpannableString(first + more).apply {
            setSpan(android.text.style.ForegroundColorSpan(cBlue), first.length, first.length + more.length, 0)
        }
        setPadding(dp(22), dp(6), dp(22), dp(6)); minHeight = dp(40)
        contentDescription = getString(R.string.ui_more_3, first)
        isClickable = true; setOnClickListener { onMore() }
    }

/** The help icon (ic_r_help) used on headings: a 48dp target that always opens [showHelp]. */
internal fun MainActivity.helpIcon(title: String, text: () -> String): View = android.widget.FrameLayout(this).apply {
    tag = "help"
    minimumWidth = dp(48); minimumHeight = dp(48)
    contentDescription = "Help: $title"
    isClickable = true; isFocusable = true
    pressable(this)
    setOnClickListener { showHelp(title, text()) }
    addView(android.widget.ImageView(this@helpIcon).apply { setImageResource(R.drawable.ic_r_help); setColorFilter(cBlue) },
        android.widget.FrameLayout.LayoutParams(dp(20), dp(20)).apply { gravity = Gravity.CENTER })
}

/** One sentence, with More for the rest. Never a dead tap: with no text, or if the dialog can't open, it says so. */
internal fun MainActivity.showHelp(title: String, text: String) {
    val body = text.trim().ifEmpty { getString(R.string.ui_no_help_is_written_for_this) }
    val (first, rest) = HelpText.split(body)
    try {
        if (isFinishing || isDestroyed) return
        val b = AlertDialog.Builder(this, dialogTheme).setTitle(title).setMessage(first).setPositiveButton(getString(R.string.ui_ok), null)
        if (rest.isNotEmpty()) b.setNeutralButton(getString(R.string.ui_more)) { _, _ -> showText(title, body) }
        b.display()
    } catch (e: Throwable) {
        try { CrashLog.record(this, e) } catch (x: Throwable) { }
        toast(first)
    }
}

/** Pills that wrap onto as many lines as needed, so a long list of apps takes a few lines, not a screen. */
internal fun MainActivity.chipCard(chips: List<Triple<String, Int, () -> Unit>>, iconPkgs: List<String?> = emptyList()) {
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

internal fun MainActivity.appChips(pkgs: List<String>, addText: String, onTap: (String, String) -> Unit, onAdd: () -> Unit, keepMissing: Boolean = false, note: (String) -> String? = { null }) {
    val items = (if (keepMissing) pkgs else present(pkgs)).map { (appLabel(it)?.takeIf { _ -> isInstalled(it) } ?: "$it (not installed)") to it }.sortedBy { it.first.lowercase() }
    val chips = items.map { (name, pkg) -> val n = note(pkg); Triple(if (n != null) "$name · $n" else "$name  ✕", if (n != null) cOrange else cLabel, { onTap(pkg, name) }) }
    if (items.isEmpty()) {
        val c = card()
        c.add(emptyRow("Nothing here yet.", addText) { onAdd() })
        return
    }
    val icons: List<String?> = items.map { it.second } + listOf<String?>(null)
    chipCard(chips + Triple("+ $addText", cBlue, onAdd), icons)
}

internal fun MainActivity.confirm(title: String, message: String?, yes: String, run: () -> Unit) {
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(title)
        .apply { if (message != null) setMessage(message) }
        .setPositiveButton(yes) { _, _ -> run() }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.card(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = fill(cCard, 16)
    clipToOutline = true
    layoutParams = LinearLayout.LayoutParams(match, wrap).apply { val m = if (curBody != null) 4 else 16; setMargins(dp(m), dp(4), dp(m), dp(4)) }
    (curBody ?: root).addView(this)
    lastCard = this
}

internal fun MainActivity.rowShell(onClick: (() -> Unit)? = null): LinearLayout = LinearLayout(this).apply {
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

internal fun MainActivity.grow(v: View): View {
    v.layoutParams = LinearLayout.LayoutParams(0, wrap, 1f)
    return v
}

/** "Title ........ value ›", or the value under the title when the two don't fit on one line. */
internal fun MainActivity.valueRow(title: String, value: String, valueColor: Int = cSecondary, onClick: (() -> Unit)? = null): View =
    rowShell(onClick).apply {
        if (value.length > 20 || (title.length + value.length) * textScale > 34) {
            addView(grow(LinearLayout(this@valueRow).apply {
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
internal fun MainActivity.choiceRow(title: String, options: List<String>, selected: Int, onSelect: (Int) -> Unit): View =
    rowShell().apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.START
        addView(label(title, 16f, cLabel, true).apply { setPadding(0, 0, 0, dp(8)) })
        addView(LinearLayout(this@choiceRow).apply {
            background = fill(cFill, 9)
            setPadding(dp(2), dp(2), dp(2), dp(2))
            options.forEachIndexed { i, o ->
                addView(label(o, 14f, cLabel, true).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                    if (i == selected) background = fill(if (dark) mix(pal.line, pal.muted, 0.35f) else pal.surface, 7)
                    setOnClickListener { onSelect(i) }
                }, LinearLayout.LayoutParams(0, wrap, 1f))
            }
        }, LinearLayout.LayoutParams(match, wrap))
    }

/** A single blue (or red) action; greyed out when [enabled] is false. */
internal fun MainActivity.actionRow(text: String, color: Int = cBlue, enabled: Boolean = true, onClick: () -> Unit): View =
    rowShell(if (enabled) onClick else null).apply {
        addView(label(text, 16f, if (enabled) color else cDisabled, true))
    }

/** Title with an optional second line, and a text button on the right. */
internal fun MainActivity.itemRow(title: String, subtitle: String?, trailing: String, trailingColor: Int, subtitleColor: Int = cSecondary, onTrailing: () -> Unit): View =
    rowShell().apply {
        val col = LinearLayout(this@itemRow).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(title, Look.BODY))
            if (subtitle != null) addView(label(subtitle, Look.CAPTION, subtitleColor))
        }
        addView(grow(col))
        addView(label(trailing, 16f, trailingColor).apply {
            setPadding(dp(14), dp(10), 0, dp(10))
            isClickable = true
            setOnClickListener { onTrailing() }
        })
    }

internal fun MainActivity.switchRow(title: String, on: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit): View {
    val sw = Switch(this).apply {
        isChecked = on
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        trackTintList = ColorStateList(states, intArrayOf(cGreen, cFill))
        thumbTintList = ColorStateList(states, intArrayOf(SuiteColors.ON_ACCENT, SuiteColors.ON_ACCENT))
        scaleX = 1.1f
        scaleY = 1.1f
        // TalkBack: "Block Reels, switch, on" rather than an unnamed switch.
        contentDescription = title
        setOnClickListener {
            val want = isChecked
            isChecked = !want // the switch only moves when the change really applies
            onChange(want)
        }
    }
    return rowShell().apply {
        addView(grow(LinearLayout(this@switchRow).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(title, 16f, cLabel, true))
            if (subtitle != null) addView(label(subtitle, 13f, cSecondary).apply { setPadding(0, dp(2), dp(8), 0) })
        }))
        addView(sw)
    }
}

/**
 * Sub-pages (SUITE-SPEC §8): a row of plain text tabs in sentence case, the selected one in the accent with a 2 dp
 * accent underline, and a 1 dp line under the whole row. No pills, no segmented control.
 */
internal fun MainActivity.subTabs(options: List<String>, selected: Int, onSelect: (Int) -> Unit): View =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val row = LinearLayout(this@subTabs).apply { orientation = LinearLayout.HORIZONTAL }
        options.forEachIndexed { i, o ->
            val on = i == selected
            row.addView(LinearLayout(this@subTabs).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                contentDescription = o + if (on) getString(R.string.ui_selected) else ""
                setOnClickListener { if (!on) onSelect(i) }
                addView(label(o, Look.BODY, if (on) cBlue else cSecondary, on).apply {
                    setPadding(dp(4), dp(12), dp(4), dp(10))
                }, LinearLayout.LayoutParams(wrap, wrap))
                addView(View(this@subTabs).apply { setBackgroundColor(if (on) cBlue else 0) }, LinearLayout.LayoutParams(match, dp(2)))
            }, LinearLayout.LayoutParams(wrap, wrap).apply { rightMargin = dp(20) })
        }
        addView(row, LinearLayout.LayoutParams(match, wrap))
        addView(View(this@subTabs).apply { setBackgroundColor(cSeparator) }, LinearLayout.LayoutParams(match, 1))
    }

internal fun MainActivity.pill(text: String, filled: Boolean = true, onClick: () -> Unit): View =
    label(text, 17f, if (filled) SuiteColors.ON_ACCENT else cBlue, true).apply {
        gravity = Gravity.CENTER
        background = if (filled) fill(cBlue, 14) else null
        layoutParams = LinearLayout.LayoutParams(match, dp(52)).apply { setMargins(dp(8), dp(10), dp(8), dp(4)) }
        isClickable = true
        setOnClickListener { onClick() }
    }

/** Sends one change. With a cool-off set, a loosening change first makes you wait and confirm. */
internal fun MainActivity.go(c: Change) = gated(listOf(c)) { report(Store.request(this, c)) }

/** Runs [run] now, or, when a cool-off is set and one of [changes] would loosen something, after the wait. */
internal fun MainActivity.gated(changes: List<Change>, run: () -> Unit) {
    val s = Store.get(this)
    val secs = Options.value(s, Options.COOL_S)
    val loosens = changes.filter { Engine.validate(s, it) == null && !Engine.isNoop(s, it) && Engine.isLoosening(s, it) }
    val run0 = run
    // With a partner, a loosening takes their code now, or waits for them to approve it from any device (SUITE-SPEC §10).
    val viaPartner = { for (c in changes) report(Store.requestForPartner(this, c)); render() }
    val run: () -> Unit = if (s.friendKey.isNotEmpty() && loosens.isNotEmpty()) ({ askFriendCode(viaPartner) { run0() } }) else run0
    if (secs <= 0 || loosens.isEmpty()) { run(); return }
    val now = Clock.now()
    val dlg = AlertDialog.Builder(this, dialogTheme)
        .setTitle("Cool-off")
        .setMessage(loosens.take(6).joinToString("\n") { "• " + Engine.describe(it, now) } + (if (loosens.size > 6) getString(R.string.ui_and_more_3, (loosens.size - 6)) else "") +
            getString(R.string.ui_this_loosens_something_you_set_a, secs) + impactLine(s, loosens))
        .setPositiveButton(getString(R.string.ui_wait), null)
        .setNegativeButton(getString(R.string.ui_never_mind), null)
        .create()
    dlg.display()
    val btn = dlg.getButton(AlertDialog.BUTTON_POSITIVE)
    btn.isEnabled = false
    val start = android.os.SystemClock.elapsedRealtime()
    val tick = object : Runnable {
        override fun run() {
            if (!dlg.isShowing) return
            val left = secs - ((android.os.SystemClock.elapsedRealtime() - start) / 1000).toInt()
            if (left > 0) { btn.text = getString(R.string.ui_wait_s, left); handler.postDelayed(this, 500) } else { btn.text = getString(R.string.ui_ask_for_it); btn.isEnabled = true }
        }
    }
    btn.setOnClickListener { dlg.dismiss(); run() }
    handler.post(tick)
}

/** One line saying whether a change applies at once or waits, and until when. */
internal fun MainActivity.impactLine(s: Settings, changes: List<Change>): String {
    val waits = changes.filter { Engine.validate(s, it) == null && !Engine.isNoop(s, it) && Engine.isLoosening(s, it) }
    if (waits.isEmpty()) return getString(R.string.ui_applies_instantly)
    val secs = waits.maxOf { Engine.delaySecondsFor(s, it) }
    return getString(R.string.ui_waits) + Engine.formatSeconds(secs) + " (until " + SleepSchedule.formatClock(Clock.now() + secs * 1000L, Clock.now()) + getString(R.string.ui_you_can_t_undo_it_sooner)
}

internal fun MainActivity.report(o: Outcome) {
    when (o) {
        is Outcome.Applied -> { haptic(0); toast(o.message) }
        is Outcome.Queued -> {
            haptic(1)
            val left = Engine.formatSeconds(((Engine.dueAt(o.settings, o.pending) - Clock.now()) / 1000).coerceAtLeast(0))
            val what = try { Engine.describe(o.pending.change, Clock.now()) } catch (e: Throwable) { getString(R.string.ui_change) }
            showNotice("$what in $left", getString(R.string.ui_cancel)) { Store.cancel(this, o.pending.id); render() }
        }
        is Outcome.Unchanged -> toast(o.message)
        is Outcome.Rejected -> { haptic(2); toast(o.message) }
    }
    render()
}

internal fun MainActivity.optionRow(s: Settings, key: String): View {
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

internal fun MainActivity.askOption(sp: Options.Spec, cur: Int) {
    val et = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        inputType = InputType.TYPE_CLASS_NUMBER
        setText(cur.toString())
        setSelectAllOnFocus(true)
        setPadding(dp(24), dp(14), dp(24), dp(14))
    }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(sp.label)
        .setMessage(getString(R.string.ui_from_to, (sp.min), (sp.max), (sp.unit)) + (if (sp.higherLoosens) getString(R.string.ui_lowering_it_applies_at_once_raising) else getString(R.string.ui_raising_it_applies_at_once_lowering)))
        .setView(et)
        .setPositiveButton(getString(R.string.ui_set)) { _, _ ->
            val v = et.text.toString().toIntOrNull()
            if (v == null || v < sp.min || v > sp.max) toast("Enter ${sp.min} to ${sp.max}") else go(Change.option(sp.key, v))
        }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.askMinutes(titleText: String, currentMin: Long, onSet: (Long) -> Unit) {
    val et = EditText(this).apply {
        setTextColor(cLabel); setHintTextColor(cSecondary)
        inputType = InputType.TYPE_CLASS_NUMBER
        setText(currentMin.toString())
        setSelectAllOnFocus(true)
        setPadding(dp(24), dp(14), dp(24), dp(14))
    }
    AlertDialog.Builder(this, dialogTheme)
        .setTitle(titleText)
        .setMessage(getString(R.string.ui_in_minutes_raising_it_applies_at))
        .setView(et)
        .setPositiveButton(getString(R.string.ui_set)) { _, _ ->
            val m = et.text.toString().toLongOrNull()
            if (m == null || m < 0) toast("Enter a number of minutes") else onSet(m)
        }
        .setNegativeButton(getString(R.string.ui_cancel), null)
        .display()
}

internal fun MainActivity.delayRow(s: Settings, group: String, title: String = "Delay for loosening"): View {
    val secs = s.delaySeconds(group)
    return valueRow(title, if (secs == 0L) "None" else Engine.formatSeconds(secs), cBlue) {
        askMinutes(title, secs / 60) { m -> go(Change.delay(group, m * 60)) }
    }
}

internal fun MainActivity.pendingFor(s: Settings, kind: String, value: String): Pending? =
    s.pending.firstOrNull { it.change.kind == kind && it.change.value == value }

/** The waiting-row words (SUITE-SPEC §8): "Applies in 12 m". */
internal fun MainActivity.dueText(s: Settings, p: Pending): String = Glance.appliesIn(Engine.dueAt(s, p), Clock.now())

/** Cancels a waiting change: the thing it would have removed stays exactly as it was. */
internal fun MainActivity.keep(p: Pending) {
    Store.cancel(this, p.id)
    toast(getString(R.string.ui_kept))
    render()
}

internal fun MainActivity.handlerPost(ms: Long, f: () -> Unit) { android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ f() }, ms) }

internal fun MainActivity.toggleRow(s: Settings, key: String, subtitle: String? = null): View {
    val cmd = RuleText.sectionAlias(key)?.let { "Same as the rule: block $it" }
    val row = switchRow(Features.label(key), s.isOn(key), listOfNotNull(subtitle, cmd).joinToString("\n").ifEmpty { null }) { want -> go(Change.toggle(key, want)) }
    val p = s.pending.firstOrNull { it.change.kind == Change.TOGGLE && it.change.key == key } ?: return row
    val turningOff = p.change.value == "false"
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(row)
        addView(rowShell().apply {
            minimumHeight = dp(36)
            addView(grow(label((if (turningOff) getString(R.string.ui_turning_off) else getString(R.string.ui_turning_on)) + dueText(s, p), 14f, cOrange)))
            addView(label(getString(R.string.ui_cancel), 16f, cBlue).apply {
                setPadding(dp(14), dp(8), 0, dp(8))
                isClickable = true
                setOnClickListener { keep(p) }
            })
        })
    }
}

/** Section headers (SUITE-SPEC §8): sentence case, caption size, muted. Never all caps. */
internal fun MainActivity.header(text: String, action: String? = null, actionColor: Int = cBlue, help: String? = null, onAction: (() -> Unit)? = null) {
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
    // An info icon only where a help key is given, and only if that key has text (a test checks every one does).
    help?.let { HelpTexts.entry(it) }?.let { e -> row.addView(helpIcon(e.title) { e.text }) }
    root.addView(row)
    lastHeader = row
}

internal fun MainActivity.tintedIcon(res: Int, tint: Int): View = android.widget.FrameLayout(this).apply {
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    background = fill((tint and 0x00FFFFFF) or 0x1F000000, 8)
    addView(android.widget.ImageView(this@tintedIcon).apply { setImageResource(res); setColorFilter(tint) },
        android.widget.FrameLayout.LayoutParams(dp(18), dp(18)).apply { gravity = Gravity.CENTER })
    layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(12) }
}

/** An icon tile, a title with what it is set to underneath, an optional value, and a chevron when it opens something. */
internal fun MainActivity.iconRow(icon: Int, title: String, subtitle: String? = null, value: String? = null, valueColor: Int = cSecondary,
                    tint: Int = cBlue, onClick: (() -> Unit)? = null): View = rowShell(onClick).apply {
    if (listIcons) addView(tintedIcon(icon, tint))
    addView(grow(LinearLayout(this@iconRow).apply {
        orientation = LinearLayout.VERTICAL
        addView(label(title, 15f, cLabel))
        if (subtitle != null) addView(label(subtitle, 13f, cSecondary))
    }))
    if (value != null) addView(label(value, 13f, valueColor).apply { setPadding(dp(8), 0, 0, 0) })
    if (onClick != null) addView(label("  ›", 20f, cDisabled))
}

internal fun MainActivity.statusCard(title: String, subtitle: String, color: Int, action: String? = null, onClick: (() -> Unit)? = null): LinearLayout {
    val c = card().apply { background = fill(mix(cCard, color, 0.14f), 16) }
    c.add(rowShell(onClick).apply {
        addView(android.widget.ImageView(this@statusCard).apply { setImageResource(R.drawable.ic_nav_protection); setColorFilter(color) },
            LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(12) })
        addView(grow(LinearLayout(this@statusCard).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(title, 16f, color, true))
            addView(label(subtitle, 13f, cLabel))
        }))
        if (action != null) addView(label(action, 13f, cBlue, true))
    })
    return c
}

internal fun MainActivity.statCards(vararg stats: Pair<Triple<String, String, String>, Int>) {
    root.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        stats.forEachIndexed { i, (t, color) ->
            addView(LinearLayout(this@statCards).apply {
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
internal fun MainActivity.dock(main: String, onMain: () -> Unit, second: String? = null, onSecond: (() -> Unit)? = null) {
    dockBar.removeAllViews()
    dockBar.visibility = View.VISIBLE
    dockBar.addView(label(main, 16f, SuiteColors.ON_ACCENT, true).apply {
        gravity = Gravity.CENTER; background = fill(cBlue, 12); isClickable = true
        setOnClickListener { onMain() }
    }, LinearLayout.LayoutParams(0, dp(48), 1f))
    if (second != null && onSecond != null) dockBar.addView(label(second, 16f, cBlue, true).apply {
        gravity = Gravity.CENTER; background = fill(cCard, 12); isClickable = true
        setPadding(dp(20), 0, dp(20), 0)
        setOnClickListener { onSecond() }
    }, LinearLayout.LayoutParams(wrap, dp(48)).apply { leftMargin = dp(8) })
}

/** An app's icon, its name, a line or two under it, and something short on the right. */
internal fun MainActivity.appRow(pkg: String?, title: String, sub: String?, trailing: String? = null, trailingColor: Int = cSecondary, onClick: (() -> Unit)? = null): LinearLayout =
    rowShell(onClick).apply {
        val icon = pkg?.let { appIconFor(it, 32) }
        addView(android.widget.ImageView(this@appRow).apply { if (icon != null) setImageDrawable(icon) }, LinearLayout.LayoutParams(dp(32), dp(32)).apply { rightMargin = dp(12) })
        addView(grow(LinearLayout(this@appRow).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(title, 15f, cLabel, true))
            if (!sub.isNullOrBlank()) addView(label(sub, 13f, cSecondary).apply { setPadding(0, dp(2), 0, 0) })
        }))
        if (trailing != null) addView(label(trailing, 13f, trailingColor, true).apply { setPadding(dp(10), 0, 0, 0) })
    }

internal fun MainActivity.searchBox(hintText: String, onChange: (String) -> Unit): View {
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

internal fun MainActivity.showText(title: String, text: String) {
    val p = page(title)
    for (para in text.split("\n\n")) if (para.isNotBlank()) p.body.pageText(para.trim('\n'))
}

internal fun MainActivity.scrollToView(v: View) {
    var y = 0
    var c: View? = v
    val top = scroll.getChildAt(0)
    while (c != null && c !== top) { y += c.top; c = c.parent as? View }
    scroll.smoothScrollTo(0, (y - dp(80)).coerceAtLeast(0))
}

internal fun MainActivity.pickTime(current: String, done: (String) -> Unit) {
    val m = SleepSchedule.parseHM(current) ?: 0
    TimePickerDialog(this, if (dark) android.R.style.Theme_DeviceDefault_Dialog else android.R.style.Theme_DeviceDefault_Light_Dialog, { _, h, min -> done(SleepSchedule.fmtHM(h * 60 + min)) }, m / 60, m % 60, true).display()
}

internal fun MainActivity.isInstalled(pkg: String): Boolean = try {
    packageManager.getPackageInfo(pkg, 0); true
} catch (e: Exception) { false }

/** Apps in a list the person keeps, minus ones that have since been uninstalled (the entry itself is kept, so a reinstall is still covered). */
internal fun MainActivity.present(pkgs: List<String>): List<String> = pkgs.filter { isInstalled(it) }

internal fun MainActivity.appLabel(pkg: String): String? = try {
    packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
} catch (e: Exception) { null }

internal class Page(val dialog: android.app.Dialog, val body: LinearLayout, val close: () -> Unit)
