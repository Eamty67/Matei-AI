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
        const val EXTRA_SPOKEN = "spoken_text"
        private const val CHANNEL_ID = "matei_alive"
        private const val NOTIFICATION_ID = 17
    }

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var standbyListening = false
    // Preferă motorul Android complet local pentru cuvântul de activare.
    // Dacă limba română nu este disponibilă offline, revine automat la serviciul standard.
    private var usingOnDeviceRecognizer = false
    private var forceSystemRecognizer = false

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
            recognizer?.destroy()
            usingOnDeviceRecognizer = false
            val wakeRecognizer = if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                !forceSystemRecognizer &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
            ) {
                usingOnDeviceRecognizer = true
                SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            } else {
                SpeechRecognizer.createSpeechRecognizer(this)
            }
            recognizer = wakeRecognizer.also { sr ->
                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { listening = true }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() { listening = false }
                    override fun onError(error: Int) {
                        listening = false
                        // Unele telefoane au recunoaștere offline, dar nu au pachetul ro-RO.
                        // În acest caz schimbăm o singură dată pe recognizerul standard.
                        val languageUnavailable = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                            error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                        if (usingOnDeviceRecognizer && languageUnavailable) {
                            forceSystemRecognizer = true
                            updateNotification("Pachetul românesc offline lipsește. Folosesc recunoașterea Android disponibilă.")
                            scheduleWakeRestart(250)
                        } else {
                            scheduleWakeRestart(700)
                        }
                    }
                    override fun onResults(results: Bundle?) {
                        listening = false
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty().trim()
                        // O recunoaștere reușită confirmă că motorul selectat poate procesa româna.
                        if (usingOnDeviceRecognizer) forceSystemRecognizer = false
                        val normalized = spoken.lowercase(Locale("ro", "RO"))
                            .replace("ă", "a").replace("â", "a").replace("î", "i")
                            .replace("ș", "s").replace("ş", "s").replace("ț", "t").replace("ţ", "t")
                        if (Regex("(^|\\s)atena($|\\s)").containsMatchIn(normalized)) {
                            standbyListening = false
                            val command = spoken.replace(Regex("(?i)\\batena\\b[, ]*"), "").trim()
                            getSharedPreferences("atena_private", MODE_PRIVATE).edit()
                                .putBoolean("standby_mode", false).apply()
                            try { recognizer?.cancel() } catch (_: Exception) {}
                            try { recognizer?.destroy() } catch (_: Exception) {}
                            recognizer = null
                            val wakeIntent = Intent(this@AtenaService, MainActivity::class.java).apply {
                                action = ACTION_WAKEWORD
                                putExtra(EXTRA_SPOKEN, command)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            }
                            try { startActivity(wakeIntent) } catch (_: Exception) {
                                updateNotification("Atena detectată. Deschide Matei pentru a continua.")
                            }
                            updateNotification("Atena detectată. Matei a fost reactivat.")
                        } else {
                            scheduleWakeRestart(350)
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }
            val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ro-RO")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ro-RO")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                // În standby ascultăm un singur cuvânt; închidem mai repede segmentul audio.
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 500L)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            recognizer?.startListening(speechIntent)
        } catch (_: Exception) {
            listening = false
            scheduleWakeRestart(1200)
        }
    }

    private fun scheduleWakeRestart(delay: Long) {
        if (!standbyListening) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            if (standbyListening) startRecognitionAttempt()
        }, delay)
    }

    private fun stopWakeWordListening() {
        standbyListening = false
        listening = false
        handler.removeCallbacksAndMessages(null)
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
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
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}