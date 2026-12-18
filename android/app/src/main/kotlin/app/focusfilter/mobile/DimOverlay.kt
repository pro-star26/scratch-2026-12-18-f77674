package app.focusfilter.mobile

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.View
import android.view.WindowManager

/**
 * A see-through black layer over the whole screen that lets every touch through. Used for "Extra dim" when Android's own
 * Extra dim can't be switched on by this app (it needs a one-time grant from a computer), so the option works without it.
 * The accessibility service draws it, so no extra permission is needed.
 */
class DimOverlay(private val ctx: Context, private val windowType: Int) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: View? = null
    val isShown get() = view != null

    fun set(on: Boolean, alpha: Int = 184) { if (on) show(alpha) else hide() }

    private fun show(alpha: Int) {
        view?.let { it.setBackgroundColor(Color.argb(alpha, 0, 0, 0)); return }
        val v = View(ctx).apply { setBackgroundColor(Color.argb(alpha, 0, 0, 0)) } // 184 is about 72% black
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        try { wm.addView(v, lp); view = v } catch (e: Exception) { view = null }
    }

    fun hide() {
        val v = view ?: return
        view = null
        try { wm.removeView(v) } catch (e: Exception) { }
    }
}
