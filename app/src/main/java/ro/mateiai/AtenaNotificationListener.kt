package ro.atenaai

import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class AtenaNotificationListener : NotificationListenerService(), TextToSpeech.OnInitListener {
    private var speaker: TextToSpeech? = null
    private var ready = false
    private var lastSpoken = ""

    override fun onCreate() {
        super.onCreate()
        speaker = TextToSpeech(applicationContext, this)
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("atena_incoming_alerts", "Alerte Atena", NotificationManager.IMPORTANCE_HIGH)
            )
        }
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
        val title = extras.getCharSequence("android.title")?.toString()?.trim().orEmpty()
        val text = sequenceOf(
            extras.getCharSequence("android.text")?.toString(),
            extras.getCharSequence("android.bigText")?.toString(),
            extras.getCharSequence("android.subText")?.toString()
        ).filterNotNull().map { it.trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
        if (title.isBlank() && text.isBlank()) return
        val appName = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: Exception) { sbn.packageName.substringAfterLast('.') }
        val item = JSONObject().put("app", appName).put("title", title).put("text", text)
            .put("package", sbn.packageName).put("time", System.currentTimeMillis())
        savePending(item)
        val message = buildString {
            append("Ai primit o notificare de la ")
            append(appName)
            if (title.isNotBlank()) append(". De la ").append(title)
            if (text.isNotBlank() && text != title) append(". ").append(text)
            append(". O pot citi acum sau o poți lăsa pentru mai târziu.")
        }
        if (ready && message != lastSpoken) {
            lastSpoken = message
            speaker?.speak(message, TextToSpeech.QUEUE_ADD, null, "notification_" + sbn.postTime)
        }
    }

    private fun savePending(item: JSONObject) {
        val prefs = getSharedPreferences("atena_notifications", MODE_PRIVATE)
        val old = try { JSONArray(prefs.getString("pending", "[]")) } catch (_: Exception) { JSONArray() }
        val updated = JSONArray()
        val start = (old.length() - 38).coerceAtLeast(0)
        for (i in start until old.length()) updated.put(old.optJSONObject(i))
        updated.put(item)
        prefs.edit().putString("pending", updated.toString()).apply()
    }

    override fun onDestroy() {
        try { speaker?.stop(); speaker?.shutdown() } catch (_: Exception) {}
        speaker = null
        super.onDestroy()
    }
}
