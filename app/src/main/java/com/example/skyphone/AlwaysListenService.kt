package com.example.skyphone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import java.util.Locale

/**
 * User-enabled, visible foreground microphone service.
 * It waits for the wake phrase "스카이폰" and then accepts one spoken command.
 */
class AlwaysListenService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var restartTask: Runnable? = null
    private var waitingForCommand = false
    private var waitingTimeout: Runnable? = null
    private var onDeviceEngine = false
    private var preferOnDeviceEngine = true
    private var consecutiveErrors = 0
    private var stopping = false

    override fun onCreate() {
        super.onCreate()
        active = true
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopListeningAndSelf()
            return START_NOT_STICKY
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "마이크 권한이 필요합니다.", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: SecurityException) {
            Toast.makeText(this, "항상 듣기를 시작할 권한이 없습니다.", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }

        stopping = false
        if (recognizer == null && restartTask == null) startRecognition()
        return START_STICKY
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 10, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 11,
            Intent(this, AlwaysListenService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val engineText = if (onDeviceEngine) "기기 내 음성 인식" else "기본 음성 인식 서비스"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("SkyPhone · 항상 듣기 켜짐")
                .setContentText("‘스카이폰’ 호출어 대기 중 · $engineText")
                .setContentIntent(openApp)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(android.R.drawable.ic_media_pause, "듣기 끄기", stop)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("SkyPhone · 항상 듣기 켜짐")
                .setContentText("‘스카이폰’ 호출어 대기 중")
                .setContentIntent(openApp)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_media_pause, "듣기 끄기", stop)
                .build()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "SkyPhone 마이크", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "항상 듣기 기능이 켜져 있을 때 마이크 사용 상태를 표시합니다."
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun startRecognition() {
        if (stopping) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            AgentService.instance?.notifyBubble("음성 인식 서비스를 사용할 수 없어요.")
            stopListeningAndSelf()
            return
        }

        try {
            onDeviceEngine = preferOnDeviceEngine && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
            val r = if (onDeviceEngine) SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
                else SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = r
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    AgentService.instance?.updateVoiceState(true, 0f)
                }
                override fun onBeginningOfSpeech() {
                    AgentService.instance?.updateVoiceState(true, 0.2f)
                }
                override fun onRmsChanged(rmsdB: Float) {
                    val level = ((rmsdB + 4f) / 14f).coerceIn(0f, 1f)
                    AgentService.instance?.updateVoiceState(true, level)
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    AgentService.instance?.updateVoiceState(false, 0f)
                }
                override fun onError(error: Int) {
                    AgentService.instance?.updateVoiceState(false, 0f)
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        AgentService.instance?.notifyBubble("마이크 권한을 확인해 주세요.")
                        stopListeningAndSelf()
                    } else {
                        consecutiveErrors++
                        // Some phones expose an on-device engine but lack the selected language pack.
                        if (onDeviceEngine && (error == 12 || error == 13 || consecutiveErrors >= 2)) {
                            preferOnDeviceEngine = false
                        }
                        scheduleRestart(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 850L else 350L)
                    }
                }
                override fun onResults(results: Bundle?) {
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    AgentService.instance?.updateVoiceState(false, 0f)
                    consecutiveErrors = 0
                    if (phrase.isNotBlank()) handlePhrase(phrase)
                    scheduleRestart(260L)
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val prefs = Prefs(this)
            val language = prefs.language.ifBlank { Locale.getDefault().toLanguageTag() }
            val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                if (onDeviceEngine) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
            r.startListening(request)
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
        } catch (e: Exception) {
            AgentService.instance?.updateVoiceState(false, 0f)
            scheduleRestart(1200L)
        }
    }

    private fun scheduleRestart(delay: Long) {
        if (stopping) return
        recognizer?.let { r ->
            recognizer = null
            try { r.destroy() } catch (_: Exception) {}
        }
        restartTask?.let(handler::removeCallbacks)
        val task = Runnable {
            restartTask = null
            startRecognition()
        }
        restartTask = task
        handler.postDelayed(task, delay)
    }

    private fun handlePhrase(raw: String) {
        val normalized = raw.lowercase(Locale.ROOT)
        val wakeWords = listOf("헤이 스카이폰", "하이 스카이폰", "hey skyphone", "hey sky phone", "스카이폰", "스카이 폰")
        val wake = wakeWords.firstOrNull { normalized.contains(it) }

        if (wake != null) {
            val start = normalized.indexOf(wake) + wake.length
            val command = raw.substring(start.coerceAtMost(raw.length))
                .trim().trimStart(',', '.', '!', '?', '。', '，', ' ') 
            waitingTimeout?.let(handler::removeCallbacks)
            waitingTimeout = null
            if (command.isBlank()) {
                waitingForCommand = true
                AgentService.instance?.notifyBubble("네, 듣고 있어요. 명령을 말해 주세요.")
                waitingTimeout = Runnable { waitingForCommand = false }
                handler.postDelayed(waitingTimeout!!, 10_000L)
            } else {
                waitingForCommand = false
                sendCommand(command)
            }
            return
        }

        if (waitingForCommand) {
            waitingForCommand = false
            waitingTimeout?.let(handler::removeCallbacks)
            waitingTimeout = null
            sendCommand(raw.trim())
        }
    }

    private fun sendCommand(command: String) {
        if (command.isBlank()) return
        val agent = AgentService.instance
        if (agent == null) {
            Toast.makeText(this, "먼저 SkyPhone 접근성 서비스를 켜 주세요.", Toast.LENGTH_LONG).show()
            return
        }
        agent.notifyBubble("실행: ${command.take(42)}")
        agent.startTask(command)
    }

    private fun stopListeningAndSelf() {
        stopping = true
        restartTask?.let(handler::removeCallbacks)
        restartTask = null
        waitingTimeout?.let(handler::removeCallbacks)
        waitingTimeout = null
        recognizer?.let { try { it.cancel(); it.destroy() } catch (_: Exception) {} }
        recognizer = null
        AgentService.instance?.updateVoiceState(false, 0f)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopping = true
        restartTask?.let(handler::removeCallbacks)
        waitingTimeout?.let(handler::removeCallbacks)
        recognizer?.let { try { it.cancel(); it.destroy() } catch (_: Exception) {} }
        recognizer = null
        AgentService.instance?.updateVoiceState(false, 0f)
        active = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.example.skyphone.action.STOP_ALWAYS_LISTEN"
        private const val CHANNEL_ID = "skyphone_mic"
        private const val NOTIFICATION_ID = 4201
        @Volatile var active: Boolean = false
            private set
    }
}
