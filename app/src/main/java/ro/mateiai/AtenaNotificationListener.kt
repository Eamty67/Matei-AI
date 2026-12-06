package ro.atenaai

import android.app.Notification
import android.os.Build
import android.os.Parcelable
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class AtenaNotificationListener : NotificationListenerService(), TextToSpeech.OnInitListener {
    private var speaker: TextToSpeech? = null
    private var ready = false

    override fun onCreate() {
        super.onCreate()
        speaker = TextToSpeech(applicationContext, this)
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        val voices = speaker?.voices.orEmpty().filter { it.locale.language.equals("ro", true) }
        val male = voices.firstOrNull { v ->
            v.name.contains("male", true) || v.name.contains("mascul", true) ||
                v.features.any { it.contains("gender=male", true) || it.equals("male", true) }
        }
        if (male != null) speaker?.voice = male
        val language = speaker?.setLanguage(Locale("ro", "RO"))
        ready = language != TextToSpeech.LANG_MISSING_DATA && language != TextToSpeech.LANG_NOT_SUPPORTED
        speaker?.setPitch(1.0f)
        speaker?.setSpeechRate(0.96f)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName || sbn.isOngoing) return
        val extras = sbn.notification.extras ?: return
        var title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        var body = sequenceOf(
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        ).filterNotNull().map { it.trim() }.firstOrNull { it.isNotBlank() }.orEmpty()

        // WhatsApp, Messenger și alte aplicații pot livra mesajele ca MessagingStyle,
        // nu în câmpul android.text. Citim ultimul mesaj expus de Android.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                val bundles = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
                val messages = Notification.MessagingStyle.Message.getMessagesFromBundleArray(bundles)
                val latest = messages?.lastOrNull()
                if (latest != null) {
                    if (body.isBlank()) body = latest.text?.toString()?.trim().orEmpty()
                    if (title.isBlank()) title = latest.sender?.toString()?.trim().orEmpty()
                }
            } catch (_: Exception) {}
        }
        if (title.isBlank() && body.isBlank()) return

        // Unele aplicații republică aceeași notificare de mai multe ori.
        // Păstrăm ultima amprentă anunțată și între recreările serviciului.
        val announcementPrefs = getSharedPreferences("atena_notification_announcements", MODE_PRIVATE)
        val signature = "${sbn.packageName}|${title.trim().lowercase(Locale.ROOT)}|${body.trim().lowercase(Locale.ROOT)}"
        val previousSignature = announcementPrefs.getString("last_signature", null)
        val previousAt = announcementPrefs.getLong("last_at", 0L)
        val now = System.currentTimeMillis()
        if (signature == previousSignature && now - previousAt < 120_000L) return

        val appName = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: Exception) { sbn.packageName.substringAfterLast('.') }

        val item = JSONObject()
            .put("app", appName)
            .put("title", title)
            .put("text", body)
            .put("package", sbn.packageName)
            .put("key", sbn.key)
            .put("time", System.currentTimeMillis())
        savePending(item)
        // Marchează alegerea vocală pentru notificarea tocmai anunțată.
        getSharedPreferences("atena_notifications", MODE_PRIVATE).edit()
            .putBoolean("awaiting_read_choice", true)
            .putString("last_announced_key", sbn.key)
            .apply()

        // Anunțăm o singură dată expeditorul; conținutul se citește numai după acord.
        val sender = title.ifBlank { "un expeditor necunoscut" }
        val prompt = "Ai primit un mesaj în $appName de la $sender. Îl citesc acum sau mai târziu?"
        announcementPrefs.edit().putString("last_signature", signature).putLong("last_at", now).apply()
        if (ready) speaker?.speak(prompt, TextToSpeech.QUEUE_FLUSH, null, "matei_notification_${sbn.postTime}")
    }

    private fun savePending(item: JSONObject) {
        val prefs = getSharedPreferences("atena_notifications", MODE_PRIVATE)
        val old = try { JSONArray(prefs.getString("pending", "[]")) } catch (_: Exception) { JSONArray() }
        val updated = JSONArray()
        val start = (old.length() - 38).coerceAtLeast(0)
        for (i in start until old.length()) {
            val existing = old.optJSONObject(i) ?: continue
            if (existing.optString("key") != item.optString("key")) updated.put(existing)
        }
        updated.put(item)
        prefs.edit().putString("pending", updated.toString()).apply()
    }

    override fun onDestroy() {
        try { speaker?.stop(); speaker?.shutdown() } catch (_: Exception) {}
        speaker = null
        super.onDestroy()
    }
}
