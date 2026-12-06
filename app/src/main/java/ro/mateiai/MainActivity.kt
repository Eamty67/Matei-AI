package ro.mateiai

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {
    private lateinit var keyBox: EditText
    private lateinit var chatBox: TextView
    private lateinit var question: EditText
    private lateinit var status: TextView
    private lateinit var listenButton: Button
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var conversationActive = false
    private var requestBusy = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val client = OkHttpClient.Builder().connectTimeout(25, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()
    private val prefs by lazy { getSharedPreferences("matei_private", MODE_PRIVATE) }
    private val model = "openai/gpt-oss-20b"
    private val history = mutableListOf<JSONObject>()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        requestRuntimePermissions()
        try { ContextCompat.startForegroundService(this, Intent(this, MateiService::class.java)) } catch (_: Exception) {}
        buildScreen()
    }

    private fun requestRuntimePermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.RECORD_AUDIO)
        if (needed.isNotEmpty()) ActivityCompat.requestPermissions(this, needed.toTypedArray(), 44)
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(18, 18, 18, 12); setBackgroundColor(0xFF101827.toInt()) }
        val title = TextView(this).apply { text = "MATEI AI"; textSize = 25f; setTextColor(-1); gravity = Gravity.CENTER; setPadding(0, 8, 0, 4) }
        status = TextView(this).apply { text = "Asistent vocal • Română • Groq + căutare web"; textSize = 13f; gravity = Gravity.CENTER; setTextColor(0xFF9FB2D0.toInt()); setPadding(0, 0, 0, 12) }
        keyBox = EditText(this).apply {
            hint = "Introdu cheia Groq API (gsk_...)"; setSingleLine(true); inputType = 129
            setTextColor(-1); setHintTextColor(0xFF9FB2D0.toInt()); setText(prefs.getString("groq_key", "")); setPadding(12, 8, 12, 8)
        }
        val save = Button(this).apply { text = "Salvează cheia pe telefon"; setOnClickListener {
            val key = keyBox.text.toString().trim().removePrefix("Bearer ").trim()
            prefs.edit().putString("groq_key", key).apply()
            status.text = if (key.isBlank()) "Introdu cheia Groq API." else "Cheia Groq este salvată local."
        } }
        val test = Button(this).apply { text = "Testează Groq + internet"; setOnClickListener { testConnection() } }
        chatBox = TextView(this).apply { text = "Salut! Sunt Matei. Întreabă-mă orice. Pentru informații actuale caut online."; textSize = 16f; setTextColor(0xFFF2F5FA.toInt()); setPadding(12, 12, 12, 12) }
        val scroll = ScrollView(this).apply { addView(chatBox) }
        question = EditText(this).apply { hint = "Scrie aici întrebarea..."; setTextColor(-1); setHintTextColor(0xFF9FB2D0.toInt()) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val mic = Button(this).apply { text = "🎙"; setOnClickListener { startDictation() } }
        val send = Button(this).apply { text = "Trimite"; setOnClickListener { sendQuestion() } }
        row.addView(mic, LinearLayout.LayoutParams(0, -2, 1f)); row.addView(send, LinearLayout.LayoutParams(0, -2, 2f))
        listenButton = Button(this).apply { text = "PORNEȘTE CONVERSAȚIA VOCALĂ"; setOnClickListener { toggleConversation() } }
        root.addView(title); root.addView(status); root.addView(keyBox); root.addView(save); root.addView(test)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); root.addView(question); root.addView(row); root.addView(listenButton)
        setContentView(root)
    }

    private fun apiKey(): String = keyBox.text.toString().trim().removePrefix("Bearer ").trim()

    private fun startDictation() {
        if (requestBusy) return
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ro-RO")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Matei te ascultă")
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, 45)
        } catch (_: Exception) { status.text = "Dictarea vocală nu este disponibilă pe acest telefon." }
    }

    private fun toggleConversation() {
        conversationActive = !conversationActive
        if (conversationActive) {
            listenButton.text = "OPREȘTE CONVERSAȚIA VOCALĂ"
            status.text = "Matei este activ. Vorbește în română."
            startDictation()
        } else {
            listenButton.text = "PORNEȘTE CONVERSAȚIA VOCALĂ"
            tts?.stop()
            status.text = "Conversația vocală a fost oprită."
        }
    }

    @Deprecated("Deprecated by Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 45 && resultCode == Activity.RESULT_OK) {
            val spoken = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
            question.setText(spoken)
            sendQuestion()
        } else if (requestCode == 45 && conversationActive && !requestBusy) {
            scope.launch { delay(500); if (conversationActive) startDictation() }
        }
    }

    private fun sendQuestion() {
        val prompt = question.text.toString().trim()
        val key = apiKey()
        if (prompt.isBlank() || requestBusy) return
        if (key.isBlank()) { status.text = "Introdu mai întâi cheia Groq API."; return }
        question.setText("")
        append("Tu: $prompt\n")
        status.text = "Matei caută pe internet și pregătește răspunsul..."
        requestBusy = true
        scope.launch {
            try {
                val answer = withContext(Dispatchers.IO) { callGroq(key, prompt) }
                append("\nMatei: $answer\n\n")
                status.text = "Răspuns primit de la Groq • căutare web disponibilă"
                speak(answer)
                requestBusy = false
            } catch (e: Exception) {
                requestBusy = false
                status.text = "Eroare conexiune: " + (e.message ?: "necunoscută")
                append("\nMatei: Nu am putut obține răspunsul. Verifică cheia Groq și internetul.\n")
                if (conversationActive) scope.launch { delay(700); startDictation() }
            }
        }
    }

    private fun callGroq(key: String, prompt: String): String {
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content",
            "Ești Matei, asistentul AI personal al utilizatorului. Vorbești exclusiv în limba română, natural, direct și relevant pentru întrebarea exactă. Nu schimba subiectul și nu răspunde cu informații fără legătură. Pentru informații actuale, verifică online folosind browser_search. Nu inventa date, prețuri, cote sau evenimente. Dacă nu poți verifica ceva, spune clar. Răspunsurile sunt pentru voce: propoziții normale, fără Markdown, fără tabele, fără adrese web și fără simboluri decorative. Răspunde întâi la cerere, apoi explică pe scurt."
        ))
        val recent = history.takeLast(12)
        recent.forEach { messages.put(it) }
        messages.put(JSONObject().put("role", "user").put("content", prompt))

        // Dacă modelul principal și-a epuizat limita zilnică, încearcă automat modele Groq alternative.
        val models = listOf(model, "qwen/qwen3.8-27b", "openai/gpt-oss-120b")
        var lastError = "Groq nu a returnat un răspuns."
        for ((index, selectedModel) in models.withIndex()) {
            val body = JSONObject()
                .put("model", selectedModel)
                .put("messages", messages)
                .put("tools", JSONArray().put(JSONObject().put("type", "browser_search")))
                .put("tool_choice", "auto")
                .put("temperature", 1)
                .put("max_completion_tokens", 900)
                .put("reasoning_effort", "low")
                .put("stream", false)
            val request = Request.Builder()
                .url("https://api.groq.com/openai/v1/chat/completions")
                .addHeader("Authorization", "Bearer $key")
                .addHeader("Content-Type", "application/json")
                .post(body.toString().toRequestBody(jsonType)).build()
            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = try { JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty() } catch (_: Exception) { "" }
                    lastError = "Groq HTTP ${response.code}: ${if (detail.isNotBlank()) detail else raw.take(250)}"
                    if (response.code == 429 && index < models.lastIndex) {
                        status.text = "Limita modelului ${selectedModel} atinsă. Încerc automat ${models[index + 1]}..."
                    } else {
                        throw IllegalStateException(lastError)
                    }
                } else {
                    val obj = JSONObject(raw)
                    val choices = obj.optJSONArray("choices") ?: throw IllegalStateException("Groq nu a returnat un răspuns.")
                    val message = choices.optJSONObject(0)?.optJSONObject("message") ?: throw IllegalStateException("Lipsește mesajul Groq.")
                    val answer = message.optString("content").trim()
                    if (answer.isBlank()) throw IllegalStateException("Groq nu a returnat text.")
                    synchronized(history) {
                        history.add(JSONObject().put("role", "user").put("content", prompt))
                        history.add(JSONObject().put("role", "assistant").put("content", answer))
                        while (history.size > 14) history.removeAt(0)
                    }
                    if (selectedModel != model) {
                        runOnUiThread { status.text = "Răspuns primit prin model alternativ: $selectedModel • căutare web" }
                    }
                    return answer
                }
            }
        }
        throw IllegalStateException("Limita zilnică Groq a fost atinsă la toate modelele încercate. ${lastError}")
    }

    private fun testConnection() {
        val key = apiKey()
        if (key.isBlank()) { status.text = "Introdu cheia Groq înainte de test."; return }
        status.text = "Se verifică Groq și browser_search..."
        scope.launch {
            try {
                val answer = withContext(Dispatchers.IO) {
                    val messages = JSONArray()
                        .put(JSONObject().put("role", "system").put("content", "Răspunde foarte scurt în română. Folosește efectiv browser_search și spune ce ai verificat online."))
                        .put(JSONObject().put("role", "user").put("content", "Folosește browser_search pentru a verifica data curentă și o informație recentă despre România."))
                    val body = JSONObject().put("model", model).put("messages", messages)
                        .put("tools", JSONArray().put(JSONObject().put("type", "browser_search")))
                        .put("tool_choice", "required").put("max_completion_tokens", 500)
                        .put("reasoning_effort", "low").put("stream", false)
                    val request = Request.Builder().url("https://api.groq.com/openai/v1/chat/completions")
                        .addHeader("Authorization", "Bearer $key").addHeader("Content-Type", "application/json")
                        .post(body.toString().toRequestBody(jsonType)).build()
                    client.newCall(request).execute().use { response ->
                        val raw = response.body?.string().orEmpty()
                        if (!response.isSuccessful) throw IllegalStateException("Groq HTTP ${response.code}: ${raw.take(450)}")
                        JSONObject(raw).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content")?.trim()
                            ?.takeIf { it.isNotBlank() } ?: throw IllegalStateException("Nu a venit răspuns după căutarea web.")
                    }
                }
                status.text = "GROQ CONECTAT + CĂUTARE WEB: $answer"
                prefs.edit().putString("groq_key", key).apply()
            } catch (e: Exception) { status.text = "TEST EȘUAT: ${e.message}" }
        }
    }

    private fun append(text: String) {
        chatBox.append(text)
        (chatBox.parent as? ScrollView)?.post { (chatBox.parent as ScrollView).fullScroll(View.FOCUS_DOWN) }
    }

    private fun speak(text: String) {
        if (!ttsReady) { if (conversationActive) scope.launch { delay(500); startDictation() }; return }
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "matei_reply")
    }

    override fun onInit(statusCode: Int) {
        if (statusCode == TextToSpeech.SUCCESS) {
            val voices = tts?.voices.orEmpty().filter { it.locale.language.equals("ro", true) }
            val maleVoice = voices.firstOrNull { voice ->
                voice.features.any { feature ->
                    feature.equals("gender=male", true) ||
                    feature.equals("male", true) ||
                    feature.equals("gender_male", true)
                } || voice.name.contains("male", true) ||
                    voice.name.contains("mascul", true)
            }
            val selectedVoice = maleVoice ?: voices.firstOrNull()
            if (selectedVoice != null) {
                tts?.voice = selectedVoice
                ttsReady = true
            } else {
                val result = tts?.setLanguage(Locale("ro", "RO"))
                ttsReady = result != TextToSpeech.LANG_MISSING_DATA &&
                    result != TextToSpeech.LANG_NOT_SUPPORTED
            }
            // Tonalitate naturală, fără coborârea artificială a vocii.
            tts?.setPitch(1.0f)
            tts?.setSpeechRate(0.96f)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == "matei_reply" && conversationActive) runOnUiThread {
                        scope.launch { delay(350); if (conversationActive) startDictation() }
                    }
                }
                @Deprecated("Deprecated by Android")
                override fun onError(utteranceId: String?) {
                    if (conversationActive) runOnUiThread { startDictation() }
                }
            })
        }
    }

    override fun onDestroy() {
        conversationActive = false
        scope.cancel()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
