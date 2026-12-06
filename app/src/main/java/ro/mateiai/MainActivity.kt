package ro.mateiai

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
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
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val client = OkHttpClient.Builder().connectTimeout(25, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val prefs by lazy { getSharedPreferences("matei_private", MODE_PRIVATE) }
    private val model = "gemini-3.5-flash"
    private val history = JSONArray()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        requestRuntimePermissions()
        try {
            ContextCompat.startForegroundService(this, Intent(this, MateiService::class.java))
        } catch (_: Exception) { }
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
        val title = TextView(this).apply { text = "MATEI AI"; textSize = 25f; setTextColor(0xFFFFFFFF.toInt()); gravity = Gravity.CENTER; setPadding(0, 8, 0, 4) }
        status = TextView(this).apply { text = "Asistent vocal • Română"; textSize = 13f; gravity = Gravity.CENTER; setTextColor(0xFF9FB2D0.toInt()); setPadding(0, 0, 0, 12) }
        keyBox = EditText(this).apply { hint = "Introdu cheia Gemini API"; setSingleLine(true); setTextColor(-1); setHintTextColor(0xFF9FB2D0.toInt()); setText(prefs.getString("api_key", "")); setPadding(12, 8, 12, 8) }
        val save = Button(this).apply { text = "Salvează cheia pe telefon"; setOnClickListener { prefs.edit().putString("api_key", keyBox.text.toString().trim()).apply(); status.text = "Cheia este salvată local." } }
        chatBox = TextView(this).apply { text = "Salut! Sunt Matei. Întreabă-mă orice."; textSize = 16f; setTextColor(0xFFF2F5FA.toInt()); setPadding(12, 12, 12, 12) }
        val scroll = ScrollView(this).apply { addView(chatBox) }
        question = EditText(this).apply { hint = "Scrie aici întrebarea..."; setTextColor(-1); setHintTextColor(0xFF9FB2D0.toInt()) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val mic = Button(this).apply { text = "🎙"; setOnClickListener { startDictation() } }
        val send = Button(this).apply { text = "Trimite"; setOnClickListener { sendQuestion() } }
        row.addView(mic, LinearLayout.LayoutParams(0, -2, 1f)); row.addView(send, LinearLayout.LayoutParams(0, -2, 2f))
        root.addView(title); root.addView(status); root.addView(keyBox); root.addView(save)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); root.addView(question); root.addView(row)
        setContentView(root)
    }

    private fun startDictation() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ro-RO")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Te ascult")
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, 45)
        } catch (_: Exception) { status.text = "Dictarea vocală nu este disponibilă pe acest telefon." }
    }

    @Deprecated("Deprecated by Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 45 && resultCode == Activity.RESULT_OK) {
            question.setText(data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty())
            sendQuestion()
        }
    }

    private fun sendQuestion() {
        val prompt = question.text.toString().trim()
        val apiKey = keyBox.text.toString().trim()
        if (prompt.isBlank()) return
        if (apiKey.isBlank()) { status.text = "Introdu mai întâi cheia Gemini API."; return }
        question.setText("")
        append("Tu: $prompt\n")
        status.text = "Matei caută și pregătește răspunsul..."
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        history.put(JSONObject().put("role", "user").put("parts", parts))
        scope.launch {
            try {
                val answer = withContext(Dispatchers.IO) { callGemini(apiKey) }
                append("\nMatei: $answer\n\n")
                status.text = "Conectat la Gemini • Google Search activ"
                speak(answer)
                history.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", answer))))
            } catch (e: Exception) {
                status.text = "Eroare conexiune: " + (e.message ?: "necunoscută")
                append("\nMatei: Nu am putut obține răspunsul. Verifică internetul, cheia și modelul Gemini.\n")
            }
        }
    }

    private fun callGemini(apiKey: String): String {
        val contents = JSONArray()
        for (i in 0 until history.length()) contents.put(history.getJSONObject(i))
        val tools = JSONArray().put(JSONObject().put("google_search", JSONObject()))
        val body = JSONObject().put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "Ești Matei, un asistent AI personal. Vorbești exclusiv în limba română, natural, concis și prietenos, cu voce masculină prin sinteza vocală a telefonului. Răspunde exact la întrebarea utilizatorului. Pentru informații actuale folosește Google Search; nu inventa date."))))
            .put("contents", contents).put("tools", tools)
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .addHeader("x-goog-api-key", apiKey)
            .post(body.toString().toRequestBody(jsonType)).build()
        return client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}: ${raw.take(350)}")
            val obj = JSONObject(raw)
            val candidates = obj.optJSONArray("candidates") ?: throw IllegalStateException("Gemini nu a returnat un răspuns.")
            val parts = candidates.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
            val out = StringBuilder()
            for (i in 0 until parts.length()) out.append(parts.optJSONObject(i)?.optString("text").orEmpty())
            out.toString().trim().ifBlank { "Nu am primit text în răspuns." }
        }
    }

    private fun append(text: String) { chatBox.append(text); (chatBox.parent as? ScrollView)?.post { (chatBox.parent as ScrollView).fullScroll(View.FOCUS_DOWN) } }
    private fun speak(text: String) { if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "matei_reply") }
    override fun onInit(statusCode: Int) {
        if (statusCode == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("ro", "RO"))
            ttsReady = result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED
            tts?.setSpeechRate(1.05f)
        }
    }
    override fun onDestroy() { scope.cancel(); tts?.stop(); tts?.shutdown(); super.onDestroy() }
}
