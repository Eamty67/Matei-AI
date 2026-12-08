package ro.atenaai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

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
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private val recognitionRestart = Runnable {
        if (standbyListening && !listening) startRecognitionAttempt()
    }
    private val recognitionWatchdog = Runnable {
        // Supraveghere rară, doar pentru o sesiune realmente blocată.
        // Nu distrugem recognizerul și nu repornim microfonul la fiecare câteva secunde.
        if (standbyListening && listening) {
            listening = false
            try { recognizer?.cancel() } catch (_: Exception) {}
            handler.removeCallbacks(recognitionRestart)
            handler.postDelayed(recognitionRestart, 1500L)
        }
    }
    private var listening = false
    private var standbyListening = false
    private var preferOfflineWake = false
    private var consecutiveErrors = 0
    private var wakeLock: android.os.PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureForeground()
    }

    private fun ensureForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Matei AI", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            this, 17, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
        )
        val notification: Notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Matei AI ascultă pentru «Atena»")
                .setContentText("În standby, aștept cuvântul de activare.")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pending)
                .setOngoing(true).build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setContentTitle("Matei AI este activ")
                .setContentText("Aștept comanda vocală.")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pending).setOngoing(true).build()
        }
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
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
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED ||
            !SpeechRecognizer.isRecognitionAvailable(this)) {
            updateNotification("Microfonul sau recunoașterea vocală nu este disponibilă.")
            return
        }
        standbyListening = true
        startRecognitionAttempt()
    }

    private fun startRecognitionAttempt() {
        if (!standbyListening || listening) return
        try {
            // Păstrăm aceeași instanță SpeechRecognizer și lărgim fereastra de tăcere:
            // Android nu mai închide sesiunea după câteva secunde fără vorbire.
            // Reluarea rămâne doar o plasă de siguranță pentru erori reale.
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { sr ->
                    sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { listening = true }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() { listening = false }
                    override fun onError(error: Int) {
                        listening = false
                        val languageUnavailable = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                            error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                        consecutiveErrors++
                        if (!preferOfflineWake && (languageUnavailable || consecutiveErrors >= 4)) {
                            preferOfflineWake = true
                            consecutiveErrors = 0
                            updateNotification("Repornez recunoașterea vocală în modul offline.")
                        } else if (preferOfflineWake && languageUnavailable) {
                            preferOfflineWake = false
                            consecutiveErrors = 0
                            updateNotification("Modul offline nu este disponibil. Revin la recunoașterea online.")
                        }
                        scheduleWakeRestart(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1800 else 1500)
                    }
                    override fun onResults(results: Bundle?) {
                        listening = false
                        consecutiveErrors = 0
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty().trim()
                        handleStandbySpeech(spoken)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val spoken = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty().trim()
                        if (containsWakePhrase(spoken) || isReadChoice(spoken)) handleStandbySpeech(spoken)
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }
            }
            val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ro-RO")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ro-RO")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOfflineWake)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 60000L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 45000L)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            recognizer?.startListening(speechIntent)
            handler.removeCallbacks(recognitionWatchdog)
            handler.postDelayed(recognitionWatchdog, 600_000L)
        } catch (_: Exception) {
            listening = false
            scheduleWakeRestart(1200)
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

    private fun containsWakePhrase(value: String): Boolean =
        normalizeStandbySpeech(value).split(" ").any { it == "atena" }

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
        val read = isReadChoice(spoken)
        val later = normalized.contains("mai tarziu") || normalized.contains("nu acum") ||
            normalized == "mai tarziu"
        if (later) {
            getSharedPreferences("atena_notifications", MODE_PRIVATE).edit()
                .putBoolean("awaiting_read_choice", false).apply()
            scheduleWakeRestart(250)
            return
        }
        if (!wake && !read) {
            scheduleWakeRestart(300)
            return
        }

        standbyListening = false
        listening = false
        handler.removeCallbacksAndMessages(null)
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        getSharedPreferences("atena_private", MODE_PRIVATE).edit()
            .putBoolean("standby_mode", false).apply()
        acquireScreenWakeLock()

        val command = spoken.replace(
            Regex("(?i)\\b(?:atena|athena|a\\s+tena|a\\s+te\\s+na)\\b[,\\s.!?;:]*"),
            ""
        ).trim()
        val targetAction = if (read) ACTION_READ_NOTIFICATION else ACTION_WAKEWORD
        // Persistăm comanda înainte de a cere Android să aducă ecranul în față.
        // Dacă lansarea Activity este amânată de politica Android, MainActivity o
        // recuperează la următoarea revenire în prim-plan, fără să piardă „Atena”.
        getSharedPreferences("atena_private", MODE_PRIVATE).edit()
            .putBoolean("standby_mode", false)
            .putString("pending_wake_action", targetAction)
            .putString("pending_wake_spoken", command)
            .putLong("pending_wake_at", System.currentTimeMillis())
            .apply()
        val wakeIntent = Intent(this@AtenaService, MainActivity::class.java).apply {
            action = targetAction
            putExtra(EXTRA_SPOKEN, command)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        showWakeNotification(wakeIntent)
        updateNotification(
            if (read) "Comanda de citire a fost detectată. Deschid mesajul."
            else "Atena detectată. Matei revine la conversație."
        )
        try {
            startActivity(wakeIntent)
        } catch (_: Exception) {
            if (wake) updateNotification("Atena detectată. Atinge notificarea Matei pentru a reveni.")
        }
    }

    private fun scheduleWakeRestart(delay: Long) {
        if (!standbyListening) return
        handler.removeCallbacks(recognitionRestart)
        handler.removeCallbacks(recognitionWatchdog)
        handler.postDelayed(recognitionRestart, delay)
    }

    private fun stopWakeWordListening() {
        standbyListening = false
        listening = false
        handler.removeCallbacksAndMessages(null)
        handler.removeCallbacks(recognitionWatchdog)
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
    }

    private fun acquireScreenWakeLock() {
        try {
            val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
            if (wakeLock?.isHeld == true) wakeLock?.release()
            wakeLock = pm.newWakeLock(
                android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP,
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
                .setCategory(Notification.CATEGORY_CALL)
                .setContentIntent(pending)
                .setFullScreenIntent(pending, true)
                .setAutoCancel(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Atena te-a auzit!")
                .setContentText("Atinge pentru a redeschide Matei.")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pending)
                .setFullScreenIntent(pending, true)
                .setAutoCancel(true)
                .build()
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