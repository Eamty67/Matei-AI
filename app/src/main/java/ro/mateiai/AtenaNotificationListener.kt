package ro.atenaai

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class AtenaNotificationListener : NotificationListenerService(), TextToSpeech.OnInitListener {
    private var speaker: TextToSpeech? = null
    private var ready = false
    private val seen = LinkedHashSet<String>()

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
        val title = extras.getCharSequence("android.title")?.toString()?.trim().orEmpty()
        val body = sequenceOf(
            extras.getCharSequence("android.bigText")?.toString(),
            extras.getCharSequence("android.text")?.toString(),
            extras.getCharSequence("android.subText")?.toString()
        ).filterNotNull().map { it.trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
        if (title.isBlank() && body.isBlank()) return

        val identity = "${sbn.packageName}:${sbn.key}"
        if (!seen.add(identity)) return
        if (seen.size > 200) seen.remove(seen.first())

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

        // Nu citim niciodată corpul notificării automat. Cerem acordul utilizatorului.
        val sender = title.ifBlank { "un expeditor necunoscut" }
        val prompt = "Ai primit o notificare de la $sender, în aplicația $appName. Citesc acum sau amân pentru mai târziu?"
        if (ready) speaker?.speak(prompt, TextToSpeech.QUEUE_ADD, null, "permission_${sbn.postTime}")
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
