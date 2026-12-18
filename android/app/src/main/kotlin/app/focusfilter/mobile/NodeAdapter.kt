package app.focusfilter.mobile

import android.view.accessibility.AccessibilityNodeInfo
import app.focusfilter.core.NodeView

/** Wraps an AccessibilityNodeInfo as the core's NodeView. */
class AndroidNode(val raw: AccessibilityNodeInfo) : NodeView {
    override val viewId: String? get() = raw.viewIdResourceName
    override val desc: String? get() = raw.contentDescription?.toString()
    override val text: String? get() = raw.text?.toString()
    override val selected: Boolean get() = raw.isSelected
    override val bounds: IntArray? get() = android.graphics.Rect().let { r -> raw.getBoundsInScreen(r); intArrayOf(r.left, r.top, r.right, r.bottom) }
    override val className: String? get() = raw.className?.toString()
    override val childCount: Int get() = raw.childCount
    override fun child(i: Int): NodeView? = raw.getChild(i)?.let { AndroidNode(it) }
}

/** Clicks the node, or the nearest clickable ancestor (tab bar icons are often wrapped). */
fun AccessibilityNodeInfo.clickSelfOrAncestor(): Boolean {
    var n: AccessibilityNodeInfo? = this
    var hops = 0
    while (n != null && hops < 6) {
        if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        n = n.parent
        hops++
    }
    return false
}
