package ro.atenaai

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.RecognitionListener
import android.os.Handler
import android.os.Looper
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.CancellationSignal
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaRecorder
import android.app.AlertDialog
import java.io.File
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {
    private lateinit var keyBox: EditText
    private lateinit var chatBox: TextView
    private lateinit var question: EditText
    private lateinit var status: TextView
    private lateinit var debugBox: TextView
    private lateinit var listenButton: Button
    private lateinit var stopVoiceButton: Button
    private lateinit var speakerButton: Button
    private var voiceOutputEnabled = true
    private var speechRecognizer: SpeechRecognizer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var restartPending = false
    private var standbyMode = false
    private val standbyRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!conversationActive || standbyMode) return
            if (requestBusy || tts?.isSpeaking == true) {
                // Nu intrăm în standby cât timp Matei încă formulează sau rostește răspunsul.
                mainHandler.postDelayed(this, 2_000L)
                return
            }
            enterStandbyNow()
        }
    }
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var conversationActive = false
    private var requestBusy = false
    @Volatile private var bargeInDetected = false
    @Volatile private var listeningDuringTts = false
    private var pendingStartAfterPermission = false
    private val standbyFallbackRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!conversationActive || !standbyMode) return
            if (tts?.isSpeaking == true) {
                mainHandler.postDelayed(this, 1_000L)
            } else {
                startStandbyWakeService()
            }
        }
    }
    private var pendingRouteDestination: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).writeTimeout(20, TimeUnit.SECONDS).build()
    private val prefs by lazy { getSharedPreferences("atena_private", MODE_PRIVATE) }
    private val model = "openai/gpt-oss-20b"
    private val history = mutableListOf<JSONObject>()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        // Rezervă zona barelor Android; controalele nu vor mai ajunge sub bara de navigare.
        tts = TextToSpeech(this, this)
        requestRuntimePermissions()
        conversationActive = prefs.getBoolean("conversation_active", false)
        standbyMode = prefs.getBoolean("standby_mode", false)
        voiceOutputEnabled = prefs.getBoolean("voice_output_enabled", true)
        buildScreen()
        loadConversationHistory()
        if (intent?.action == AtenaService.ACTION_WAKEWORD || intent?.action == AtenaService.ACTION_READ_NOTIFICATION) {
            handleWakeIntent(intent)
        } else {
            consumePendingWakeIntent()
        }
        if (conversationActive) {
            listenButton.contentDescription = "Oprește conversația"
            listenButton.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFF7888.toInt()) }
            status.text = if (standbyMode) "😴 STANDBY • Am urechile ciulite! Spune «Atena» și sar înapoi." else "Matei a revenit. Hai, ce punem la cale? 😎"
        }
    }

    private fun requestRuntimePermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.POST_NOTIFICATIONS)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.RECORD_AUDIO)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (needed.isNotEmpty()) ActivityCompat.requestPermissions(this, needed.toTypedArray(), 44)
    }

    private fun buildScreen() {
        val ink = 0xFF101A3A.toInt()
        val cyan = 0xFF36D9E8.toInt()
        val mint = 0xFF55E6B0.toInt()
        val orange = 0xFFFFB45C.toInt()
        val pink = 0xFFFF7FA8.toInt()
        val lilac = 0xFFB69CFF.toInt()
        val white = 0xFFFFFBFF.toInt()
        val muted = 0xFFCBD4EE.toInt()
        fun rounded(color: Int, radius: Float = 20f, stroke: Int = 0): GradientDrawable =
            GradientDrawable().apply { setColor(color); cornerRadius = radius; if (stroke != 0) setStroke(2, stroke) }
        fun label(value: String, size: Float, color: Int, bold: Boolean = false) =
            TextView(this).apply {
                text = value; textSize = size; setTextColor(color)
                if (bold) setTypeface(null, Typeface.BOLD)
            }
        fun pill(textValue: String, color: Int): TextView =
            label(textValue, 10f, color, true).apply {
                setPadding(12, 7, 12, 7)
                background = rounded(0x332D426D, 30f, color)
            }
        fun actionButton(caption: String, color: Int, action: () -> Unit): Button =
            Button(this).apply {
                text = caption; textSize = 10f; minHeight = 44
                setTextColor(0xFF101A3A.toInt())
                background = rounded(color, 18f)
                setOnClickListener { action() }
            }

        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 8, 12, 8)
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF101A3A.toInt(), 0xFF173B5A.toInt(), 0xFF38245C.toInt()))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(5, 5, 5, 10)
        }
        val titleBlock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleBlock.addView(label("✨ MATEI AI", 25f, white, true))
        titleBlock.addView(label("🤖 PRIETENUL TĂU DIGITAL • GLUME ȘI TREABĂ 🎉", 9f, cyan, true))
        header.addView(titleBlock, LinearLayout.LayoutParams(0, -2, 1f))
        val settingsButton = actionButton("⚙ SETĂRI", lilac) { openMateiSettings() }
        header.addView(settingsButton)
        header.addView(pill("● ONLINE", mint))

        status = label("Salut! Sunt Matei — cu bateriile la 100% și glumele la purtător! 😄", 13f, white, true).apply {
            gravity = Gravity.CENTER
            setPadding(12, 12, 12, 12)
            background = rounded(0xFF263B67.toInt(), 18f, cyan)
        }

        debugBox = label(
            prefs.getString("matei_debug_log", "JURNAL: totul este pregătit ✨") ?: "JURNAL: totul este pregătit ✨",
            10f, orange
        ).apply {
            setPadding(10, 8, 10, 8)
            background = rounded(0xFF252D50.toInt(), 14f, 0xFF765B43.toInt())
            setTextIsSelectable(true)
            setMovementMethod(android.text.method.ScrollingMovementMethod())
        }

        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val notificationsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 10, 12, 10)
            background = rounded(0xFF26345C.toInt(), 20f, lilac)
        }
        notificationsCard.addView(label("📬 MESAJE & NOTIFICĂRI", 12f, lilac, true))
        val notificationActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val enableNotifications = actionButton("ACTIVEAZĂ NOTIFICĂRILE", cyan) {
            try { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            catch (_: Exception) { status.text = "Deschide Setări Android și caută Acces la notificări." }
        }
        val readDeferred = actionButton("CITEȘTE AMÂNATE", orange) { readDeferredNotifications() }
        notificationActions.addView(enableNotifications, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = 5 })
        notificationActions.addView(readDeferred, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 5 })
        notificationsCard.addView(notificationActions)
        content.addView(notificationsCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 9 })

        val accessCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xFF26345C.toInt(), 20f, orange)
            setPadding(12, 10, 12, 10)
        }
        accessCard.addView(label("🧩 ACCESE ȘI PERMISIUNI", 12f, orange, true))
        accessCard.addView(label("Îi dai voie lui Matei să te ajute cu funcțiile telefonului.", 10f, muted).apply { setPadding(0, 3, 0, 7) })
        fun accessButton(caption: String, color: Int, action: () -> Unit) = Button(this).apply {
            text = caption; textSize = 9f; minHeight = 40; setPadding(3, 0, 3, 0)
            setTextColor(white); background = rounded(0xFF35436C.toInt(), 14f, color)
            setOnClickListener {
                try { action() } catch (_: Exception) {
                    status.text = "Nu am putut deschide setarea. Caută opțiunea în Setări Android."
                }
            }
        }
        val accessRow1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        accessRow1.addView(accessButton("♿ ACCESIBILITATE", cyan) {
            startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = 4 })
        accessRow1.addView(accessButton("🔔 NOTIFICĂRI", pink) {
            startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 4 })
        val accessRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        accessRow2.addView(accessButton("📱 UTILIZARE APLICAȚII", lilac) {
            startActivity(Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = 4 })
        accessRow2.addView(accessButton("🔐 PERMISIUNI TELEFON", mint) {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:$packageName")))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 4 })
        accessCard.addView(accessRow1)
        accessCard.addView(accessRow2)
        content.addView(accessCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 9 })

        val settings = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xFF26345C.toInt(), 20f, cyan)
            setPadding(12, 8, 12, 10)
        }
        settings.addView(label("🔑 CONEXIUNE GROQ", 12f, cyan, true))
        keyBox = EditText(this).apply {
            hint = "Cheia Groq API (gsk_...)"
            setSingleLine(true); textSize = 13f
            inputType = 129; setTextColor(white); setHintTextColor(muted)
            setText(prefs.getString("groq_key", ""))
            setPadding(10, 7, 10, 7)
            background = rounded(0xFF17264B.toInt(), 13f, 0xFF5475A5.toInt())
        }
        val keyButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val save = actionButton("SALVEAZĂ CHEIA", mint) {
            val key = keyBox.text.toString().trim().removePrefix("Bearer ").trim()
            prefs.edit().putString("groq_key", key).apply()
            status.text = if (key.isBlank()) "Introdu cheia Groq API." else "Cheia este salvată pe telefon. ✅"
        }
        val test = actionButton("TEST INTERNET 🌐", orange) { testConnection() }
        keyButtons.addView(save, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = 4 })
        keyButtons.addView(test, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 4 })
        settings.addView(keyBox)
        settings.addView(keyButtons)
        content.addView(settings, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 9 })

        chatBox = label("Salut! Sunt Matei! 🤖\n\nApasă microfonul și intrăm în acțiune. Vorbești, îți răspund cu voce, apoi te ascult din nou. Iar dacă mă strigi «Atena», sar din standby mai repede decât o pisică după laser! 🐈⚡", 15f, white)
        chatBox.setPadding(14, 14, 14, 14)
        val chatCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xFF18294D.toInt(), 21f, lilac)
            setPadding(5, 5, 5, 5)
        }
        chatCard.addView(label("💬 DISCUȚIA NOASTRĂ • TU VORBEȘTI, EU MĂ PRIND 😄", 11f, lilac, true).apply { setPadding(9, 7, 9, 5) })
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(chatBox)
        }
        chatCard.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        content.addView(chatCard, LinearLayout.LayoutParams(-1, (220 * resources.displayMetrics.density).toInt()).apply { bottomMargin = 8 })

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        question = EditText(this).apply {
            hint = "Scrie-i ceva lui Matei…"
            textSize = 14f; setTextColor(white); setHintTextColor(muted)
            setSingleLine(false); minLines = 1; maxLines = 2
            setPadding(12, 8, 12, 8)
            background = rounded(0xFF17264B.toInt(), 16f, cyan)
        }
        val send = actionButton("TRIMITE ➤", cyan) { sendQuestion() }
        inputRow.addView(question, LinearLayout.LayoutParams(0, -2, 1f))
        inputRow.addView(send, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = 6 })

        listenButton = Button(this).apply {
            text = "🎙️"
            textSize = 34f; minHeight = 0; minWidth = 0; isAllCaps = false
            contentDescription = "Pornește conversația"
            setTextColor(0xFF10243A.toInt())
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(mint, cyan, lilac)).apply {
                shape = GradientDrawable.OVAL
                setStroke(3, white)
            }
            setPadding(0, 0, 0, 0)
            elevation = 12f
            setOnClickListener { toggleConversation() }
        }
        speakerButton = actionButton("🔊 DIFUZOR PORNIT", mint) { toggleVoiceOutput() }.apply {
            setTextColor(0xFF10243A.toInt())
        }
        stopVoiceButton = actionButton("⏹  OPREȘTE VOCEA", pink) { stopAtenaVoice() }.apply {
            setTextColor(white)
        }
        updateSpeakerButton()

        root.addView(header)
        root.addView(status, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 7 })
        root.addView(debugBox, LinearLayout.LayoutParams(-1, (48 * resources.displayMetrics.density).toInt()).apply { bottomMargin = 7 })
        val bodyScroll = ScrollView(this).apply {
            isFillViewport = false
            addView(content)
        }
        root.addView(bodyScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(inputRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 7 })
        val micSize = (72 * resources.displayMetrics.density).toInt()
        root.addView(listenButton, LinearLayout.LayoutParams(micSize, micSize).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = (5 * resources.displayMetrics.density).toInt()
        })
        val voiceControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        voiceControls.addView(speakerButton, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = 4 })
        voiceControls.addView(stopVoiceButton, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 4 })
        root.addView(voiceControls, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 4 })
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val density = resources.displayMetrics.density
            view.setPadding(                (12 * density).toInt(),
                (8 * density).toInt() + bars.top,
                (12 * density).toInt(),
                (8 * density).toInt() + bars.bottom
            )
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }

    private var voiceRecorder: MediaRecorder? = null
    private var voiceEnrollmentDialog: AlertDialog? = null
    private var voiceSampleIndex = 0
    private val voiceEnrollmentPhrases = listOf(
        "Matei, recunoaște vocea mea și ascultă numai comenzile mele.",
        "Eu sunt proprietarul acestui telefon și autorizez comenzile vocale.",
        "Matei AI, aceasta este vocea mea pentru confirmarea identității."
    )

    private fun openMateiSettings() {
        val options = arrayOf("Înregistrare voce – 3 fraze", "Cheia Groq și test internet", "Permisiuni și acces Android")
        AlertDialog.Builder(this)
            .setTitle("SETĂRI MATEI AI")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> startVoiceEnrollment()
                    1 -> {
                        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 8) }
                        panel.addView(keyBox)
                        AlertDialog.Builder(this).setTitle("GROQ").setView(panel)
                            .setPositiveButton("SALVEAZĂ") { _, _ ->
                                val key = keyBox.text.toString().trim().removePrefix("Bearer ").trim()
                                prefs.edit().putString("groq_key", key).apply()
                                status.text = if (key.isBlank()) "Introdu cheia Groq API." else "Cheia Groq a fost salvată."
                            }.setNeutralButton("TEST INTERNET") { _, _ -> testConnection() }.setNegativeButton("ÎNCHIDE", null).show()
                    }
                    2 -> startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:$packageName")))
                }
            }.setNegativeButton("ÎNCHIDE", null).show()
    }

    // Înregistrează trei mostre audio distincte. Mostrele sunt salvate privat pe telefon.
    // Acestea constituie înrolarea audio; nu sunt prezentate ca verificare biometrică
    // până când nu este integrat un motor real de speaker-embedding/comparare.
    private fun startVoiceEnrollment() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 45)
            status.text = "Acordă permisiunea microfonului și apasă din nou SETĂRI → Înregistrare voce."
            return
        }
        voiceSampleIndex = 0
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 12, 24, 8) }
        val instruction = TextView(this).apply { textSize = 16f; setPadding(0, 8, 0, 12) }
        val progress = TextView(this).apply { textSize = 13f }
        val record = Button(this).apply { text = "ÎNREGISTREAZĂ FRAZA" }
        content.addView(instruction)
        content.addView(progress)
        content.addView(record)
        val dialog = AlertDialog.Builder(this).setTitle("ÎNROLARE VOCE – 3 MOSTRE")
            .setView(content).setNegativeButton("ANULEAZĂ", null).create()
        voiceEnrollmentDialog = dialog
        fun updatePrompt() {
            instruction.text = "Citește cu voce normală, clar și fără grabă:\\n\\n„${voiceEnrollmentPhrases[voiceSampleIndex]}”"
            progress.text = "Mostra ${voiceSampleIndex + 1} din 3"
            record.text = "ÎNREGISTREAZĂ FRAZA ${voiceSampleIndex + 1}"
            record.isEnabled = true
        }
        record.setOnClickListener {
            record.isEnabled = false
            val dir = File(filesDir, "voice_profile").apply { mkdirs() }
            val output = File(dir, "sample_${voiceSampleIndex + 1}.m4a")
            try {
                @Suppress("DEPRECATION")
                val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
                voiceRecorder = recorder
                recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioSamplingRate(16000)
                recorder.setAudioEncodingBitRate(64000)
                recorder.setOutputFile(output.absolutePath)
                recorder.prepare()
                recorder.start()
                progress.text = "Înregistrez... continuă să citești fraza."
                mainHandler.postDelayed({
                    try {
                        voiceRecorder?.stop()
                        voiceRecorder?.release()
                        voiceRecorder = null
                        prefs.edit().putString("voice_sample_${voiceSampleIndex + 1}", output.absolutePath).apply()
                        voiceSampleIndex++
                        if (voiceSampleIndex < voiceEnrollmentPhrases.size) updatePrompt()
                        else {
                            prefs.edit().putBoolean("voice_enrollment_recorded", true).apply()
                            instruction.text = "Cele trei mostre audio au fost salvate pe telefon."
                            progress.text = "ATENȚIE: înregistrările sunt salvate, dar verificarea biometrică a vorbitorului nu este încă activă."
                            record.text = "ÎNCHIDE"
                            record.isEnabled = true
                            record.setOnClickListener { dialog.dismiss() }
                            status.text = "Profilul audio a fost înregistrat: 3 mostre. Identitatea vocală nu este încă verificată automat."
                        }
                    } catch (e: Exception) {
                        try { voiceRecorder?.release() } catch (_: Exception) {}
                        voiceRecorder = null
                        progress.text = "Înregistrarea a eșuat: ${e.message ?: "eroare microfon"}"
                        record.isEnabled = true
                    }
                }, 5000)
            } catch (e: Exception) {
                try { voiceRecorder?.release() } catch (_: Exception) {}
                voiceRecorder = null
                progress.text = "Nu pot porni microfonul: ${e.message ?: "eroare"}"
                record.isEnabled = true
            }
        }
        updatePrompt()
        dialog.setOnDismissListener {
            try { voiceRecorder?.stop() } catch (_: Exception) {}
            try { voiceRecorder?.release() } catch (_: Exception) {}
            voiceRecorder = null
        }
        dialog.show()
    }

    private var notificationKeysAfterSpeech: Set<String> = emptySet()

    private fun removePendingNotifications(keys: Set<String>) {
        if (keys.isEmpty()) return
        val prefs = getSharedPreferences("atena_notifications", MODE_PRIVATE)
        val old = try { JSONArray(prefs.getString("pending", "[]")) } catch (_: Exception) { JSONArray() }
        val updated = JSONArray()
        for (i in 0 until old.length()) {
            val item = old.optJSONObject(i) ?: continue
            if (!keys.contains(item.optString("key"))) updated.put(item)
        }
        prefs.edit().putString("pending", updated.toString()).apply()
        notificationKeysAfterSpeech = emptySet()
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty()
        return enabled.split(':').any { it.contains(packageName, ignoreCase = true) }
    }

    private fun isMateiAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        return enabled.split(':').any { it.contains("MateiAccessibilityService", ignoreCase = true) }
    }

    private fun normalizeMessageCommand(value: String): String =
        value.lowercase(Locale("ro", "RO"))
            .replace("ă", "a").replace("â", "a").replace("î", "i")
            .replace("ș", "s").replace("ş", "s").replace("ț", "t").replace("ţ", "t")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

    private fun normalizeWakePhrase(value: String): String =
        normalizeMessageCommand(value)
            .replace(Regex("\\bathena\\b"), "atena")
            .replace(Regex("\\ba\\s+tena\\b"), "atena")
            .replace(Regex("\\ba\\s+te\\s+na\\b"), "atena")

    private fun containsWakePhrase(value: String): Boolean =
        Regex("\\batena\\b").containsMatchIn(normalizeWakePhrase(value))

    private fun isDeferredReadRequest(value: String): Boolean {
        val n = normalizeMessageCommand(value)
        val asksRead = n.contains("citeste") || n.contains("citeste mi") || n.contains("citeste mesajele")
        val asksDeferred = n.contains("amanat") || n.contains("amanate") ||
            n.contains("mai tarziu") || n.contains("notificarile") || n.contains("mesajele amanate")
        return asksRead && asksDeferred
    }

    private fun isPositiveNotificationReadChoice(value: String): Boolean {
        val n = normalizeMessageCommand(value)
        if (n.isBlank()) return false
        return n == "da" || n == "sigur" || n == "bine" || n == "acum" ||
            n == "citeste" || n == "citesc" || n == "citeste acum" ||            n == "citesc acum" || n == "citeste l" || n == "citeste l acum" ||
            n == "citeste l te rog" || n == "da citeste" || n == "da citeste acum" ||
            n == "da citesc" || n == "citeste mesajul" || n == "citeste mesajele" ||
            n == "citeste mi mesajul" || n == "citeste l te rog acum" ||
            n.startsWith("citeste mesaj") || n.startsWith("citesc mesaj")
    }

    private fun isLatestReadRequest(value: String): Boolean {
        val n = normalizeMessageCommand(value)
        if (isDeferredReadRequest(value)) return false
        val asksRead = n.contains("citeste") || n.contains("citesc") ||
            n.contains("citeste l") || n.contains("citeste-l")
        val asksEmail = n.contains("email") || n.contains("e mail") || n.contains("mail")
        val asksMessage = n.contains("mesaj") || n.contains("continut") || n.contains("mail")
        return n == "citeste" || n == "citesc" || n == "acum" ||
            n == "citeste acum" || n == "citesc acum" ||
            n == "citeste l" || n == "citeste l acum" || n == "citeste l acum te rog" ||
            (asksRead && (asksEmail || asksMessage || n.contains("l acum") || n.contains("l te rog"))) ||
            n.startsWith("ce scrie in") || n.startsWith("spune mi ce scrie") ||
            n.contains("citeste mi") || n.contains("citeste tot") ||
            n.contains("citeste mesaj") || n.contains("citeste email") ||
            n.contains("citeste e mail") || n.contains("citeste mail") ||
            n.contains("citeste ultimul") ||
            n.contains("cine ti a trimis") || n.contains("cine mi a trimis") ||
            (n.contains("de la cine") && (n.contains("mesaj") || n.contains("scris") || asksEmail)) ||
            n.contains("cine mi a scris") || n.contains("cine ti a scris") ||
            n.contains("cine este expeditorul")
    }

    private fun readDeferredNotifications() {
        val notificationPrefs = getSharedPreferences("atena_notifications", MODE_PRIVATE)
        notificationPrefs.edit().putBoolean("awaiting_read_choice", false).apply()
        val raw = notificationPrefs.getString("pending", "[]") ?: "[]"
        val items = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        if (items.length() == 0) {
            val reply = if (isNotificationListenerEnabled()) "Nu ai notificări amânate." else "Nu am acces la notificările telefonului. Activează ACCES LA NOTIFICĂRI pentru Matei și apoi mesajele vor putea fi păstrate și citite."
            append("\\nMatei: $reply\\n")
            speak(reply)
            return
        }
        val lines = mutableListOf<String>()
        val keys = linkedSetOf<String>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val app = item.optString("app", "o aplicație")
            val title = item.optString("title", "expeditor necunoscut")
            val isGmail = item.optString("package") == "com.google.android.gm" || app.contains("gmail", ignoreCase = true)
            val body = if (isGmail) "" else item.optString("text", "")
            val detail = listOf(title, body).filter { it.isNotBlank() }.distinct().joinToString(". ")
            lines.add(if (isGmail) "E-mail nou în Gmail, de la $title." else "$app, de la $title: ${detail.ifBlank { "conținutul nu este disponibil în notificare" }}")
            item.optString("key").takeIf { it.isNotBlank() }?.let { keys.add(it) }
        }
        notificationKeysAfterSpeech = keys
        val reply = "Ai ${lines.size} notificări amânate. " + lines.joinToString(". ")
        append("\\nMatei: $reply\\n")
        speak(reply)
    }

    private fun readLatestPendingNotification() {
        val prefs = getSharedPreferences("atena_notifications", MODE_PRIVATE)
        prefs.edit().putBoolean("awaiting_read_choice", false).apply()
        val items = try { JSONArray(prefs.getString("pending", "[]")) } catch (_: Exception) { JSONArray() }
        if (items.length() == 0) {
            val reply = if (isNotificationListenerEnabled()) "Nu ai notificări noi în așteptare." else "Accesul la notificări este dezactivat. Activează ACCES LA NOTIFICĂRI pentru Matei în setările Android."
            append("\\nMatei: $reply\\n")
            speak(reply)
            return
        }
        val item = items.optJSONObject(items.length() - 1)
        if (item == null) { speak("Nu pot identifica notificarea."); return }
        val app = item.optString("app", "aplicație")
        val sender = item.optString("title", "expeditor necunoscut")
        val isGmail = item.optString("package") == "com.google.android.gm" ||
            app.contains("gmail", ignoreCase = true)
        val body = item.optString("text", "")
        val reply = if (isGmail) {
            "Ai primit un e-mail în Gmail de la $sender. Deschide Gmail pentru a-l citi."
        } else if (body.isBlank() || body == sender) {
            "Notificare de la $sender în $app. Android nu a transmis conținutul mesajului în notificare."
        } else {
            "Mesaj de la $sender în $app. $body"
        }
        notificationKeysAfterSpeech = item.optString("key").takeIf { it.isNotBlank() }?.let { setOf(it) } ?: emptySet()
        append("\\nMatei: $reply\\n")
        speak(reply)
    }

    private fun logDiagnostic(message: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", Locale("ro", "RO")).format(java.util.Date())
        val old = prefs.getString("matei_debug_log", "") ?: ""
        val lines = (old.lines().filter { it.isNotBlank() } + "$stamp  $message").takeLast(12)
        val saved = lines.joinToString("\n")
        prefs.edit().putString("matei_debug_log", saved).apply()
        if (::debugBox.isInitialized) debugBox.text = saved
    }

    private fun prepareConfirmedMessage(command: String): Boolean {
        // Corectăm variantele frecvente produse de recunoașterea vocală pentru WhatsApp.
        val raw = command.trim().replace(
            Regex("(?i)\\b(?:o\\s*azap|uatsap|watsap|vatsap|what'?s\\s*app|whats\\s*app)\\b"),
            "WhatsApp"
        )
        // Cerem accesul la agendă ÎNAINTE de a încerca potrivirea numelui.
        // Păstrăm comanda și o reluăm automat după acordarea permisiunii.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putString("pending_message_command", raw).apply()
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.READ_CONTACTS), 46)
            speak("Am nevoie de acces la contacte ca să identific destinatarul. Acordă permisiunea o singură dată și continui automat.")
            return true
        }
        val low = raw.lowercase(Locale("ro", "RO"))
        val app = when {
            low.contains("whatsapp") -> "WhatsApp"
            low.contains("messenger") || low.contains("facebook") -> "Messenger"
            low.contains("tiktok") -> "TikTok"
            low.contains("sms") || low.contains("mesaj text") -> "SMS"
            else -> "WhatsApp"
        }
        val appPackage = when (app) {
            "WhatsApp" -> "com.whatsapp"
            "Messenger" -> "com.facebook.orca"
            "TikTok" -> "com.zhiliaoapp.musically"
            else -> "com.google.android.apps.messaging"
        }
        var recipient = Regex("(?i)(?:către|catre|lui)\\s+(.+?)(?=\\s+(?:pe\\s+)?(?:whatsapp|messenger|facebook|tiktok|sms)\\b|:|$)").find(raw)?.groupValues?.getOrNull(1)?.trim()
            ?: Regex("(?i)(?:whatsapp|messenger|facebook|tiktok|sms)\\s+(?:către|catre|lui)\\s+(.+?)(?=:|$)").find(raw)?.groupValues?.getOrNull(1)?.trim()
        var message = raw.substringAfter(":", "").trim()
            .replace(Regex("(?i)^(?:pe\\s+)?(?:whatsapp|messenger|facebook|tiktok|sms)\\s*:\\s*"), "")
            .replace(Regex("(?i)^(?:către|catre|lui)\\s+.+?:\\s*"), "")
            .trim()

        // Dictare naturală fără două puncte: „trimite pe WhatsApp Marina 1 am plecat”.
        // Identificăm cel mai lung nume din agendă aflat la începutul textului rămas,
        // iar tot ce urmează devine conținutul mesajului.
        if (message.isBlank() || recipient.isNullOrBlank()) {
            val appMatch = Regex("(?i)\\b(?:whatsapp|messenger|facebook|tiktok|sms)\\b").find(raw)
            if (appMatch != null) {
                var remainder = raw.substring(appMatch.range.last + 1).trim()
                remainder = remainder.replace(Regex("(?i)^(?:către|catre|lui)\\s+"), "").trim()
                if (remainder.contains(":")) {
                    val pair = remainder.split(":", limit = 2)
                    if (pair.size == 2) {
                        recipient = pair[0].trim()
                        message = pair[1].trim()
                    }
                } else {
                    val contacts = mutableListOf<String>()
                    try {
                        contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME),
                            null, null, null)?.use { cur ->
                            val index = cur.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                            while (cur.moveToNext()) cur.getString(index)?.trim()?.takeIf { it.isNotBlank() }?.let { contacts.add(it) }
                        }
                    } catch (_: Exception) {}
                    val matched = contacts.distinct().filter { name ->
                        remainder.startsWith(name, ignoreCase = true) &&
                            (remainder.length == name.length || remainder[name.length].isWhitespace())
                    }.maxByOrNull { it.length }
                    if (matched != null) {
                        recipient = matched
                        message = remainder.substring(matched.length).trim()
                    }
                }
            }
        }
        if (recipient.isNullOrBlank() || message.isBlank()) {
            logDiagnostic("MESAJ: nu am putut separa destinatarul și textul. Comandă: $raw")
            speak("Spune aplicația, numele destinatarului și textul mesajului după două puncte. De exemplu: trimite pe WhatsApp către Marina 1: Ajung în zece minute.")
            return true
        }
        val matches = mutableListOf<Pair<String, String>>()
        try {
            contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, null)?.use { cur ->
                val ni = cur.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val pi = cur.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cur.moveToNext()) {
                    val name = cur.getString(ni) ?: continue
                    val number = cur.getString(pi) ?: continue
                    if (name.equals(recipient, true) || name.contains(recipient, true)) {
                        if (matches.none { it.second == number }) matches.add(name to number)
                    }                }
            }
        } catch (_: Exception) {}
        if (matches.isEmpty()) {
            logDiagnostic("MESAJ: contactul '$recipient' nu a fost găsit în agendă.")
            speak("Nu găsesc contactul $recipient în agendă. Verifică numele sau salvează numărul în contacte.")
            return true
        }
        if (matches.size > 1) {
            speak("Am găsit mai multe contacte pentru $recipient. Spune-mi numele complet exact, ca să nu trimit mesajul persoanei greșite.")
            return true
        }
        val (name, number) = matches.first()
        logDiagnostic("MESAJ: destinatar identificat '$name', aplicație $app. Aștept confirmarea.")
        prefs.edit().putString("pending_message_app", app)
            .putString("pending_message_package", appPackage)
            .putString("pending_message_name", name)
            .putString("pending_message_number", number)
            .putString("pending_message_text", message)
            .putBoolean("pending_message_confirmation", true).apply()
        val confirmation = "Trimit mesajul prin $app către $name. Textul este: $message. Confirmi trimiterea?"
        append("\\nMatei: $confirmation\\n")
        speak(confirmation)
        return true
    }

    private fun prepareConfirmedCall(command: String): Boolean {
        val raw = command.trim()
        val target = Regex("(?i)^(?:(?:te rog|poți să|poti sa|vreau să|vreau sa)\\s+)*(?:sună|suna|sun\\s+o|apelează|apeleaza|formează|formeaza|dă un telefon|da un telefon)(?:-l|-o)?\\s+(?:(?:pe|la|către|catre|lui)\\s+)?(.+)$")
            .find(raw)?.groupValues?.getOrNull(1)?.trim()?.trimEnd('.', ',', ' ')
        if (target.isNullOrBlank()) {
            logDiagnostic("APEL: comanda nu a putut fi interpretată: $raw")
            speak("Spune numele persoanei sau numărul de telefon. De exemplu: sună pe Marina.")
            return true
        }
        val cleanTarget = target.replace(Regex("(?i)^(numărul|numarul)\\s+"), "").trim()
        val digits = cleanTarget.filter { it.isDigit() }
        var name = cleanTarget
        var number = ""
        if (digits.length >= 7 && digits.length >= cleanTarget.count { it.isLetter() }) {
            number = cleanTarget
            name = cleanTarget
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                prefs.edit().putString("pending_call_target", target).apply()
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.READ_CONTACTS), 48)
                speak("Am nevoie de acces la contacte ca să găsesc persoana. Acordă permisiunea și repetă comanda.")
                return true
            }
            val matches = mutableListOf<Pair<String, String>>()
            try {
                contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                    null, null, null
                )?.use { cur ->
                    val ni = cur.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    val pi = cur.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    while (cur.moveToNext()) {
                        val contactName = cur.getString(ni) ?: continue
                        val contactNumber = cur.getString(pi) ?: continue
                        if (contactName.equals(target, true) || contactName.contains(target, true)) {
                            if (matches.none { it.second == contactNumber }) matches.add(contactName to contactNumber)
                        }
                    }
                }
            } catch (_: Exception) {}
            if (matches.isEmpty()) {
                logDiagnostic("APEL: contactul '$target' nu a fost găsit în agendă.")
                speak("Nu găsesc contactul $target în agendă. Verifică numele sau spune numărul.")
                return true
            }
            if (matches.size > 1) {
                speak("Am găsit mai multe persoane pentru $target. Spune numele complet exact.")
                return true
            }
            name = matches.first().first
            number = matches.first().second
        }
        logDiagnostic("APEL: destinatar identificat '$name' ($number). Aștept confirmarea vocală.")
        prefs.edit().putString("pending_call_name", name)
            .putString("pending_call_number", number)
            .putBoolean("pending_call_confirmation", true).apply()
        val confirmation = "Vrei să apelez acum pe $name?"
        append("\\nMatei: $confirmation\\n")
        speak(confirmation)
        return true
    }

    // Normalizează confirmările vorbite; refuzul are întotdeauna prioritate.
    private fun isNegativeActionConfirmation(normalized: String): Boolean {
        return normalized == "nu" ||
            normalized.startsWith("nu ") ||
            normalized.contains("anuleaza") ||
            normalized.contains("renunta") ||
            normalized.contains("opreste") ||
            normalized.contains("nu trimite") ||
            normalized.contains("nu suna") ||
            normalized.contains("nu apela") ||
            normalized.contains("nu confirma")
    }

    private fun handlePendingCallConfirmation(answer: String): Boolean {
        if (!prefs.getBoolean("pending_call_confirmation", false)) return false
        val normalized = normalizeMessageCommand(answer)
        val no = isNegativeActionConfirmation(normalized)
        val yes = !no && (
            normalized in setOf("da", "ok", "okay", "sigur", "confirm", "confirma", "confirmat",
                "da suna", "da suna acum", "suna", "suna acum", "apeleaza", "apeleaza acum",
                "formeaza", "da telefon", "poti suna", "poti sa suni", "poti apela",
                "executa", "continua", "mergi mai departe") ||
            normalized.startsWith("da ") ||
            normalized.startsWith("confirm ") ||
            normalized.startsWith("confirma ") ||
            normalized.startsWith("suna ") ||
            normalized.startsWith("apeleaza ") ||
            normalized.startsWith("poti sa suni") ||
            normalized.startsWith("poti sa apelezi")
        )
        if (!yes && !no) {
            speak("Confirmi apelul sau îl anulez? Spune da sau nu.")
            return true
        }
        if (no) {
            clearPendingCall()
            speak("Am anulat apelul. Nu am sunat.")
            return true
        }
        val number = prefs.getString("pending_call_number", "").orEmpty()
        if (number.isBlank()) {
            clearPendingCall()
            speak("Numărul nu mai este disponibil. Repetă comanda.")
            return true
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CALL_PHONE), 47)
            speak("Android îmi cere permisiunea pentru efectuarea apelurilor. Acord-o ca să pot suna.")
            return true
        }
        placeConfirmedCall()
        return true
    }

    private fun clearPendingCall() {
        prefs.edit().remove("pending_call_confirmation").remove("pending_call_name").remove("pending_call_number").remove("pending_call_target").apply()
    }

    private fun placeConfirmedCall() {
        val number = prefs.getString("pending_call_number", "").orEmpty()
        val name = prefs.getString("pending_call_name", "contact").orEmpty()
        if (number.isBlank()) {
            clearPendingCall()
            speak("Nu mai am numărul de apelat.")
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            speak("Permisiunea de apelare nu este activă. Nu am efectuat apelul.")
            return
        }
        try {
            val dialNumber = number.filter { it.isDigit() || it == '+' }
            val intent = Intent(Intent.ACTION_CALL, android.net.Uri.fromParts("tel", dialNumber, null))
            startActivity(intent)
            logDiagnostic("APEL: Android a acceptat deschiderea apelului către $name ($number).")
            status.text = "Apel în curs către $name."
            append("\\nMatei: Apelez $name.\\n")
            clearPendingCall()
        } catch (e: Exception) {
            logDiagnostic("APEL EȘUAT către $name: ${e.javaClass.simpleName}: ${e.message ?: "fără detalii"}")
            speak("Nu am putut iniția apelul către $name. Am păstrat eroarea în jurnalul de pe ecran.")
        }
    }

    private fun handlePendingMessageConfirmation(answer: String): Boolean {
        if (!prefs.getBoolean("pending_message_confirmation", false)) return false
        val normalized = normalizeMessageCommand(answer)
        val no = isNegativeActionConfirmation(normalized)
        val yes = !no && (
            normalized in setOf(
                "da", "ok", "okay", "sigur", "confirm", "confirma", "confirmat",                "trimite", "trimite mesajul", "trimite mesaj", "trimite acum",
                "trimite mesajul acum", "da trimite", "da trimite mesajul",
                "da confirma", "poti trimite", "poti sa trimiti", "poate trimite",
                "executa", "continua", "mergi mai departe", "este in regula"
            ) ||
            normalized.startsWith("da ") ||
            normalized.startsWith("confirm ") ||
            normalized.startsWith("confirma ") ||
            normalized.startsWith("trimite ") ||
            normalized.startsWith("poti sa trimiti") ||
            normalized.startsWith("poti trimite") ||
            normalized.startsWith("sigur ")
        )
        if (!yes && !no) {
            // Nu păstrăm confirmarea în așteptare: evităm bucla în care Matei
            // își aude propria întrebare și o repetă la nesfârșit.
            prefs.edit().remove("pending_message_confirmation").remove("pending_message_app")
                .remove("pending_message_package").remove("pending_message_name")
                .remove("pending_message_number").remove("pending_message_text").apply()
            prefs.edit().putBoolean("matei_send_armed", false).apply()
            logDiagnostic("WHATSAPP: răspuns neclar la confirmare; mesajul NU a fost trimis, confirmarea a fost închisă.")
            speak("Nu am înțeles confirmarea. Nu am trimis mesajul. Repetă comanda când dorești.")
            return true
        }
        if (no) {
            prefs.edit().remove("pending_message_confirmation").remove("pending_message_app")
                .remove("pending_message_package").remove("pending_message_name")
                .remove("pending_message_number").remove("pending_message_text").apply()
            speak("Am anulat. Nu am trimis mesajul.")
            return true
        }
        val app = prefs.getString("pending_message_app", "WhatsApp") ?: "WhatsApp"
        val pkg = prefs.getString("pending_message_package", "com.whatsapp") ?: "com.whatsapp"
        val name = prefs.getString("pending_message_name", "") ?: ""
        val number = prefs.getString("pending_message_number", "") ?: ""
        val message = prefs.getString("pending_message_text", "") ?: ""
        if (number.isBlank() || message.isBlank()) {
            speak("Datele mesajului nu mai sunt disponibile. Repetă comanda.")
            prefs.edit().remove("pending_message_confirmation").remove("pending_message_app")
                .remove("pending_message_package").remove("pending_message_name")
                .remove("pending_message_number").remove("pending_message_text").apply()
            return true
        }
        if (app == "WhatsApp" && !isMateiAccessibilityEnabled()) {
            prefs.edit().putBoolean("matei_send_armed", false).apply()
            logDiagnostic("WHATSAPP: serviciul de accesibilitate Matei nu este activ; trimiterea automată nu poate continua.")
            prefs.edit().remove("pending_message_confirmation").remove("pending_message_app")
                .remove("pending_message_package").remove("pending_message_name")
                .remove("pending_message_number").remove("pending_message_text").apply()
            speak("Accesibilitatea Matei nu este activă. Nu am trimis mesajul. Activeaz-o și repetă comanda.")
            return true
        }
        val digits = number.filter { it.isDigit() }
        val international = when {
            digits.startsWith("00") -> digits.drop(2)
            digits.startsWith("0") && digits.length >= 10 -> "4" + digits
            digits.startsWith("40") -> digits
            else -> digits
        }
        prefs.edit().putBoolean("matei_send_armed", app == "WhatsApp").putBoolean("matei_send_clicked", false)
            .putString("matei_send_package", pkg).putString("matei_send_text", message)
            .putString("matei_send_result", "Aștept deschiderea aplicației $app")
            .putLong("matei_send_armed_at", System.currentTimeMillis()).apply()
        logDiagnostic("MESAJ: confirmat pentru $name în $app. Deschid aplicația cu textul: $message")
        try {
            val uri = if (app == "WhatsApp") {
                android.net.Uri.parse("whatsapp://send").buildUpon()
                    .appendQueryParameter("phone", international)
                    .appendQueryParameter("text", message).build()
            } else if (app == "SMS") {
                android.net.Uri.parse("smsto:$number").buildUpon().appendQueryParameter("sms_body", message).build()
            } else {
                prefs.edit().putBoolean("matei_send_armed", false)
                    .remove("pending_message_confirmation").remove("pending_message_app")
                    .remove("pending_message_package").remove("pending_message_name")
                    .remove("pending_message_number").remove("pending_message_text").apply()
                speak("$app nu permite trimiterea automată sigură. Mesajul nu a fost trimis.")
                return true
            }
            val launch = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (app == "WhatsApp") launch.setPackage("com.whatsapp")
            if (launch.resolveActivity(packageManager) == null) throw IllegalStateException("Aplicația $app nu este instalată sau nu acceptă linkul de trimitere.")
            startActivity(launch)
            logDiagnostic("MESAJ: conversația $name deschisă în $app. Textul este verificat de serviciul de accesibilitate înainte de apăsarea Trimite.")
            status.text = "Am deschis conversația cu $name. Verific textul înainte de trimitere."
            prefs.edit().remove("pending_message_confirmation").remove("pending_message_app")
                .remove("pending_message_package").remove("pending_message_name")
                .remove("pending_message_number").remove("pending_message_text").apply()
        } catch (e: Exception) {
            prefs.edit().putBoolean("matei_send_armed", false)
                .remove("pending_message_confirmation").remove("pending_message_app")
                .remove("pending_message_package").remove("pending_message_name")
                .remove("pending_message_number").remove("pending_message_text")
                .putString("matei_send_result", "NU TRIMIS: ${e.javaClass.simpleName}: ${e.message ?: "eroare fără detalii"}").apply()
            logDiagnostic("MESAJ EȘUAT: ${e.javaClass.simpleName}: ${e.message ?: "eroare fără detalii"}")
            status.text = "MESAJ NETRIMIS — vezi jurnalul de erori de pe ecran."
            speak("Nu am putut deschide conversația. Mesajul nu a fost trimis. Eroarea rămâne afișată.")
        }
        return true
    }

    private fun handleScreenCommand(prompt: String): Boolean {
        val n = normalizeMessageCommand(prompt)
        val closeScreen = listOf(
            "blocheaza ecranul", "blocheaza telefonul", "incuie ecranul", "incuie telefonul",
            "inchide ecranul", "stinge ecranul", "opreste ecranul",
            "lock screen", "lock the screen", "lock phone", "lock the phone", "turn off screen"
        ).any { n.contains(it) }
        val openScreen = listOf(
            "deblocheaza ecranul telefonului", "deblocheaza ecranul", "deblocheaza telefonul",
            "descuie ecranul", "descuie telefonul", "deschide ecranul", "porneste ecranul", "aprinde ecranul",
            "unlock the screen", "unlock screen", "unlock the phone", "unlock phone",
            "open the screen", "open screen", "turn on screen", "wake the screen"
        ).any { n.contains(it) }
        if (!closeScreen && !openScreen) return false
        if (closeScreen) {
            if (!isMateiAccessibilityEnabled()) {
                speak("Pentru a închide ecranul, activează serviciul de accesibilitate Matei din Setări.")
                return true
            }
            // Intrăm întâi în standby ca serviciul permanent să poată auzi „Atena”
            // după ce ecranul se stinge. Nu lăsăm microfonul activității să fie singurul ascultător.
            enterStandbyNow()
            mainHandler.postDelayed({
                if (!MateiAccessibilityService.lockScreen()) {
                    logDiagnostic("SCREEN OFF: Android nu a permis blocarea ecranului prin AccessibilityService.")
                }
            }, 2400L)
            return true
        }
        try {
            val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
            @Suppress("DEPRECATION")
            val wake = pm.newWakeLock(
                android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "MateiAI:VoiceScreenOn"
            )
            wake.acquire(5_000L)
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val reply = "Ecranul este activ. Sunt aici, spune-mi!"
            append("\nMatei: $reply\n")
            speak(reply)
        } catch (e: Exception) {
            status.text = "Nu am putut aprinde ecranul: ${e.message}"
            logDiagnostic("SCREEN ON ERROR: ${e.message}")
        }
        return true
    }

    private fun handleAppCommand(prompt: String): Boolean {
        val text = prompt.trim()
        val lower = text.lowercase(Locale("ro", "RO"))
        val actionCommand = Regex("(?i)^(deschide|pornește|porneste|caută|cauta|redă|reda|pune|ascultă|asculta|vreau să ascult|vreau sa ascult|du-mă|du ma|creează|creeaza|calculează|calculeaza|găsește|gaseste|trimite|expediază|expediaza|scrie)\\b").containsMatchIn(text)
        val hasYouTube = lower.contains("youtube") || lower.contains("you tube")
        val hasRouteIntent = listOf("cursă", "cursa", "traseu", "rută", "ruta", "navighează", "navigheaza", "du-mă", "du ma", "mergi la", "ajung la").any { lower.contains(it) }
        val hasNavigationApp = lower.contains("waze") || lower.contains("google maps") || lower.contains("maps")
        val messageIntentText = lower.replace(
            Regex("(?i)\\b(?:o\\s*azap|uatsap|watsap|vatsap|what'?s\\s*app|whats\\s*app)\\b"),
            "whatsapp"
        )
        val hasMessageIntent = (messageIntentText.contains("mesaj") && (
                messageIntentText.contains("trimite") || messageIntentText.contains("scrie") ||
                    messageIntentText.contains("expedia") || messageIntentText.contains("spune-i") ||
                    messageIntentText.contains("spune i")
            )) ||
            listOf("trimite pe whatsapp", "trimite pe messenger", "trimite pe facebook",
                "trimite pe tiktok", "trimite sms").any { messageIntentText.contains(it) } ||
            (messageIntentText.contains("whatsapp") &&
                Regex("(?i)\\b(?:catre|către|lui|pe)\\b").containsMatchIn(messageIntentText))
        val hasCallIntent = Regex("(?i)\\b(?:sună|suna|sun\\s+o|apelează|apeleaza|formează|formeaza|dă un telefon|da un telefon)\\b").containsMatchIn(text)
        if (!actionCommand && !hasYouTube && !hasRouteIntent && !hasMessageIntent && !hasNavigationApp && !hasCallIntent) return false

        try {
            if (hasCallIntent) return prepareConfirmedCall(text)
            if (hasMessageIntent) return prepareConfirmedMessage(text)

            if (hasYouTube) {
                val query = text
                    .replace(Regex("(?i)\\b(youtube|you tube|te rog|caută|cauta|redă|reda|pune|ascultă|asculta|vreau să ascult|vreau sa ascult|melodia|melodie|muzica|muzică|clipul|clip)\\b"), " ")
                    .replace(Regex("(?i)\\b(pe|de pe)\\b"), " ")
                    .replace(Regex("\\s+"), " ").trim()
                if (query.isBlank()) {
                    speak("Spune-mi numele melodiei pe care vrei să o caut pe YouTube.")
                    return true
                }
                prefs.edit().putBoolean("matei_youtube_autoplay", true).apply()
                val uri = android.net.Uri.parse("https://www.youtube.com/results?search_query=" + java.net.URLEncoder.encode(query, "UTF-8"))
                val youtubeIntent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.youtube")
                if (youtubeIntent.resolveActivity(packageManager) != null) startActivity(youtubeIntent)
                else startActivity(Intent(Intent.ACTION_VIEW, uri))
                status.text = "Caut pe YouTube: $query"
                return true
            }

            if (hasRouteIntent || (hasNavigationApp && (lower.contains("către") || lower.contains("catre") || lower.contains("spre") || lower.contains(" la ")))) {
                val target = Regex("(?i)(?:către|catre|spre|până la|pana la|la)\\s+(.+)$")
                    .find(text)?.groupValues?.getOrNull(1)
                    ?.replace(Regex("(?i)\\b(te rog|cu waze|pe waze|în waze|in waze|cu google maps|pe google maps)\\b"), "")
                    ?.trim()?.trimEnd('.', ',', ' ')
                    .orEmpty()
                if (target.isBlank()) {
                    speak("Spune-mi destinația, de exemplu: creează o cursă către Ploiești.")
                    return true
                }
                startRouteFromCurrentLocation(target, lower.contains("waze"), lower.contains("maps") || lower.contains("google maps"))
                return true
            }

            if (lower.contains("waze")) {
                val uri = android.net.Uri.parse("https://waze.com/")
                val intent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.waze")
                if (intent.resolveActivity(packageManager) != null) startActivity(intent) else startActivity(Intent(Intent.ACTION_VIEW, uri))
                status.text = "Am deschis Waze."
                return true
            }
            if (lower.contains("google maps") || lower.contains("maps") || lower.contains("hartă") || lower.contains("harta")) {
                val uri = android.net.Uri.parse("geo:0,0?q=")
                val intent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.maps")
                if (intent.resolveActivity(packageManager) != null) startActivity(intent) else startActivity(Intent(Intent.ACTION_VIEW, uri))
                status.text = "Am deschis Google Maps."
                return true
            }
            if (lower.contains("fișier") || lower.contains("fisier") || lower.contains("document") || lower.contains("pdf")) {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }
                startActivity(Intent.createChooser(intent, "Alege fișierul pentru Matei"))
                status.text = "Alege fișierul pe care vrei să-l deschid."
                return true
            }
            val appName = text.replace(Regex("(?i)^(deschide|pornește|porneste)\\s+"), "").trim()
            val launchIntent = packageManager.getInstalledApplications(0).firstOrNull { info ->
                packageManager.getApplicationLabel(info).toString().equals(appName, true) ||
                    packageManager.getApplicationLabel(info).toString().contains(appName, true)
            }?.let { packageManager.getLaunchIntentForPackage(it.packageName) }
            if (launchIntent != null) {
                startActivity(launchIntent)
                status.text = "Am deschis $appName."
            } else {
                status.text = "Nu am găsit aplicația $appName instalată."
                speak("Nu am găsit aplicația $appName instalată.")
            }
            return true
        } catch (e: Exception) {
            logDiagnostic("COMANDĂ EȘUATĂ '$text': ${e.javaClass.simpleName}: ${e.message ?: "fără detalii"}")
            status.text = "Nu am putut executa comanda: ${e.message ?: "eroare"}"
            speak("Nu am putut executa comanda solicitată. Am păstrat eroarea pe ecran.")
            return true
        }
    }

    private fun startRouteFromCurrentLocation(destination: String, forceWaze: Boolean, forceMaps: Boolean) {
        val hasLocation = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasLocation) {
            pendingRouteDestination = destination
            status.text = "Aștept permisiunea pentru locație."
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 45)
            speak("Am nevoie de permisiunea de localizare pentru a calcula plecarea de unde ești.")
            return
        }
        status.text = "Îți identific poziția GPS și caut $destination..."
        scope.launch {
            try {
                val origin = currentPhoneLocation()
                if (origin == null) {
                    status.text = "Nu am putut obține poziția GPS."
                    speak("Nu pot determina locația ta acum. Verifică dacă GPS-ul este activ.")
                    return@launch
                }
                val target = withContext(Dispatchers.IO) {
                    try {
                        if (Geocoder.isPresent()) {
                            @Suppress("DEPRECATION")
                            Geocoder(this@MainActivity, Locale("ro", "RO")).getFromLocationName(destination, 8)
                                ?.minByOrNull { result ->
                                    val out = FloatArray(1)
                                    Location.distanceBetween(origin.latitude, origin.longitude, result.latitude, result.longitude, out)
                                    out[0]
                                }
                        } else null
                    } catch (_: Exception) { null }
                }
                if (target == null) {
                    val q = java.net.URLEncoder.encode(destination, "UTF-8")
                    val waze = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://waze.com/ul?q=$q&navigate=yes"))
                    val maps = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("google.navigation:q=$q"))
                    openNavigationChooser(maps, waze, forceWaze, forceMaps)
                    status.text = "Am transmis destinația $destination către navigație; verifică punctul găsit."
                    speak("Am preluat locația ta actuală și am trimis destinația $destination către navigație. Verifică dacă este hotelul corect.")
                    return@launch
                }
                val lat = target.latitude
                val lon = target.longitude
                val maps = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("google.navigation:q=$lat,$lon"))
                val waze = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://waze.com/ul?ll=$lat,$lon&navigate=yes"))
                openNavigationChooser(maps, waze, forceWaze, forceMaps)
                val place = target.getAddressLine(0) ?: destination
                status.text = "Traseu pregătit: poziția ta actuală → $place"
                speak("Am găsit $destination. Plecarea este poziția ta GPS actuală. Am pregătit traseul către $place.")
            } catch (e: Exception) {
                status.text = "Nu am putut calcula traseul: ${e.message ?: "eroare"}"
                speak("Nu am putut determina locația sau destinația. Încearcă din nou.")
            }
        }
    }

    private fun openNavigationChooser(maps: Intent, waze: Intent, forceWaze: Boolean, forceMaps: Boolean) {
        val wazeApp = Intent(waze).setPackage("com.waze")
        val mapsApp = Intent(maps).setPackage("com.google.android.apps.maps")
        when {
            forceWaze -> {
                if (wazeApp.resolveActivity(packageManager) != null) startActivity(wazeApp)
                else startActivity(waze)
            }
            forceMaps -> {
                if (mapsApp.resolveActivity(packageManager) != null) startActivity(mapsApp)
                else startActivity(maps)
            }
            else -> {
                val chooser = Intent.createChooser(mapsApp, "Alege aplicația de navigație")
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(wazeApp))
                startActivity(chooser)
            }
        }
    }

    @Suppress("MissingPermission", "DEPRECATION")
    private suspend fun currentPhoneLocation(): Location? = suspendCancellableCoroutine { continuation ->
        val manager = getSystemService(LOCATION_SERVICE) as LocationManager
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            continuation.resume(null)
            return@suspendCancellableCoroutine
        }
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { provider -> try { manager.isProviderEnabled(provider) } catch (_: Exception) { false } }
        if (providers.isEmpty()) {
            continuation.resume(null)
            return@suspendCancellableCoroutine
        }
        var best: Location? = null
        providers.forEach { provider ->
            try {
                val cached = manager.getLastKnownLocation(provider)
                if (cached != null && (best == null || cached.time > best!!.time)) best = cached
            } catch (_: Exception) {}
        }
        if (best != null && System.currentTimeMillis() - best!!.time < 20_000L) {
            continuation.resume(best)
            return@suspendCancellableCoroutine
        }
        var finished = false
        lateinit var timeout: Runnable
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!finished && continuation.isActive) {
                    finished = true
                    mainHandler.removeCallbacks(timeout)
                    try { manager.removeUpdates(this) } catch (_: Exception) {}
                    continuation.resume(location)
                }
            }
        }
        timeout = Runnable {
            if (!finished && continuation.isActive) {
                finished = true
                try { manager.removeUpdates(listener) } catch (_: Exception) {}
                continuation.resume(best)
            }
        }
        try {            providers.forEach { provider ->
                try { manager.requestSingleUpdate(provider, listener, Looper.getMainLooper()) } catch (_: Exception) {}
            }
            mainHandler.postDelayed(timeout, 12_000L)
            continuation.invokeOnCancellation {
                mainHandler.removeCallbacks(timeout)
                try { manager.removeUpdates(listener) } catch (_: Exception) {}
            }
        } catch (_: Exception) {
            if (!finished && continuation.isActive) continuation.resume(best)
        }
    }

    private fun apiKey(): String = keyBox.text.toString().trim().removePrefix("Bearer ").trim()

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 45) {
            val destination = pendingRouteDestination
            pendingRouteDestination = null
            val locationGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (locationGranted && !destination.isNullOrBlank()) {
                startRouteFromCurrentLocation(destination, false, false)
            } else if (!locationGranted) {
                speak("Permisiunea de localizare nu a fost acordată. Activeaz-o din setările telefonului.")
            }
        }
        if (requestCode == 46) {
            val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
            val pendingCommand = prefs.getString("pending_message_command", null)
            prefs.edit().remove("pending_message_command").apply()
            if (granted && !pendingCommand.isNullOrBlank()) {
                mainHandler.post { prepareConfirmedMessage(pendingCommand) }
            } else if (!granted) {
                speak("Permisiunea pentru contacte a fost refuzată. Nu am trimis mesajul. O poți activa din setările Android.")
            }
        }
        if (requestCode == 47) {
            val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
            if (granted && prefs.getBoolean("pending_call_confirmation", false)) placeConfirmedCall()
            else if (!granted) speak("Permisiunea de apelare a fost refuzată. Nu am efectuat apelul.")
        }
        if (requestCode == 48) {
            val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
            val target = prefs.getString("pending_call_target", null)
            prefs.edit().remove("pending_call_target").apply()
            if (granted && !target.isNullOrBlank()) prepareConfirmedCall("sună pe $target")
            else if (!granted) speak("Permisiunea pentru contacte a fost refuzată.")
        }
        if (requestCode == 44 && pendingStartAfterPermission) {
            pendingStartAfterPermission = false
            val audioGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (audioGranted) {
                // După permisiune pornim direct în standby, fără dictare continuă.
                mainHandler.postDelayed({
                    if (!conversationActive) toggleConversation()
                    else enterStandbyNow()
                }, 350)
            } else {
                conversationActive = false
                listenButton.text = "🎙"
                listenButton.contentDescription = "Pornește conversația"
                listenButton.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF45D6A0.toInt()) }
                status.text = "Permisiunea pentru microfon a fost refuzată. Activeaz-o din Setări Android."
            }
        }
    }

    private fun startDictation() {
        if (!conversationActive || standbyMode) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.text = "Recunoașterea vocală română nu este disponibilă pe telefon."
            return
        }
        try {
            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).also { recognizer ->
                    recognizer.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            status.text = if (standbyMode) "😴 STANDBY • Aștept «Atena»" else "MATEI TE ASCULTĂ • Vorbește natural"
                            // Nu resetăm aici: recunoașterea se poate reporni periodic în tăcere.
                        }
                        override fun onBeginningOfSpeech() {
                            if (!standbyMode) mainHandler.removeCallbacks(standbyRunnable)
                            // Barge-in: vocea utilizatorului are prioritate absolută față de TTS.
                            if (!standbyMode && tts?.isSpeaking == true) {
                                bargeInDetected = true
                                listeningDuringTts = false
                                try { tts?.stop() } catch (_: Exception) {}
                                status.text = "Te-am auzit. Am oprit răspunsul și te ascult…"
                            } else {
                                status.text = if (standbyMode) "Verific comanda de reactivare…" else "TE ASCULT…"
                            }
                        }
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {
                            if (!standbyMode) resetStandbyTimer()
                            status.text = "Am auzit. Pregătesc răspunsul…"
                        }
                        override fun onError(error: Int) {
                            // Erorile/intermitențele SpeechRecognizer NU înseamnă comandă de standby.
                            if (conversationActive && !requestBusy && !standbyMode) {
                                logDiagnostic("RECUNOAȘTERE: eroare $error; reiau ascultarea fără standby.")
                                resetStandbyTimer()
                                scheduleListeningRestart(500)
                            }
                        }
                        override fun onResults(results: Bundle?) {
                            val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                            if (standbyMode) {
                                if (containsWakePhrase(spoken)) {
                                    standbyMode = false
                                    prefs.edit().putBoolean("standby_mode", false).apply()
                                    mainHandler.removeCallbacks(standbyFallbackRunnable)
                                    val command = spoken.replace(Regex("(?i)\\b(?:atena|athena|a\\s+tena|a\\s+te\\s+na)\\b[,\\s.!?;:]*"), "").trim()
                                    status.text = "🎉 Atena m-a trezit! Sunt aici, spune-mi tot!"
                                    resetStandbyTimer()
                                    if (command.isNotBlank()) {
                                        question.setText(command)
                                        sendQuestion()
                                    } else speak("Sunt aici. Te ascult.")
                                } else if (conversationActive && !requestBusy) scheduleListeningRestart(350)
                            } else if (spoken.isNotBlank() && conversationActive && !requestBusy) {
                                mainHandler.removeCallbacks(standbyRunnable)
                                question.setText(spoken)
                                if (isStandbyCommand(spoken)) enterStandbyNow() else sendQuestion()
                            } else if (conversationActive && !requestBusy) {
                                // Rezultat gol = lipsă de recunoaștere, nu cerere de standby.
                                resetStandbyTimer()
                                scheduleListeningRestart(400)
                            }
                        }
                        override fun onPartialResults(partialResults: Bundle?) {
                            if (standbyMode || !conversationActive) return
                            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                            if (partial.isNotBlank() && tts?.isSpeaking == true) {
                                bargeInDetected = true
                                listeningDuringTts = false
                                try { tts?.stop() } catch (_: Exception) {}
                                status.text = "Te ascult. Răspunsul vocal a fost întrerupt."
                            }
                        }
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ro-RO")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ro-RO")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                // Rezultate parțiale pentru întreruperea imediată a vocii lui Matei.
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                // Finalizează comanda în maximum ~0,8–0,9 secunde de liniște.
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 600L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 300L)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            status.text = "Nu pot porni ascultarea: ${e.message ?: "eroare microfon"}"
            if (conversationActive) scheduleListeningRestart(1200)
        }
    }

    private fun isStandbyCommand(text: String): Boolean {
        val normalized = text.lowercase(Locale("ro", "RO"))
            .replace("ă", "a").replace("â", "a").replace("î", "i")
            .replace("ș", "s").replace("ş", "s").replace("ț", "t").replace("ţ", "t")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        return normalized.contains("standby") ||
            normalized.contains("stand by") ||
            normalized.contains("intra in asteptare") ||
            normalized.contains("treci in asteptare") ||
            normalized.contains("pune te in asteptare") ||
            normalized.contains("intra in modul asteptare") ||
            normalized.contains("treci in modul asteptare") ||
            normalized.contains("ia o pauza") ||
            normalized.contains("iau o pauza") ||
            normalized.contains("fa o pauza") ||
            normalized == "gata pauza" ||
            normalized.contains("gata pauza") ||
            normalized.contains("modul de liniste") ||
            normalized.contains("modul liniste") ||
            normalized.contains("intra in liniste") ||
            normalized.contains("treci in liniste") ||
            normalized.contains("gata pana aici") ||
            normalized == "pana aici" ||
            normalized.contains("opreste conversatia")
    }

    private fun enterStandbyNow() {
        if (!conversationActive || standbyMode) return
        if (requestBusy || tts?.isSpeaking == true) {
            mainHandler.removeCallbacks(standbyRunnable)
            mainHandler.postDelayed(standbyRunnable, 2_000L)
            status.text = "Termin răspunsul; rămân activ."
            return
        }
        mainHandler.removeCallbacks(standbyRunnable)
        restartPending = false
        standbyMode = true
        prefs.edit().putBoolean("standby_mode", true).apply()
        try { speechRecognizer?.cancel() } catch (_: Exception) {}
        status.text = "😴 STANDBY • Sunt cu urechile ciulite. Spune «Atena»!"
        mainHandler.removeCallbacks(standbyFallbackRunnable)
        if (ttsReady && voiceOutputEnabled) {
            val result = tts?.speak("Am intrat în standby. Spune Atena sau Athena ca să mă reactivezi.", TextToSpeech.QUEUE_FLUSH, null, "matei_standby")
            if (result == TextToSpeech.ERROR) {
                startStandbyWakeService()
            } else {
                // Unele motoare TTS nu trimit întotdeauna onDone/onError. Nu lăsăm
                // serviciul de ascultare blocat în așteptarea callback-ului.
                mainHandler.postDelayed(standbyFallbackRunnable, 1_500L)
            }
        } else {
            startStandbyWakeService()
        }
    }

    private fun startStandbyWakeService() {
        try {
            ContextCompat.startForegroundService(this, Intent(this, AtenaService::class.java).setAction(AtenaService.ACTION_STANDBY))
        } catch (e: Exception) {
            status.text = "Nu pot porni ascultarea locală Atena: ${e.message ?: "eroare Android"}"
            logDiagnostic("WAKE WORD SERVICE ERROR: ${e.message}")
        }
    }

    private fun resetStandbyTimer() {
        mainHandler.removeCallbacks(standbyRunnable)
        if (conversationActive && !standbyMode) mainHandler.postDelayed(standbyRunnable, 120_000L)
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
            standbyMode = false
            prefs.edit().putBoolean("conversation_active", false).putBoolean("standby_mode", false).apply()
            restartPending = false
            mainHandler.removeCallbacksAndMessages(null)
            try { speechRecognizer?.stopListening(); speechRecognizer?.cancel() } catch (_: Exception) {}
            try { ContextCompat.startForegroundService(this, Intent(this, AtenaService::class.java).setAction(AtenaService.ACTION_ACTIVE)) } catch (_: Exception) {}
            tts?.stop()
            listenButton.text = "🎙"
            listenButton.contentDescription = "Pornește conversația"
            listenButton.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF45D6A0.toInt()) }
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            status.text = "Conversația a fost oprită."
            return
        }
        if (apiKey().isBlank()) { status.text = "Introdu și salvează cheia Groq înainte de pornire."; return }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingStartAfterPermission = true
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 44)
            status.text = "Aștept permisiunea pentru microfon. După aprobare, Matei pornește automat."
            return
        }
        pendingStartAfterPermission = false
        conversationActive = true
        standbyMode = true
        prefs.edit().putBoolean("conversation_active", true).putBoolean("standby_mode", true).apply()
        mainHandler.removeCallbacks(standbyRunnable)
        listenButton.text = "🎙"
        listenButton.contentDescription = "Oprește Matei"
        listenButton.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFF7888.toInt()) }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status.text = "😴 AȘTEPTARE • Aștept «Atena»."
        try { ContextCompat.startForegroundService(this, Intent(this, AtenaService::class.java).setAction(AtenaService.ACTION_STANDBY)) } catch (_: Exception) {}
    }

    // Învățare locală, fără apel AI suplimentar: reține numai preferințe formulate explicit.
    // Nu trimite aceste date în afara telefonului decât ca instrucțiuni de conversație către Groq.
    private fun learnCommunicationStyle(prompt: String) {
        val raw = prompt.trim()
        if (raw.length !in 8..240) return
        val normalized = normalizeMessageCommand(raw)
        val explicit = listOf(
            "tine minte", "memoreaza", "de acum inainte", "prefer sa", "prefer ",
            "imi place sa", "nu imi mai", "nu-mi mai", "vreau sa vorbesti",
            "vreau sa raspunzi", "raspunde-mi", "cand spun", "cand iti spun"
        ).any { normalized.contains(it) }
        if (!explicit) return
        if (Regex("(?i)\\b(parola|password|api.?key|cheia groq|gsk_)\\b").containsMatchIn(raw)) return
        val saved = try { JSONArray(prefs.getString("matei_learned_style", "[]")) } catch (_: Exception) { JSONArray() }
        val duplicate = (0 until saved.length()).any { saved.optString(it).equals(raw, true) }
        if (!duplicate) saved.put(raw)
        while (saved.length() > 25) {
            val trimmed = JSONArray()
            for (i in 1 until saved.length()) trimmed.put(saved.optString(i))
            prefs.edit().putString("matei_learned_style", trimmed.toString()).apply()
            return
        }
        prefs.edit().putString("matei_learned_style", saved.toString()).apply()
    }

    private fun learnedCommunicationStyle(): String {
        val saved = try { JSONArray(prefs.getString("matei_learned_style", "[]")) } catch (_: Exception) { JSONArray() }
        val entries = (0 until saved.length()).map { saved.optString(it).trim() }.filter { it.isNotBlank() }.takeLast(15)
        return if (entries.isEmpty()) "" else
            "\\nPreferințe învățate din corectările explicite ale utilizatorului (respectă-le consecvent): " +
                entries.joinToString(" | ") + "."
    }

    // Răspuns la ultimul mesaj primit; trimiterea cere confirmare explicită.
    private fun prepareReplyToLatestNotification(command: String): Boolean {
        val normalized = normalizeMessageCommand(command)
        val isReplyRequest = (normalized.startsWith("raspunde") && (normalized.contains("mesaj") || normalized.contains(" la el") || normalized.contains(" la ea"))) || normalized.startsWith("trimite un raspuns")
        if (!isReplyRequest || !normalized.contains(" cu ")) return false
        val match = Regex("(?is)\\bcu(?:\\s+următorul\\s+mesaj)?\\s*:?\\s*(.+)$").find(command.trim()) ?: return false
        val replyText = match.groupValues.getOrNull(1)?.trim()?.trimEnd('.')?.removePrefix("„")?.removeSuffix("”").orEmpty()
        if (replyText.isBlank()) { speak("Spune-mi textul pe care vrei să îl trimit ca răspuns."); return true }
        val notificationPrefs = getSharedPreferences("atena_notifications", MODE_PRIVATE)
        val items = try { JSONArray(notificationPrefs.getString("pending", "[]")) } catch (_: Exception) { JSONArray() }
        val item = items.optJSONObject(items.length() - 1)
        if (item == null) { speak("Nu găsesc un mesaj primit la care să răspund. Aștept un mesaj nou sau spune-mi numele destinatarului."); return true }
        val sender = item.optString("title").trim()
        val sourcePackage = item.optString("package").trim()
        if (sender.isBlank()) { speak("Nu pot identifica expeditorul mesajului. Spune-mi numele persoanei căreia vrei să îi răspunzi."); return true }
        val app = when (sourcePackage) {
            "com.whatsapp" -> "WhatsApp"
            "com.google.android.apps.messaging" -> "SMS"
            else -> { speak("Am primit mesajul din ${item.optString("app", "această aplicație")}, dar trimiterea automată a răspunsului nu este disponibilă pentru această aplicație. Nu am trimis nimic."); return true }
        }
        logDiagnostic("RĂSPUNS MESAJ: expeditorul $sender identificat în $app; cer confirmarea textului.")
        return prepareConfirmedMessage("trimite pe $app către $sender: $replyText")
    }
    private fun sendQuestion() {
        val prompt = question.text.toString().trim()
        val key = apiKey()
        if (prompt.isBlank() || requestBusy) return
        mainHandler.removeCallbacks(standbyRunnable)
        if (Regex("(?i)\\b(cât e ceasul|cat e ceasul|cât este ceasul|cat este ceasul|ce oră este|ce ora este|ce oră e|ce ora e|cat este ora|spune-mi ora|spune ora|ora exactă|ora exacta)\\b").containsMatchIn(prompt)) {
            val now = java.text.SimpleDateFormat("HH:mm", Locale("ro", "RO")).format(java.util.Date())
            val reply = "Este ora $now."
            question.setText("")
            append("Tu: $prompt\n\nMatei: $reply\n")
            speak(reply)
            resetStandbyTimer()
            return
        }
        val normalized = normalizeMessageCommand(prompt)
        if (isStandbyCommand(prompt)) {
            question.setText("")
            append("Tu: $prompt\\n")
            enterStandbyNow()
            return
        }
        if (handleScreenCommand(prompt)) { question.setText(""); return }
        if (handlePendingCallConfirmation(prompt)) { question.setText(""); append("Tu: $prompt\\n"); return }
        if (handlePendingMessageConfirmation(prompt)) { question.setText(""); append("Tu: $prompt\\n"); return }
        if (isDeferredReadRequest(prompt)) {
            question.setText("")
            append("Tu: $prompt\\n")
            readDeferredNotifications()
            return
        }
        val awaitingReadChoice = getSharedPreferences("atena_notifications", MODE_PRIVATE)
            .getBoolean("awaiting_read_choice", false)
        val normalizedReadChoice = normalizeMessageCommand(prompt)
        if (awaitingReadChoice && (
                isPositiveNotificationReadChoice(prompt) ||
                normalizedReadChoice.contains("citeste") ||
                normalizedReadChoice.contains("citesc")
            )) {
            question.setText("")
            append("Tu: $prompt\\n")
            readLatestPendingNotification()
            return
        }
        if (isLatestReadRequest(prompt)) {
            question.setText("")
            append("Tu: $prompt\\n")
            readLatestPendingNotification()
            return
        }
        if (prepareReplyToLatestNotification(prompt)) {
            question.setText("")
            append("Tu: $prompt\\n")
            return
        }
        if (normalized.contains("mai târziu") || normalized.contains("mai tarziu") || normalized.contains("amână") || normalized.contains("amana")) {
            question.setText("")
            val reply = "Bine. Nu citesc mesajul acum. L-am păstrat pentru mai târziu."
            append("Tu: $prompt\\n\\nMatei: $reply\\n")
            speak(reply)
            return
        }
        if (handleAppCommand(prompt)) {
            question.setText("")
            append("Tu: $prompt\\n")
            return
        }
        if (key.isBlank()) { status.text = "Introdu mai întâi cheia Groq API."; return }
        learnCommunicationStyle(prompt)
        question.setText("")
        try { speechRecognizer?.cancel() } catch (_: Exception) {}
        append("Tu: $prompt\n")
        logDiagnostic("AI: comanda a ajuns la Groq, nu a fost recunoscută ca acțiune locală: $prompt")
        val needsWeb = Regex("(?i)\\b(fotbal|meci|meciuri|cota|cote|cotă|pariuri|pronostic|echipa|echipe|goluri|marcheaza|marchează|victorie|egal|live|scor|vreme\\w*|meteo|temperatura|temperatură|grade|afară|afara|ploua|ploaie|ninsoare|prognoza|prognoză|știri|stiri|ultimele știri|actualitate|la minut|în timp real|in timp real|în direct|in direct|caută|cauta|verifică|verifica|pe internet|pe net|online|pe web|preț|pret|curs valutar|trafic|deschis acum|ultima oră|ultima ora)\\b").containsMatchIn(prompt)
        status.text = if (needsWeb) "Verific informațiile actuale..." else "Matei pregătește răspunsul..."
        requestBusy = true
        // Dialogul obișnuit folosește streaming; căutările web păstrează browser_search.
        scope.launch {
            try {
                // Folosim răspunsul complet înainte de redarea vocală. Fluxul SSE
                // pornea microfonul înainte ca TTS să termine și tăia răspunsurile.
                val answer = if (needsWeb) {
                    withContext(Dispatchers.IO) { callGroq(key, prompt) }
                } else {
                    withContext(Dispatchers.IO) { callGroqFallback(key, prompt) }
                }
                append("\nAtena: $answer\n\n")
                requestBusy = false
                status.text = if (needsWeb) "Răspuns verificat" else "Atena răspunde..."
                if (voiceOutputEnabled && ttsReady) {
                    // Microfonul rămâne oprit până când TextToSpeech confirmă
                    // terminarea întregului răspuns; onDone repornește ascultarea.
                    speakQueued(answer)
                } else {
                    scheduleListeningRestart(350)
                }
            } catch (e: Exception) {
                requestBusy = false
                status.text = "Eroare conexiune: " + (e.message ?: "necunoscută")
                logDiagnostic("GROQ EROARE: ${e.javaClass.simpleName}: ${e.message ?: "fără detalii"}")
                val detail = (e.message ?: "eroare necunoscută").replace(Regex("gsk_[A-Za-z0-9_-]+"), "[cheie ascunsă]")
                append("\nMatei: Nu am putut răspunde. Detalii: $detail\n")
                speakQueued("Nu am reușit să obțin răspunsul. Verifică mesajul de eroare afișat.")
                if (conversationActive) scheduleListeningRestart(800)
            }
        }
    }

    // Streaming pentru dialogul obișnuit: TTS începe înainte să sosească tot răspunsul.
    private fun callGroqStreaming(
        key: String,
        prompt: String,
        onChunk: (String, Int, Boolean) -> Unit
    ): String {
        val messages = JSONArray()
        val systemPrompt = "Ești Matei, asistent vocal personal în limba română. Vorbește natural, rapid și firesc, ca într-un dialog real. Răspunde imediat la subiect, de regulă în 1-3 propoziții scurte. Nu repeta întrebarea, nu introduce formule inutile și nu cere utilizatorului să reformuleze dacă ai înțeles sensul. Folosește contextul conversației și preferințele învățate. Nu inventa informații actuale; pentru acestea se folosește căutarea web." + learnedCommunicationStyle()
        messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        synchronized(history) {
            history.takeLast(20).forEach { messages.put(it) }
        }
        messages.put(JSONObject().put("role", "user").put("content", prompt))

        val models = listOf(model, "openai/gpt-oss-120b")
        var lastError = "Groq nu a returnat un răspuns."
        for ((modelIndex, selectedModel) in models.withIndex()) {
            val body = JSONObject()
                .put("model", selectedModel)
                .put("messages", messages)
                .put("temperature", 0.3)
                .put("max_completion_tokens", 180)
                .put("reasoning_effort", "low")
                .put("stream", true)
            val request = Request.Builder()
                .url("https://api.groq.com/openai/v1/chat/completions")
                .addHeader("Authorization", "Bearer $key")
                .addHeader("Content-Type", "application/json")
                .addHeader("Accept", "text/event-stream")
                .post(body.toString().toRequestBody(jsonType))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val raw = response.body?.string().orEmpty()
                    val detail = try {
                        JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
                    } catch (_: Exception) { "" }
                    lastError = "Groq HTTP ${response.code}: ${if (detail.isNotBlank()) detail else raw.take(300)}"
                    val retryable = response.code == 429 || response.code in 500..599
                    if (retryable && modelIndex < models.lastIndex) {
                        runOnUiThread { status.text = "Reîncerc prin modelul alternativ..." }
                        return@use
                    }
                    throw IllegalStateException(lastError)
                }

                val source = response.body?.source() ?: throw IllegalStateException("Fluxul Groq este gol.")
                val fullAnswer = StringBuilder()
                val pending = StringBuilder()
                var chunkIndex = 0

                fun holdSentence(sentence: String) {
                    val clean = sentence.trim()
                    if (clean.isBlank()) return
                    // Trimitem imediat propoziția încheiată către TTS; nu o ținem
                    // blocată până când modelul generează și următoarea propoziție.
                    onChunk(clean, chunkIndex++, false)
                }

                while (!source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val payload = line.removePrefix("data:").trim()
                    if (payload.isBlank() || payload == "[DONE]") continue
                    val delta = try {
                        JSONObject(payload).optJSONArray("choices")
                            ?.optJSONObject(0)?.optJSONObject("delta")
                            ?.optString("content").orEmpty()
                    } catch (_: Exception) { "" }
                    if (delta.isBlank()) continue
                    fullAnswer.append(delta)
                    pending.append(delta)

                    while (true) {
                        val current = pending.toString()
                        val boundary = Regex("[.!?][\\s\\n]+").find(current)
                        if (boundary != null) {
                            val end = boundary.range.first + 1
                            holdSentence(current.substring(0, end))
                            pending.delete(0, boundary.range.last + 1)
                        } else if (pending.length >= 85) {
                            // Începe vocea mai devreme: trimite prima idee după o pauză naturală,
                            // fără să aștepte obligatoriu punctul de la sfârșitul frazei.
                            val comma = current.lastIndexOf(',', 95)
                            val semicolon = current.lastIndexOf(';', 95)
                            val naturalPause = maxOf(comma, semicolon)
                            val cut = if (naturalPause >= 35) naturalPause + 1
                                else current.lastIndexOf(' ', 90).takeIf { it >= 65 } ?: -1
                            if (cut < 0) break
                            holdSentence(current.substring(0, cut))
                            pending.delete(0, cut).also {
                                while (pending.isNotEmpty() && pending[0].isWhitespace()) pending.deleteCharAt(0)
                            }
                        } else {
                            break
                        }
                    }
                }

                val remainder = pending.toString().trim()
                val answer = fullAnswer.toString().trim()
                if (answer.isBlank()) throw IllegalStateException("Groq a închis fluxul fără răspuns.")
                if (remainder.isNotBlank()) {
                    onChunk(remainder, chunkIndex, true)
                } else {
                    // Marchează finalul cozii TTS fără să repete ultima propoziție.
                    onChunk("", chunkIndex, true)
                }

                synchronized(history) {
                    history.add(JSONObject().put("role", "user").put("content", prompt))
                    history.add(JSONObject().put("role", "assistant").put("content", answer))
                    while (history.size > 14) history.removeAt(0)
                }
                saveConversationHistory()
                return answer
            }
        }
        throw IllegalStateException(lastError)
    }

    private fun loadConversationHistory() {
        val saved = prefs.getString("matei_conversation_history", null) ?: return
        try {
            val array = JSONArray(saved)
            synchronized(history) {
                history.clear()
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    if (item.optString("role") == "user" || item.optString("role") == "assistant") history.add(item)
                }
                while (history.size > 40) history.removeAt(0)
            }
        } catch (_: Exception) { prefs.edit().remove("matei_conversation_history").apply() }
    }

    private fun saveConversationHistory() {
        try {
            val array = JSONArray()
            synchronized(history) { history.takeLast(40).forEach { array.put(it) } }
            prefs.edit().putString("matei_conversation_history", array.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun speakStreamChunk(text: String, index: Int, isFinal: Boolean) {
        if (!ttsReady || !voiceOutputEnabled) return
        if (text.isBlank()) {
            if (isFinal) tts?.playSilentUtterance(40, TextToSpeech.QUEUE_ADD, "matei_reply")
            return
        }
        val utteranceId = if (isFinal) "matei_reply" else "matei_stream_$index"
        val queueMode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        tts?.speak(text, queueMode, null, utteranceId)
    }

    // Recuperare non-streaming dacă Groq închide fluxul fără să trimită text.
    private fun callGroqFallback(key: String, prompt: String): String {
        val messages = JSONArray()
        val systemPrompt = "Ești Atena, asistentul AI personal al utilizatorului. Vorbești exclusiv în limba română, natural și cald, ca într-un dialog. Pentru conversația vocală răspunde concis, de regulă în 2-4 propoziții, apoi așteaptă replica utilizatorului. Nu produce Markdown, titluri cu diez, liste cu liniuțe, asteriscuri, simboluri decorative sau URL-uri; formulează text simplu, ușor de rostit. Oferă detalii numai când utilizatorul le cere. Păstrează contextul, nu repeta întrebarea și nu inventa informații." + learnedCommunicationStyle()
        messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        synchronized(history) { history.takeLast(20).forEach { messages.put(it) } }
        messages.put(JSONObject().put("role", "user").put("content", prompt))
        val models = listOf(model, "openai/gpt-oss-120b")
        var lastError = "Groq nu a returnat un răspuns."
        for ((index, selectedModel) in models.withIndex()) {
            val body = JSONObject().put("model", selectedModel).put("messages", messages)
                .put("temperature", 0.35).put("max_completion_tokens", 400)
                .put("reasoning_effort", "low").put("stream", false)
            val request = Request.Builder().url("https://api.groq.com/openai/v1/chat/completions")
                .addHeader("Authorization", "Bearer " + key).addHeader("Content-Type", "application/json")
                .post(body.toString().toRequestBody(jsonType)).build()
            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = try { JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty() } catch (_: Exception) { "" }
                    lastError = "Groq HTTP " + response.code + ": " + (if (detail.isNotBlank()) detail else raw.take(300))
                    if ((response.code == 429 || response.code in 500..599) && index < models.lastIndex) return@use
                    throw IllegalStateException(lastError)
                }
                val answer = try {
                    JSONObject(raw).optJSONArray("choices")?.optJSONObject(0)
                        ?.optJSONObject("message")?.optString("content")?.trim().orEmpty()
                } catch (_: Exception) { "" }
                if (answer.isBlank()) {
                    lastError = "Groq a returnat un răspuns gol."
                    if (index < models.lastIndex) return@use
                    throw IllegalStateException(lastError)
                }
                synchronized(history) {
                    history.add(JSONObject().put("role", "user").put("content", prompt))
                    history.add(JSONObject().put("role", "assistant").put("content", answer))
                    while (history.size > 14) history.removeAt(0)
                }
                saveConversationHistory()
                return answer
            }
        }
        throw IllegalStateException(lastError)
    }
    private fun callGroq(key: String, prompt: String): String {
        val messages = JSONArray()
        val sportsQuestion = Regex("(?i)\\b(fotbal|meci|meciuri|cota|cote|cotă|pariuri|pronostic|echipa|echipe|goluri|marcheaza|marchează|victorie|egal|live|scor|atletico|real betis|campionat|liga|champions league)\\b").containsMatchIn(prompt)
        val webQuestion = Regex("(?i)\\b(vreme\\w*|meteo|temperatura|temperatură|grade|afară|afara|ploua|ploaie|ninsoare|prognoza|prognoză|știri|stiri|ultimele|actualitate|actualizat|actual|actuale|actuală|acum|astăzi|azi|la minut|în timp real|in timp real|live|în direct|in direct|caută|cauta|verifică|verifica|internet|online|preț|pret|curs valutar|trafic|program|disponibilitate|deschis acum|ultima oră|ultima ora)\\b").containsMatchIn(prompt)
        val systemPrompt = buildString {
            append("Ești Matei, asistent AI personal. Răspunzi exclusiv în română, natural, direct și strict la întrebarea pusă. Nu schimba subiectul. Nu pretinde că ai căutat pe internet dacă nu ai folosit efectiv browser_search. Nu inventa informații, cote, rezultate, statistici sau surse. Dacă datele lipsesc sau sursele se contrazic, spune clar.")
            append(" Răspunde vocal concis, ca într-un dialog firesc, în maximum 3 propoziții scurte. Folosește exclusiv text simplu, fără Markdown, asteriscuri, cratime decorative, titluri, liste sau URL-uri. Nu citi simboluri, cod, formatare sau numele semnelor de punctuație. Începe direct cu concluzia.")
            if (webQuestion) append(" Pentru orice cerere de căutare, verificare sau informație actuală, folosește obligatoriu browser_search înainte de răspuns. Nu spune că nu ai acces la date în timp real dacă instrumentul de căutare a funcționat. Verifică data și ora informațiilor, preferă surse recente și credibile, compară mai multe surse când este important și precizează când a fost verificată informația. Dacă browser_search eșuează, spune clar că verificarea online nu a reușit și nu inventa date. Pentru vreme, trafic și informații dependente de locație, cere localitatea numai dacă nu o poți determina din context.")
            if (sportsQuestion) append(" Pentru orice întrebare despre un meci sau pronostic, folosește obligatoriu browser_search și analizează meciul exact înainte să răspunzi: forma recentă, rezultate directe relevante, avantaj teren propriu, absențe confirmate și cote actuale din surse identificabile. Nu reda analiza lungă și nu enumera toate statisticile. Dacă utilizatorul întreabă «ce ai paria?» sau cere pronostic, spune mai întâi UN SINGUR pariu recomandat, cel mai solid după date (de exemplu peste 1,5 goluri, 1X, X2 sau victorie), apoi explică în câteva cuvinte motivul. Dacă datele permit estimări credibile, poți adăuga cel mult două alternative cu probabilități estimate; diferențiază clar estimarea proprie de probabilitatea implicită din cotă și nu prezenta niciuna drept certitudine. Nu inventa cote, procente, absențe sau statistici. Dacă nu există suficiente date pentru o probabilitate, nu da procent. Răspunsul vocal final trebuie să fie natural, scurt, de maximum 3 propoziții, fără Markdown, liste, asteriscuri, simboluri, URL-uri sau citirea formatării. Nu garanta câștiguri. Dacă nu găsești date verificabile, spune simplu că nu poți recomanda responsabil un pariu.")
        }
        messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        val recent = history.takeLast(20)
        recent.forEach { messages.put(it) }
        messages.put(JSONObject().put("role", "user").put("content", prompt))

        // Conversația obișnuită nu trebuie să aștepte o căutare web.
        // Căutarea este activată numai pentru întrebări despre informații actuale sau sport.
        val needsWeb = sportsQuestion || webQuestion
        val models = listOf(model, "openai/gpt-oss-120b")
        var lastError = "Groq nu a returnat un răspuns."
        for ((index, selectedModel) in models.withIndex()) {
            val body = JSONObject()
                .put("model", selectedModel)
                .put("messages", messages)
                .put("temperature", 0.3)
                .put("max_completion_tokens", if (needsWeb) 700 else 220)
                .put("reasoning_effort", "low")
                .put("stream", false)
            if (needsWeb) {
                body.put("tools", JSONArray().put(JSONObject().put("type", "browser_search")))
                body.put("tool_choice", "required")
            }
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
                    saveConversationHistory()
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

    // Elimină formatarea Markdown înainte ca motorul vocal să citească răspunsul.
    private fun cleanTextForSpeech(text: String): String {
        var clean = text
        clean = clean.replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
        clean = clean.replace(Regex("https?://\\S+"), "")
        clean = clean.replace(Regex("(?m)^\\s{0,3}#{1,6}\\s*"), "")
        clean = clean.replace(Regex("(?m)^\\s*[-•>]\\s*"), "")
        clean = clean.replace(Regex("(?m)^\\s*\\d+[.)]\\s*"), "")
        clean = clean.replace(Regex("[*_\u0060~]"), "")
        clean = clean.replace(Regex("[\\[\\]{}]"), "")
        clean = clean.replace(Regex("\\s+"), " ").trim()
        return clean
    }

    private fun speak(text: String) {
        if (!voiceOutputEnabled) { if (conversationActive) scheduleListeningRestart(700); return }
        if (!ttsReady) { if (conversationActive) scheduleListeningRestart(700); return }
        val spoken = cleanTextForSpeech(text)
        if (spoken.isBlank()) return
        tts?.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, "matei_reply")
    }

    private fun speakQueued(text: String) {
        if (!voiceOutputEnabled) { if (conversationActive) scheduleListeningRestart(700); return }
        if (!ttsReady) { if (conversationActive) scheduleListeningRestart(700); return }
        val spoken = cleanTextForSpeech(text)
        if (spoken.isBlank()) return
        bargeInDetected = false
        listeningDuringTts = true
        tts?.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, "matei_reply")
        // Recunoașterea rulează în paralel cu vocea. La primul rezultat parțial
        // produs de utilizator, TTS se oprește și comanda continuă să fie captată.
        mainHandler.postDelayed({
            if (conversationActive && !standbyMode && listeningDuringTts && tts?.isSpeaking == true) {
                try { startDictation() } catch (_: Exception) { listeningDuringTts = false }
            }
        }, 120L)
    }

    private fun updateSpeakerButton() {
        if (!::speakerButton.isInitialized) return
        speakerButton.text = if (voiceOutputEnabled) "🔊 DIFUZOR PORNIT" else "🔇 DIFUZOR OPRIT"
        speakerButton.background = GradientDrawable().apply {
            setColor(if (voiceOutputEnabled) 0xFF55E6B0.toInt() else 0xFF64708D.toInt())
            cornerRadius = 18f
        }
        speakerButton.contentDescription = if (voiceOutputEnabled) "Oprește vocea lui Matei" else "Pornește vocea lui Matei"
    }

    private fun toggleVoiceOutput() {
        voiceOutputEnabled = !voiceOutputEnabled
        prefs.edit().putBoolean("voice_output_enabled", voiceOutputEnabled).apply()
        if (!voiceOutputEnabled) {
            try { tts?.stop() } catch (_: Exception) {}
            sendBroadcast(Intent(AtenaNotificationListener.ACTION_STOP_NOTIFICATION_SPEECH).setPackage(packageName))
            status.text = "🔇 Difuzor oprit. Matei continuă să te asculte și să răspundă în scris."
        } else {
            status.text = "🔊 Difuzor pornit. Matei va răspunde din nou cu voce."
        }
        updateSpeakerButton()
    }

    // Oprește numai redarea vocală; conversația și motorul AI rămân active.
    private fun stopAtenaVoice() {
        try { tts?.stop() } catch (_: Exception) {}
        status.text = if (conversationActive) {
            "Vocea oprită. Matei te ascultă pentru următoarea întrebare."
        } else {
            "Vocea lui Matei a fost oprită."
        }
        if (conversationActive && !requestBusy) {
            try { speechRecognizer?.cancel() } catch (_: Exception) {}
            restartPending = false
            mainHandler.removeCallbacks(standbyRunnable)
            scheduleListeningRestart(250)
            resetStandbyTimer()
        }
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
                ttsReady = result != TextToSpeech.LANG_MISSING_DATA &&                    result != TextToSpeech.LANG_NOT_SUPPORTED
            }
            // Tonalitate naturală, fără coborârea artificială a vocii.
            tts?.setPitch(1.0f)
            tts?.setSpeechRate(1.05f)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == "matei_reply" && notificationKeysAfterSpeech.isNotEmpty()) {
                        val keys = notificationKeysAfterSpeech
                        runOnUiThread { removePendingNotifications(keys) }
                    }
                    if (utteranceId == "matei_standby" && conversationActive) runOnUiThread {
                        mainHandler.removeCallbacks(standbyFallbackRunnable)
                        standbyMode = true
                        status.text = "😴 STANDBY • Sunt cu urechile ciulite. Spune «Atena» sau «Athena»!"
                        startStandbyWakeService()
                    } else if (utteranceId == "matei_reply" && conversationActive) runOnUiThread {
                        listeningDuringTts = false
                        // Dacă utilizatorul a întrerupt răspunsul, lăsăm recunoașterea
                        // deja activă să finalizeze comanda.
                        if (bargeInDetected) {
                            status.text = "Te ascult…"
                        } else {
                            resetStandbyTimer()
                            scheduleListeningRestart(350)
                        }
                    }
                }
                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    if (utteranceId == "matei_reply" && interrupted && conversationActive) {
                        runOnUiThread {
                            listeningDuringTts = false
                            if (!bargeInDetected) {
                                resetStandbyTimer()
                                scheduleListeningRestart(250)
                            }
                        }
                    }
                }
                @Deprecated("Deprecated by Android")
                override fun onError(utteranceId: String?) {
                    if (!conversationActive) return
                    runOnUiThread {
                        if (utteranceId == "matei_standby") {
                            // Chiar dacă motorul TTS nu poate rosti anunțul, intrăm totuși în standby.
                            mainHandler.removeCallbacks(standbyFallbackRunnable)
                            standbyMode = true
                            status.text = "😴 STANDBY • Sunt cu urechile ciulite. Spune «Atena» sau «Athena»!"
                            startStandbyWakeService()
                        } else {
                            // O eroare TTS la un răspuns nu trebuie să bage conversația în standby.
                            resetStandbyTimer()
                            scheduleListeningRestart(500)
                        }
                    }
                }
            })
        }
    }

    private fun handleWakeIntent(intent: Intent?) {
        val action = intent?.action ?: return
        if (action != AtenaService.ACTION_WAKEWORD && action != AtenaService.ACTION_READ_NOTIFICATION) return

        // Starea salvată este autoritatea: Activity poate fi recreată de Android
        // exact când serviciul de standby încearcă să o reactiveze.
        conversationActive = prefs.getBoolean("conversation_active", conversationActive)
        if (!conversationActive) {
            logDiagnostic("WAKE: comanda Atena a ajuns, dar conversația nu este activă în preferințe.")
            return
        }

        val command = intent.getStringExtra(AtenaService.EXTRA_SPOKEN).orEmpty().trim()
        prefs.edit()
            .putBoolean("standby_mode", false)
            .remove("pending_wake_action")
            .remove("pending_wake_spoken")
            .remove("pending_wake_at")
            .apply()
        standbyMode = false
        mainHandler.removeCallbacks(standbyFallbackRunnable)
        mainHandler.removeCallbacks(standbyRunnable)
        try { stopService(Intent(this, AtenaService::class.java)) } catch (_: Exception) {}

        if (action == AtenaService.ACTION_READ_NOTIFICATION ||
            isLatestReadRequest(command) || isPositiveNotificationReadChoice(command)) {
            status.text = "📩 Am auzit. Citesc mesajul solicitat."
            readLatestPendingNotification()
        } else {
            status.text = "🎉 Atena m-a trezit! Sunt aici, spune-mi tot!"
            if (command.isNotBlank()) {
                question.setText(command)
                sendQuestion()
            } else {
                speak("Sunt aici. Spune comanda.")
                if (!voiceOutputEnabled) startDictation()
            }
        }
        resetStandbyTimer()
    }

    private fun consumePendingWakeIntent() {
        val action = prefs.getString("pending_wake_action", null) ?: return
        val createdAt = prefs.getLong("pending_wake_at", 0L)
        if (System.currentTimeMillis() - createdAt > 30_000L) {
            prefs.edit().remove("pending_wake_action").remove("pending_wake_spoken").remove("pending_wake_at").apply()
            return
        }
        val spoken = prefs.getString("pending_wake_spoken", "").orEmpty()
        handleWakeIntent(Intent(this, MainActivity::class.java).setAction(action)
            .putExtra(AtenaService.EXTRA_SPOKEN, spoken))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWakeIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Recuperează comanda dacă Android a amânat deschiderea Activity din standby.
        consumePendingWakeIntent()
        val sendResult = prefs.getString("matei_send_result", null)
        val sendAt = prefs.getLong("matei_send_result_at", 0L)
        val shownAt = prefs.getLong("matei_send_result_shown_at", 0L)
        if (!sendResult.isNullOrBlank() && sendAt > shownAt) {
            logDiagnostic("WHATSAPP: $sendResult")
            prefs.edit().putLong("matei_send_result_shown_at", sendAt).apply()
        }
        // Dacă serviciul a detectat „Atena”, dar Android a amânat deschiderea ecranului,
        // sincronizăm starea salvată imediat ce utilizatorul revine în aplicație.
        val savedStandby = prefs.getBoolean("standby_mode", standbyMode)
        if (conversationActive && standbyMode && !savedStandby) {
            standbyMode = false
            mainHandler.removeCallbacks(standbyFallbackRunnable)
            try { stopService(Intent(this, AtenaService::class.java)) } catch (_: Exception) {}
            status.text = "🎉 Atena m-a trezit! Sunt aici, spune-mi tot!"
        }
        if (conversationActive && standbyMode) {
            // Dacă Android a omorât serviciul în fundal, îl pornim din nou când
            // aplicația revine în prim-plan, fără să cerem apăsarea microfonului.
            mainHandler.removeCallbacks(standbyFallbackRunnable)
            mainHandler.postDelayed(standbyFallbackRunnable, 300L)
        }
        if (conversationActive && !standbyMode && !requestBusy && tts?.isSpeaking != true &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            restartPending = false
            scheduleListeningRestart(500)
        }
    }

    override fun onDestroy() {
        // Păstrăm sesiunea; serviciul de fundal gestionează cuvântul Atena în standby.
        mainHandler.removeCallbacksAndMessages(null)
        try { speechRecognizer?.destroy() } catch (_: Exception) {}
        speechRecognizer = null
        scope.cancel()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
