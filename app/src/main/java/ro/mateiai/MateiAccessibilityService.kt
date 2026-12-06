package ro.atenaai

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class MateiAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val prefs = getSharedPreferences("atena_private", MODE_PRIVATE)
        val pkg = event?.packageName?.toString() ?: return

        if (prefs.getBoolean("matei_send_armed", false)) {
            val expectedPackage = prefs.getString("matei_send_package", "") ?: ""
            val expectedText = prefs.getString("matei_send_text", "")?.trim().orEmpty()
            val armedAt = prefs.getLong("matei_send_armed_at", 0L)
            val age = System.currentTimeMillis() - armedAt

            if (age > 60000L) {
                prefs.edit().putBoolean("matei_send_armed", false)
                    .putString("matei_send_result", "NU TRIMIS: WhatsApp nu a afișat formularul de mesaj în 60 de secunde.")
                    .putLong("matei_send_result_at", System.currentTimeMillis()).apply()
                return
            }

            if (pkg == expectedPackage && expectedText.isNotBlank()) {
                val root = rootInActiveWindow ?: return
                val editor = findMessageEditor(root)
                if (editor != null) {
                    val currentText = editor.text?.toString()?.trim().orEmpty()
                    if (currentText.isBlank()) {
                        val args = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, expectedText)
                        }
                        editor.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                        return
                    }
                    val normalize: (String) -> String = { it.trim().replace(Regex("\\s+"), " ") }
                    if (normalize(currentText) != normalize(expectedText)) {
                        prefs.edit().putBoolean("matei_send_armed", false)
                            .putString("matei_send_result", "NU TRIMIS: textul din WhatsApp nu corespunde mesajului confirmat. Nu am apăsat Trimite.")
                            .putLong("matei_send_result_at", System.currentTimeMillis()).apply()
                        return
                    }
                    val labels = setOf("send", "trimite", "send message", "trimite mesajul", "send button")
                    if (clickSend(root, labels)) {
                        prefs.edit().putBoolean("matei_send_armed", false)
                            .putBoolean("matei_send_clicked", true)
                            .putString("matei_send_result", "Butonul Trimite a fost apăsat în WhatsApp pentru mesajul confirmat. Verificarea livrării nu este disponibilă prin Android.")
                            .putLong("matei_send_result_at", System.currentTimeMillis()).apply()
                    }
                }
            }
        }

        if (pkg == "com.google.android.youtube" && prefs.getBoolean("matei_youtube_autoplay", false)) {
            val root = rootInActiveWindow ?: return
            if (clickFirstVideo(root)) prefs.edit().putBoolean("matei_youtube_autoplay", false).apply()
        }
    }

    private fun findMessageEditor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val className = node.className?.toString()?.lowercase().orEmpty()
        val viewId = node.viewIdResourceName?.lowercase().orEmpty()
        val hint = node.hintText?.toString()?.lowercase().orEmpty()
        val isEditor = node.isEditable || className.contains("edittext") ||
            viewId.contains("entry") || viewId.contains("input") ||
            hint.contains("message") || hint.contains("mesaj")
        if (isEditor && node.isEnabled && node.isVisibleToUser) return AccessibilityNodeInfo.obtain(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findMessageEditor(child)
            child.recycle()
            if (found != null) return found
        }
        return null
    }

    private fun clickSend(node: AccessibilityNodeInfo, labels: Set<String>): Boolean {
        val text = node.text?.toString()?.trim()?.lowercase() ?: ""
        val desc = node.contentDescription?.toString()?.trim()?.lowercase() ?: ""
        val id = node.viewIdResourceName?.lowercase() ?: ""
        val matches = text in labels || desc in labels ||
            (id.contains("send") && (id.contains("button") || id.contains("message")))
        if (matches && node.isEnabled && node.isClickable) {
            return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val clicked = clickSend(child, labels)
            child.recycle()
            if (clicked) return true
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
            val clicked = clickFirstVideo(child)
            child.recycle()
            if (clicked) return true
        }
        return false
    }

    override fun onInterrupt() {}
}
