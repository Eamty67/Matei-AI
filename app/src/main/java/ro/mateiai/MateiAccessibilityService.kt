package ro.atenaai

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class MateiAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val prefs = getSharedPreferences("atena_private", MODE_PRIVATE)
        if (!prefs.getBoolean("matei_send_armed", false)) return
        val expected = prefs.getString("matei_send_package", "") ?: return
        if (event?.packageName?.toString() != expected) return
        val root = rootInActiveWindow ?: return
        val labels = if (expected == "com.whatsapp") setOf("send", "trimite", "send message", "trimite mesajul")
                     else setOf("send", "trimite")
        if (clickSend(root, labels)) {
            prefs.edit().putBoolean("matei_send_armed", false)
                .putBoolean("matei_send_clicked", true).apply()
        }
    }

    private fun clickSend(node: AccessibilityNodeInfo, labels: Set<String>): Boolean {
        val text = node.text?.toString()?.trim()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.trim()?.lowercase() ?: ""
        val id = node.viewIdResourceName?.lowercase() ?: ""
        val matches = text in labels || desc in labels ||
            (id.contains("send") && (id.contains("button") || id.contains("message")))
        if (matches && node.isEnabled && node.isClickable) return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (clickSend(child, labels)) return true
        }
        return false
    }

    override fun onInterrupt() {}
}