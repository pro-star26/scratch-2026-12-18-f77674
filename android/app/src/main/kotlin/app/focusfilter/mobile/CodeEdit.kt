package app.focusfilter.mobile

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.widget.EditText

/** The commands editor: one number per command line, even when a long line wraps. */
class CodeEdit(context: Context) : EditText(context) {
    private val numbers = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textAlign = Paint.Align.RIGHT }
    var gutter = 0
    var numberColor = 0

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val l = layout ?: return
        val t = text ?: return
        numbers.color = numberColor
        numbers.textSize = textSize * 0.8f
        var n = 1
        val x = (scrollX + gutter).toFloat()
        for (i in 0 until l.lineCount) {
            val start = l.getLineStart(i)
            if (start == 0 || (start <= t.length && t[start - 1] == '\n')) {
                canvas.drawText(n.toString(), x, (l.getLineBaseline(i) + totalPaddingTop).toFloat(), numbers)
                n++
            }
        }
    }
}
