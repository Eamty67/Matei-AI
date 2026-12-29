package ro.atenaai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class AtenaService : Service() {
    companion object {
        const val ACTION_START_SESSION = "ro.atenaai.action.START_SESSION"
        const val ACTION_STANDBY = "ro.atenaai.action.STANDBY"
        const val ACTION_ACTIVE = "ro.atenaai.action.ACTIVE"
        const val ACTION_WAKEWORD = "ro.atenaai.action.WAKEWORD"
        const val ACTION_READ_NOTIFICATION = "ro.atenaai.action.READ_NOTIFICATION"
        const val EXTRA_SPOKEN = "spoken_text"
        private const val CHANNEL_ID = "matei_alive"
        private const val NOTIFICATION_ID = 17
        private const val SAMPLE_RATE = 16000
        private const val FRAME_SAMPLES = 320 // 20 ms
        private const val MODEL_REPO = "https://huggingface.co/cristimihailax/parakeet-ro-110m-tdt-onnx/resolve/main/"
    }

    private val handler = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.MINUTES)
        .build()
    @Volatile private var standbyListening = false
    @Volatile private var recording = false
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private var decodeExecutor: ExecutorService? = null
    @Volatile private var offlineRecognizer: OfflineRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureForeground()
    }

    private fun ensureForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Matei AI", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            this, 17, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        )
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Matei AI • standby")
                .setContentText("Pregătesc motorul vocal românesc.")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pending).setOngoing(true).build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setContentTitle("Matei AI • standby")
                .setContentText("Pregătesc motorul vocal românesc.")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pending).setOngoing(true).build()
        }
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else startForeground(NOTIFICATION_ID, notification)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STANDBY -> startWakeWordListening()
            ACTION_ACTIVE, ACTION_START_SESSION -> stopWakeWordListening()
            null -> {
                val prefs = getSharedPreferences("atena_private", MODE_PRIVATE)
                if (prefs.getBoolean("conversation_active", false) && prefs.getBoolean("standby_mode", false)) {
                    startWakeWordListening()
                }
            }
        }
        return START_STICKY
    }

    private fun startWakeWordListening() {
        if (standbyListening) return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            updateNotification("Lipsește permisiunea pentru microfon.")
            return
        }
        standbyListening = true
        acquireStandbyWakeLock()
        decodeExecutor = Executors.newSingleThreadExecutor()
        updateNotification("Descarc/verific motorul vocal românesc (prima pornire poate dura).")
        decodeExecutor?.execute {
            try {
                val dir = File(filesDir, "parakeet-ro-110m").apply { mkdirs() }
                val encoder = downloadModelFile(dir, "encoder.int8.onnx")
                val decoder = downloadModelFile(dir, "decoder.int8.onnx")
                val joiner = downloadModelFile(dir, "joiner.int8.onnx")
                val tokens = downloadModelFile(dir, "tokens.txt")
                if (!standbyListening) return@execute
                val model = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = encoder.absolutePath,
                        decoder = decoder.absolutePath,
                        joiner = joiner.absolutePath
                    ),
                    tokens = tokens.absolutePath,
                    numThreads = 2,
                    provider = "cpu",
                    modelType = "nemo_transducer"
                )
                offlineRecognizer = OfflineRecognizer(
                    config = OfflineRecognizerConfig(
                        featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                        modelConfig = model,
                        decodingMethod = "greedy_search"
                    )
                )
                if (standbyListening) {
                    updateNotification("Motor românesc activ. Ascult continuu «Atena».")
                    startContinuousMicrophone()
                }
            } catch (e: Exception) {
                updateNotification("Motorul vocal nu a pornit: ${e.message ?: "eroare la inițializare"}.")
                stopWakeWordListening()
            }
        }
    }

    private fun downloadModelFile(dir: File, name: String): File {
        val target = File(dir, name)
        if (target.exists() && target.length() > 1024L) return target
        val partial = File(dir, "$name.part")
        partial.delete()
        val request = Request.Builder().url(MODEL_REPO + name).build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Descărcare $name: HTTP ${response.code}")
            val body = response.body ?: error("Fișier gol: $name")
            FileOutputStream(partial).use { output ->
                body.byteStream().use { input -> input.copyTo(output) }
                output.fd.sync()
            }
        }
        if (partial.length() < 1024L) {
            partial.delete()
            error("Fișier invalid: $name")
        }
        if (!partial.renameTo(target)) {
            partial.copyTo(target, overwrite = true)
            partial.delete()
        }
        return target
    }

    private fun startContinuousMicrophone() {
        if (!standbyListening || recording) return
        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBytes <= 0) error("AudioRecord buffer invalid: $minBytes")
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBytes * 2, FRAME_SAMPLES * 2 * 8)
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            error("Android nu a inițializat microfonul.")
        }
        audioRecord = recorder
        recorder.startRecording()
        recording = true
        captureThread = Thread({ captureSpeechSegments(recorder) }, "MateiContinuousMic").apply {
            isDaemon = true
            start()
        }
    }

    private fun captureSpeechSegments(recorder: AudioRecord) {
        val frame = ShortArray(FRAME_SAMPLES)
        val preRoll = ArrayDeque<FloatArray>()
        var segment = ArrayList<Float>(SAMPLE_RATE * 2)
        var speechStarted = false
        var silenceFrames = 0
        var speechFrames = 0
        var consecutiveReadErrors = 0
        val silenceLimit = 20 // 400 ms: trimite rapid «Atena» la recunoaștere, fără pauza veche de 1,3 secunde
        val minSpeechFrames = 6 // 120 ms; nu pierde cuvântul scurt «Atena»
        val maxSegmentSamples = SAMPLE_RATE * 20 // permite comenzi vocale mai lungi

        try {
            while (recording && standbyListening) {
                val count = try {
                    recorder.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
                } catch (_: Exception) {
                    AudioRecord.ERROR_INVALID_OPERATION
                }

                if (count <= 0) {
                    consecutiveReadErrors++
                    if (consecutiveReadErrors >= 25 || count == AudioRecord.ERROR_DEAD_OBJECT) break
                    try { Thread.sleep(40) } catch (_: InterruptedException) { break }
                    continue
                }
                consecutiveReadErrors = 0

                val samples = FloatArray(count) { frame[it] / 32768.0f }
                var sum = 0.0
                for (sample in samples) sum += sample * sample
                val rms = sqrt(sum / samples.size)
                // Sensibilitate mai mare pentru vorbire normala la distanta de telefon.
                val voiced = rms >= 0.0030

                if (!speechStarted) {
                    if (voiced) {
                        speechStarted = true
                        speechFrames = 0
                        silenceFrames = 0
                        while (preRoll.isNotEmpty()) segment.addAll(preRoll.removeFirst().toList())
                        segment.addAll(samples.toList())
                        speechFrames++
                    } else {
                        preRoll.addLast(samples)
                        while (preRoll.size > 20) preRoll.removeFirst()
                    }
                } else {
                    segment.addAll(samples.toList())
                    speechFrames++
                    if (voiced) silenceFrames = 0 else silenceFrames++
                    if (silenceFrames >= silenceLimit || segment.size >= maxSegmentSamples) {
                        if (speechFrames >= minSpeechFrames) {
                            val clip = segment.toFloatArray()
                            decodeExecutor?.execute { recognizeClip(clip) }
                        }
                        segment = ArrayList(SAMPLE_RATE)
                        speechStarted = false
                        silenceFrames = 0
                        speechFrames = 0
                        preRoll.clear()
                    }
                }
            }
        } finally {
            // Nu lăsăm serviciul blocat cu recording=true după ce Android închide AudioRecord.
            recording = false
            try { recorder.stop() } catch (_: Exception) {}
            try { recorder.release() } catch (_: Exception) {}
            if (audioRecord === recorder) audioRecord = null

            // Dacă standby este încă activ, reconstruim captura fără repornirea manuală a aplicației.
            if (standbyListening) {
                handler.postDelayed({
                    if (standbyListening && !recording && offlineRecognizer != null) {
                        try {
                            startContinuousMicrophone()
                        } catch (e: Exception) {
                            updateNotification("Repornez microfonul: ${e.message ?: "eroare audio"}.")
                            handler.postDelayed({
                                if (standbyListening && !recording && offlineRecognizer != null) {
                                    try { startContinuousMicrophone() } catch (_: Exception) {}
                                }
                            }, 1800)
                        }
                    }
                }, 700)
            }
        }
    }

    private fun recognizeClip(samples: FloatArray) {
        if (!standbyListening) return
        val recognizer = offlineRecognizer ?: return
        var stream: com.k2fsa.sherpa.onnx.OfflineStream? = null
        try {
            stream = recognizer.createStream()
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            val spoken = recognizer.getResult(stream).text.trim()
            if (spoken.isNotBlank()) {
                val normalized = normalizeStandbySpeech(spoken)
                if (containsWakePhrase(normalized) || isReadChoice(normalized) || isDirectReadCommand(normalized)) {
                    handler.post { handleStandbySpeech(spoken) }
                }
            }
        } catch (_: Exception) {
            // O segmentare nereușită nu oprește captarea continuă a microfonului.
        } finally {
            try { stream?.release() } catch (_: Exception) {}
        }
    }

    private fun normalizeStandbySpeech(value: String): String =
        value.lowercase(Locale("ro", "RO"))
            .replace("ă", "a").replace("â", "a").replace("î", "i")
            .replace("ș", "s").replace("ş", "s").replace("ț", "t").replace("ţ", "t")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
            .replace(Regex("\\bathena\\b"), "atena")
            .replace(Regex("\\ba\\s+tena\\b"), "atena")
            .replace(Regex("\\ba\\s+te\\s+na\\b"), "atena")

    private fun containsWakePhrase(value: String): Boolean {
        val words = normalizeStandbySpeech(value).split(" ")
        // Potrivire strictă: variantele aproximative declanșau asistentul
        // la cuvinte obișnuite care începeau cu "aten...".
        return words.any { word -> word == "atena" || word == "athena" }
    }

    private fun isDirectReadCommand(value: String): Boolean {
        val n = normalizeStandbySpeech(value)
        return n.contains("citeste mesajele") || n.contains("citeste mesajul") ||
            n.contains("citeste notificarile") || n.contains("citeste notificarea") ||
            n.contains("citeste sms") || n.contains("citeste whatsapp") ||
            n.contains("citeste ultimele mesaje") || n.contains("citeste mesajele noi")
    }

    private fun isReadChoice(value: String): Boolean {
        val n = normalizeStandbySpeech(value)
        val waiting = getSharedPreferences("atena_notifications", MODE_PRIVATE)
            .getBoolean("awaiting_read_choice", false)
        if (!waiting) return n.contains("citeste") || n.contains("citesc")
        return n.contains("citeste") || n.contains("citesc") ||
            n == "da" || n == "acum" || n == "sigur" || n == "bine" ||
            n == "da citeste" || n == "da citeste acum"
    }

    private fun handleStandbySpeech(spoken: String) {
        if (!standbyListening) return
        val normalized = normalizeStandbySpeech(spoken)
        val wake = containsWakePhrase(spoken)
        val read = isReadChoice(spoken) || isDirectReadCommand(normalized)
        val later = normalized.contains("mai tarziu") || normalized.contains("nu acum") ||
            normalized == "mai tarziu"
        if (later) {
            getSharedPreferences("atena_notifications", MODE_PRIVATE).edit()
                .putBoolean("awaiting_read_choice", false).apply()
            return
        }
        if (!wake && !read) return

        stopWakeWordListening()
        getSharedPreferences("atena_private", MODE_PRIVATE).edit()
            .putBoolean("standby_mode", false).apply()
        acquireScreenWakeLock()
        val command = spoken.replace(
            Regex("(?i)\\b(?:atena|athena|a\\s+tena|a\\s+te\\s+na)\\b[,\\s.!?;:]*"),
            ""
        ).trim()
        val targetAction = if (read) ACTION_READ_NOTIFICATION else ACTION_WAKEWORD
        getSharedPreferences("atena_private", MODE_PRIVATE).edit()
            .putBoolean("standby_mode", false)
            .putString("pending_wake_action", targetAction)
            .putString("pending_wake_spoken", command)
            .putLong("pending_wake_at", System.currentTimeMillis())
            .apply()
        val wakeIntent = Intent(this, MainActivity::class.java).apply {
            action = targetAction
            putExtra(EXTRA_SPOKEN, command)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        showWakeNotification(wakeIntent)
        updateNotification(if (read) "Comanda de citire a fost detectată." else "Atena detectată. Matei revine la conversație.")
        try {
            startActivity(wakeIntent)
        } catch (_: Exception) {
            if (wake) updateNotification("Atena detectată. Atinge notificarea Matei pentru a reveni.")
        }
    }

    private fun acquireStandbyWakeLock() {
        try {
            val manager = getSystemService(POWER_SERVICE) as PowerManager
            if (wakeLock?.isHeld == true) wakeLock?.release()
            wakeLock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MateiAI:StandbyAudio").apply {
                setReferenceCounted(false)
                // CPU-ul rămâne activ cât timp serviciul ascultă; limita protejează bateria
                // dacă Android oprește serviciul fără să mai livreze onDestroy().
                acquire(6L * 60L * 60L * 1000L)
            }
        } catch (e: Exception) {
            updateNotification("Ascultarea poate fi întreruptă de economisirea bateriei: ${e.message ?: "eroare WakeLock"}.")
        }
    }

    private fun stopWakeWordListening() {
        standbyListening = false
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
        recording = false
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
        try { captureThread?.join(500) } catch (_: Exception) {}
        captureThread = null
        decodeExecutor?.shutdownNow()
        decodeExecutor = null
        try { offlineRecognizer?.release() } catch (_: Exception) {}
        offlineRecognizer = null
    }

    private fun acquireScreenWakeLock() {
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (wakeLock?.isHeld == true) wakeLock?.release()
            wakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "MateiAI:WakeOnAtena"
            ).apply { acquire(8_000L) }
        } catch (_: Exception) {}
    }

    private fun showWakeNotification(wakeIntent: Intent) {
        val manager = getSystemService(NotificationManager::class.java)
        val pending = PendingIntent.getActivity(
            this, 18, wakeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        )
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Matei te-a auzit!")
                .setContentText("Atinge pentru a continua conversația sau citirea mesajului.")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setCategory(Notification.CATEGORY_CALL).setContentIntent(pending)
                .setFullScreenIntent(pending, true).setAutoCancel(true).build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setContentTitle("Atena te-a auzit!")
                .setContentText("Atinge pentru a redeschide Matei.")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pending).setFullScreenIntent(pending, true).setAutoCancel(true).build()
        }
        manager.notify(NOTIFICATION_ID + 1, notification)
    }

    private fun updateNotification(message: String) {
        val manager = getSystemService(NotificationManager::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 17,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        )
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID).setContentTitle("Matei AI • standby")
                .setContentText(message).setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pendingIntent).setOngoing(true).build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setContentTitle("Matei AI • standby")
                .setContentText(message).setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pendingIntent).setOngoing(true).build()
        }
        manager.notify(NOTIFICATION_ID, notification)
    }

    override fun onDestroy() {
        stopWakeWordListening()
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
