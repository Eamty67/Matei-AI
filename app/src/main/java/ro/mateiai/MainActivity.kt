package ro.mateiai

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.RecognitionListener
import android.os.Handler
import android.os.Looper
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
    private var speechRecognizer: SpeechRecognizer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var restartPending = false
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
        val bg = 0xFF07111F.toInt()
        val panel = 0xFF122238.toInt()
        val cyan = 0xFF55D8E8.toInt()
        val green = 0xFF45D6A0.toInt()
        fun rounded(color: Int, radius: Float = 22f, stroke: Int = 0): GradientDrawable =
            GradientDrawable().apply { setColor(color); cornerRadius = radius; if (stroke != 0) setStroke(2, stroke) }
        fun label(value: String, size: Float, color: Int, bold: Boolean = false) =
            TextView(this).apply { text = value; textSize = size; setTextColor(color); if (bold) setTypeface(null, Typeface.BOLD) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 18, 18, 14)
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF091426.toInt(), 0xFF102B43.toInt(), 0xFF171B38.toInt()))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(12, 12, 12, 16)
        }
        header.addView(label("MATEI AI", 27f, Color.WHITE, true))
        header.addView(label("ASISTENT VOCAL • GROQ • INTERNET", 11f, cyan, true))
        status = label("Pregătit. Apasă PORNEȘTE și vorbește natural.", 13f, 0xFFB8C9DD.toInt())
        status.gravity = Gravity.CENTER
        status.setPadding(10, 12, 10, 12)
        status.background = rounded(panel, 16f, 0xFF28435F.toInt())

        val settings = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(panel, 18f)
            setPadding(12, 8, 12, 10)
        }
        keyBox = EditText(this).apply {
            hint = "Cheia Groq API (gsk_...)"; setSingleLine(true); inputType = 129
            setTextColor(Color.WHITE); setHintTextColor(0xFF8FA7C2.toInt())
            setText(prefs.getString("groq_key", "")); setPadding(8, 8, 8, 8)
        }
        val keyButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val save = Button(this).apply { text = "SALVEAZĂ CHEIA"; setOnClickListener {
            val key = keyBox.text.toString().trim().removePrefix("Bearer ").trim()
            prefs.edit().putString("groq_key", key).apply()
            status.text = if (key.isBlank()) "Introdu cheia Groq API." else "Cheia Groq este salvată în telefon."
        } }
        val test = Button(this).apply { text = "TEST INTERNET"; setOnClickListener { testConnection() } }
        keyButtons.addView(save, LinearLayout.LayoutParams(0, -2, 1f))
        keyButtons.addView(test, LinearLayout.LayoutParams(0, -2, 1f))
        settings.addView(keyBox); settings.addView(keyButtons)

        chatBox = label("Salut! Sunt Matei. Apasă PORNEȘTE CONVERSAȚIA și vorbește direct. Nu trebuie să apeși microfonul după fiecare întrebare.", 16f, 0xFFF2F6FC.toInt())
        chatBox.setPadding(14, 14, 14, 14)
        val chatCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(0xFF0D1C2E.toInt(), 20f, 0xFF29435E.toInt())
            setPadding(5, 5, 5, 5)
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(chatBox) }
        chatCard.addView(scroll, LinearLayout.LayoutParams(-1, -1))

        question = EditText(this).apply {
            hint = "Sau scrie aici..."; setTextColor(Color.WHITE); setHintTextColor(0xFF91A9C3.toInt())
            setSingleLine(false); minLines = 1; maxLines = 3; setPadding(14, 10, 14, 10)
            background = rounded(0xFF172A43.toInt(), 16f, 0xFF365472.toInt())
        }
        val send = Button(this).apply { text = "TRIMITE"; setOnClickListener { sendQuestion() } }
        listenButton = Button(this).apply {
            text = "▶  PORNEȘTE CONVERSAȚIA"
            textSize = 16f
            setTextColor(0xFF06251F.toInt())
            background = rounded(green, 28f)
            setPadding(10, 15, 10, 15)
            setOnClickListener { toggleConversation() }
        }

        root.addView(header)
        root.addView(status)
        root.addView(settings)
        root.addView(chatCard, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = 12; bottomMargin = 10 })
        root.addView(question)
        root.addView(send)
        root.addView(listenButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8 })
        setContentView(root)
    }

    private fun apiKey(): String = keyBox.text.toString().trim().removePrefix("Bearer ").trim()

    private fun startDictation() {
        if (!conversationActive || requestBusy) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.text = "Recunoașterea vocală română nu este disponibilă pe telefon."
            return
        }
        try {
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).also { recognizer ->
                    recognizer.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) { status.text = "MATEI TE ASCULTĂ • Vorbește natural" }
                        override fun onBeginningOfSpeech() { status.text = "TE ASCULT…"}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() { status.text = "Am auzit. Pregătesc răspunsul…" }
                        override fun onError(error: Int) {
                            if (conversationActive && !requestBusy) scheduleListeningRestart(650)
                        }
                        override fun onResults(results: Bundle?) {
                            val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                            if (spoken.isNotBlank() && conversationActive && !requestBusy) {
                                question.setText(spoken)
                                sendQuestion()
                            } else if (conversationActive && !requestBusy) scheduleListeningRestart(350)
                        }
                        override fun onPartialResults(partialResults: Bundle?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ro-RO")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ro-RO")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            status.text = "Nu pot porni ascultarea: ${e.message ?: "eroare microfon"}"
            if (conversationActive) scheduleListeningRestart(1200)
        }
    }

    private fun scheduleListeningRestart(delayMs: Long) {
        if (!conversationActive || requestBusy || restartPending) return
        restartPending = true
        mainHandler.postDelayed({
            restartPending = false
            if (conversationActive && !requestBusy) startDictation()
        }, delayMs)
    }

    private fun toggleConversation() {
        if (conversationActive) {
            conversationActive = false
            restartPending = false
            mainHandler.removeCallbacksAndMessages(null)
            try { speechRecognizer?.stopListening(); speechRecognizer?.cancel() } catch (_: Exception) {}
            tts?.stop()
            listenButton.text = "▶  PORNEȘTE CONVERSAȚIA"
            listenButton.background = GradientDrawable().apply { setColor(0xFF45D6A0.toInt()); cornerRadius = 28f }
            status.text = "Conversația a fost oprită."
            return
        }
        if (apiKey().isBlank()) { status.text = "Introdu și salvează cheia Groq înainte de pornire."; return }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 44)
            status.text = "Permite microfonul, apoi apasă PORNEȘTE."
            return
        }
        conversationActive = true
        listenButton.text = "■  OPREȘTE CONVERSAȚIA"
        listenButton.background = GradientDrawable().apply { setColor(0xFFFF7888.toInt()); cornerRadius = 28f }
        status.text = "Matei este activ. Vorbește natural."
        startDictation()
    }

    private fun sendQuestion() {
        val prompt = question.text.toString().trim()
        val key = apiKey()
        if (prompt.isBlank() || requestBusy) return
        if (key.isBlank()) { status.text = "Introdu mai întâi cheia Groq API."; return }
        question.setText("")
        try { speechRecognizer?.cancel() } catch (_: Exception) {}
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
                val detail = (e.message ?: "eroare necunoscută").replace(Regex("gsk_[A-Za-z0-9_-]+"), "[cheie ascunsă]")
                append("\nMatei: Nu am putut răspunde. Detalii: $detail\n")
                if (conversationActive) scheduleListeningRestart(800)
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

        // Browser Search este disponibil pe GPT-OSS 20B și 120B, nu pe Qwen.
        // Păstrăm căutarea web la ambele încercări și schimbăm modelul doar la limită/indisponibilitate.
        val models = listOf(model, "openai/gpt-oss-120b")
        var lastError = "Groq nu a returnat un răspuns."
        for ((index, selectedModel) in models.withIndex()) {
            val body = JSONObject()
                .put("model", selectedModel)
                .put("messages", messages)
                .put("tools", JSONArray().put(JSONObject().put("type", "browser_search")))
                .put("tool_choice", "auto")
                .put("temperature", 1)
                .put("max_completion_tokens", 1200)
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
                    lastError = "Groq HTTP ${response.code}: ${if (detail.isNotBlank()) detail else raw.take(350)}"
                    val retryable = response.code == 429 || response.code in 500..599
                    if (retryable && index < models.lastIndex) {
                        runOnUiThread { status.text = "Modelul ${selectedModel} nu este disponibil (${response.code}). Încerc ${models[index + 1]}..." }
                    } else {
                        throw IllegalStateException(lastError)
                    }
                } else {
                    val obj = JSONObject(raw)
                    val choices = obj.optJSONArray("choices") ?: throw IllegalStateException("Groq nu a returnat un răspuns.")
                    val message = choices.optJSONObject(0)?.optJSONObject("message") ?: throw IllegalStateException("Lipsește mesajul Groq.")
                    val answer = message.optString("content").trim()
                    if (answer.isBlank()) throw IllegalStateException("Groq a răspuns fără text. Răspuns API: ${raw.take(300)}")
                    synchronized(history) {
                        history.add(JSONObject().put("role", "user").put("content", prompt))
                        history.add(JSONObject().put("role", "assistant").put("content", answer))
                        while (history.size > 14) history.removeAt(0)
                    }
                    if (selectedModel != model) {
                        runOnUiThread { status.text = "Răspuns primit prin model alternativ: $selectedModel • căutare web activă" }
                    }
                    return answer
                }
            }
        }
        throw IllegalStateException("Am încercat ambele modele cu Browser Search. $lastError")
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
        if (!ttsReady) { if (conversationActive) scheduleListeningRestart(700); return }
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
                        scope.launch { delay(500); if (conversationActive) startDictation() }
                    }
                }
                @Deprecated("Deprecated by Android")
                override fun onError(utteranceId: String?) {
                    if (conversationActive) runOnUiThread { scheduleListeningRestart(700) }
                }
            })
        }
    }

    override fun onDestroy() {
        conversationActive = false
        mainHandler.removeCallbacksAndMessages(null)
        try { speechRecognizer?.destroy() } catch (_: Exception) {}
        speechRecognizer = null
        scope.cancel()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
