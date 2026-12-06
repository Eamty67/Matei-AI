package ro.atenaai

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class MateiAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val prefs = getSharedPreferences("atena_private", MODE_PRIVATE)
        val pkg = event?.packageName?.toString() ?: return
        if (prefs.getBoolean("matei_send_armed", false)) {
            val expected = prefs.getString("matei_send_package", "") ?: ""
            val armedAt = prefs.getLong("matei_send_armed_at", 0L)
            if (System.currentTimeMillis() - armedAt > 30000L) {
                prefs.edit().putBoolean("matei_send_armed", false).apply()
            } else if (pkg == expected) {
                val root = rootInActiveWindow ?: return
                val labels = if (expected == "com.whatsapp") setOf("send", "trimite", "send message", "trimite mesajul")
                             else setOf("send", "trimite")
                if (clickSend(root, labels)) {
                    prefs.edit().putBoolean("matei_send_armed", false)
                        .putBoolean("matei_send_clicked", true).apply()
                }
            }
        }
        if (pkg == "com.google.android.youtube" && prefs.getBoolean("matei_youtube_autoplay", false)) {
            val root = rootInActiveWindow ?: return
            if (clickFirstVideo(root)) prefs.edit().putBoolean("matei_youtube_autoplay", false).apply()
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

    private fun clickFirstVideo(node: AccessibilityNodeInfo): Boolean {
        val id = node.viewIdResourceName?.lowercase() ?: ""
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val candidate = id.contains("video_title") || id.contains("video_title_view") ||
            (text.isNotBlank() && text.length > 8 && node.isClickable && desc.contains("video", true))
        if (candidate && node.isEnabled) {
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            val parent = node.parent
            if (parent != null && parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (clickFirstVideo(child)) return true
        }
        return false
    }

    override fun onInterrupt() {}
}