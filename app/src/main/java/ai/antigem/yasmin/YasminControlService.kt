package ai.antigem.yasmin

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** Sirf user ke command par chalta hai; screen ka kuch save ya bhejta nahin. */
class YasminControlService : AccessibilityService() {
    companion object { var instance: YasminControlService? = null }
    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: android.content.Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun find(n: AccessibilityNodeInfo?, ok: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (n == null) return null
        if (ok(n)) return n
        for (i in 0 until n.childCount) find(n.getChild(i), ok)?.let { return it }
        return null
    }

    fun tap(label: String): Boolean {
        var n = find(rootInActiveWindow) {
            it.isVisibleToUser && (it.text?.toString()?.contains(label, true) == true || it.contentDescription?.toString()?.contains(label, true) == true)
        }
        while (n != null && !n.isClickable) n = n.parent
        return n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    fun scroll(down: Boolean): Boolean = find(rootInActiveWindow) { it.isScrollable }
        ?.performAction(if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == true
}
