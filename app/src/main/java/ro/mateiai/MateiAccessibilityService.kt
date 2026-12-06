package ro.atenaai

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Automatizare WhatsApp cu verificări repetate: aplicația poate încărca fereastra
 * conversației în mai multe etape, deci nu presupunem că editorul există la primul eveniment.
 */
class MateiAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var sendAttempts = 0
    private var sendInProgress = false
    private var lastAttemptKey = ""

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Când un mesaj Gmail este deschis pe ecran, păstrăm textul vizibil
        // pentru comanda vocală „citește-l”. Accesul rămâne limitat la UI-ul afișat.
        if (event?.packageName?.toString() == "com.google.android.gm") {
            captureVisibleGmailText()
        }

        val prefs = getSharedPreferences("atena_private", MODE_PRIVATE)
        if (!prefs.getBoolean("matei_send_armed", false)) return

        val expectedPackage = prefs.getString("matei_send_package", "com.whatsapp") ?: "com.whatsapp"
        val expectedText = prefs.getString("matei_send_text", "")?.trim().orEmpty()
        if (expectedText.isBlank()) return

        val pkg = event?.packageName?.toString()
        if (pkg != null && pkg != expectedPackage) return

        val armedAt = prefs.getLong("matei_send_armed_at", 0L)
        if (System.currentTimeMillis() - armedAt > 60000L) {
            finish("NU TRIMIS: WhatsApp nu a afișat formularul de mesaj în 60 de secunde.")
            return
        }

        if (!sendInProgress) {
            sendInProgress = true
            sendAttempts = 0
            lastAttemptKey = expectedText
            handler.post(sendRunnable)
        }
    }

    private fun captureVisibleGmailText() {
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return
        try {
            if (root.packageName?.toString() != "com.google.android.gm") return
            val parts = mutableListOf<String>()
            collectVisibleText(root, parts)
            val combined = parts.map { it.trim() }
                .filter { it.length > 1 }
                .distinct()
                .joinToString(". ")
                .take(14000)
            // Evităm să înlocuim o captură utilă cu un ecran Gmail fără conținut.
            if (combined.length >= 30) {
                getSharedPreferences("atena_private", MODE_PRIVATE).edit()
                    .putString("matei_gmail_visible_text", combined)
                    .putLong("matei_gmail_visible_at", System.currentTimeMillis())
                    .apply()
            }
        } catch (_: Exception) {
        } finally {
            root.recycle()
        }
    }

    private fun collectVisibleText(node: AccessibilityNodeInfo, output: MutableList<String>) {
        if (!node.isVisibleToUser) return
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.isNotBlank()) output.add(text)
        val description = node.contentDescription?.toString()?.trim().orEmpty()
        if (description.isNotBlank() && description != text) output.add(description)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try { collectVisibleText(child, output) } finally { child.recycle() }
        }
    }

    private val sendRunnable = object : Runnable {
        override fun run() {
            val prefs = getSharedPreferences("atena_private", MODE_PRIVATE)
            if (!prefs.getBoolean("matei_send_armed", false)) {
                sendInProgress = false
                return
            }
            val expectedPackage = prefs.getString("matei_send_package", "com.whatsapp") ?: "com.whatsapp"
            val expectedText = prefs.getString("matei_send_text", "")?.trim().orEmpty()
            if (expectedText.isBlank() || expectedText != lastAttemptKey) {
                sendInProgress = false
                return
            }
            sendAttempts++
            val root = rootInActiveWindow
            if (root == null || root.packageName?.toString() != expectedPackage) {
                retryOrFail("Aștept fereastra conversației WhatsApp.")
                return
            }

            val editor = findMessageEditor(root)
            if (editor == null) {
                retryOrFail("Aștept câmpul de mesaj WhatsApp.")
                return
            }

            val normalize: (String) -> String = { it.trim().replace(Regex("\\s+"), " ") }
            val currentText = editor.text?.toString()?.trim().orEmpty()
            if (normalize(currentText) != normalize(expectedText)) {
                editor.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, expectedText)
                }
                val set = editor.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                editor.recycle()
                if (!set) {
                    retryOrFail("WhatsApp nu a acceptat completarea automată a mesajului.")
                } else {
                    handler.postDelayed(this, 500L)
                }
                return
            }
            editor.recycle()

            // Unele versiuni WhatsApp expun butonul doar după ce textul a fost introdus.
            val clicked = clickSend(root)
            if (clicked) {
                prefs.edit()
                    .putBoolean("matei_send_armed", false)
                    .putBoolean("matei_send_clicked", true)
                    .putString("matei_send_result", "Butonul Trimite a fost apăsat în WhatsApp pentru textul confirmat. Livrarea trebuie verificată în conversație.")
                    .putLong("matei_send_result_at", System.currentTimeMillis())
                    .apply()
                sendInProgress = false
            } else {
                retryOrFail("Textul este completat, dar butonul Trimite nu este încă disponibil.")
            }
        }
    }

    private fun retryOrFail(reason: String) {
        if (sendAttempts >= 35) {
            finish("NU TRIMIS: $reason Nu am putut identifica în siguranță butonul Trimite.")
        } else {
            handler.postDelayed(sendRunnable, 450L)
        }
    }

    private fun finish(message: String) {
        getSharedPreferences("atena_private", MODE_PRIVATE).edit()
            .putBoolean("matei_send_armed", false)
            .putString("matei_send_result", message)
            .putLong("matei_send_result_at", System.currentTimeMillis())
            .apply()
        sendInProgress = false
        handler.removeCallbacks(sendRunnable)
    }

    private fun findMessageEditor(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        collectEditableNodes(root, candidates)
        if (candidates.isEmpty()) return null

        fun score(node: AccessibilityNodeInfo): Int {
            val id = node.viewIdResourceName?.lowercase().orEmpty()
            val hint = node.hintText?.toString()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            var value = 0
            if (id.contains("entry") || id.contains("message")) value += 100
            if (hint.contains("message") || hint.contains("mesaj")) value += 80
            if (desc.contains("message") || desc.contains("mesaj")) value += 60
            // Câmpul de compunere WhatsApp este de regulă cel mai jos din fereastră.
            val bounds = android.graphics.Rect()
            node.getBoundsInScreen(bounds)
            value += (bounds.bottom / 20).coerceAtMost(50)
            return value
        }
        val selected = candidates.maxByOrNull { score(it) }
        candidates.filter { it !== selected }.forEach { it.recycle() }
        return selected
    }

    private fun collectEditableNodes(node: AccessibilityNodeInfo, output: MutableList<AccessibilityNodeInfo>) {
        val className = node.className?.toString()?.lowercase().orEmpty()
        val editable = node.isEditable || className.contains("edittext")
        if (editable && node.isEnabled && node.isVisibleToUser) {
            output.add(AccessibilityNodeInfo.obtain(node))
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectEditableNodes(child, output)
            child.recycle()
        }
    }

    private fun clickSend(root: AccessibilityNodeInfo): Boolean {
        val labels = listOf("send", "trimite", "send message", "trimite mesajul")
        return clickSendRecursive(root, labels)
    }

    private fun clickSendRecursive(node: AccessibilityNodeInfo, labels: List<String>): Boolean {
        val text = node.text?.toString()?.trim()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
        val id = node.viewIdResourceName?.lowercase().orEmpty()
        val labelMatch = labels.any { text == it || desc == it || text.contains(it) || desc.contains(it) }
        val idMatch = id.endsWith("send") || id.contains("send_button") || id.contains("sendbutton")
        if ((labelMatch || idMatch) && node.isEnabled) {
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            val parent = node.parent
            if (parent != null) {
                val clicked = parent.isEnabled && parent.isClickable &&
                    parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                parent.recycle()
                if (clicked) return true
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val clicked = clickSendRecursive(child, labels)
            child.recycle()
            if (clicked) return true
        }
        return false
    }

    override fun onInterrupt() {
        handler.removeCallbacks(sendRunnable)
        sendInProgress = false
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
