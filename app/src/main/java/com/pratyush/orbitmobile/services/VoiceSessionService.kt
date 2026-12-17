package com.pratyush.orbitmobile.services

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.pratyush.orbitmobile.MainActivity
import com.pratyush.orbitmobile.OrbitMobileApp
import com.pratyush.orbitmobile.R
import com.pratyush.orbitmobile.core.navigation.AppRoute
import com.pratyush.orbitmobile.core.voice.VoiceSessionController
import com.pratyush.orbitmobile.domain.model.VoiceSessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Dedicated foreground service (type = microphone) that owns the continuous
 * [android.speech.SpeechRecognizer] lifecycle while the user's Live Voice
 * session is active, surviving screen lock, folding, and Activity recreation.
 */
class VoiceSessionService : Service() {

    companion object {
        private const val TAG = "OrbitVoiceService"
        private const val CHANNEL_ID = "orbit_voice_channel"
        private const val NOTIFICATION_ID = 4201

        const val ACTION_START_VOICE = "com.pratyush.orbitmobile.action.START_VOICE"
        const val ACTION_STOP_VOICE = "com.pratyush.orbitmobile.action.STOP_VOICE"

        fun start(context: Context) {
            val intent = Intent(context, VoiceSessionService::class.java).apply {
                action = ACTION_START_VOICE
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, VoiceSessionService::class.java).apply {
                action = ACTION_STOP_VOICE
            }
            try {
                context.startService(intent)
            } catch (t: Throwable) {
                Log.w(TAG, "stop service intent skipped: ${t.message}")
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateObserverJob: Job? = null
    private var hasStartedRecognitionInService = false

    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private val controller: VoiceSessionController
        get() = (application as OrbitMobileApp).appContainer.voiceSessionController

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                controller.pauseForInterruption("Paused: another audio/call event is active")
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                controller.resumeFromInterruption()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                controller.pauseForInterruption(
                    reason = "Interrupted: audio focus lost to another app",
                    showOppoBatteryTip = true
                )
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_VOICE -> {
                Log.i(TAG, "Stop requested via notification or UI")
                controller.stopSession()
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
            ACTION_START_VOICE, null -> {
                if (!hasRecordAudioPermission()) {
                    Log.w(TAG, "RECORD_AUDIO not granted; refusing to start microphone FGS")
                    controller.failSession("Microphone permission is required.")
                    stopSelf()
                    return START_NOT_STICKY
                }

                try {
                    val notification = buildNotification("Starting live transcription...")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        startForeground(
                            NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        )
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                } catch (sec: SecurityException) {
                    Log.e(TAG, "SecurityException starting microphone FGS: ${sec.message}", sec)
                    controller.failSession("Microphone foreground service permission denied.")
                    stopSelf()
                    return START_NOT_STICKY
                } catch (t: Throwable) {
                    Log.e(TAG, "Failed to start foreground voice service: ${t.message}", t)
                    controller.failSession("Unable to start background voice service.")
                    stopSelf()
                    return START_NOT_STICKY
                }

                requestAudioFocus()
                observeControllerState()
                if (!hasStartedRecognitionInService) {
                    hasStartedRecognitionInService = true
                    controller.beginRecognitionSession()
                }
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun observeControllerState() {
        stateObserverJob?.cancel()
        stateObserverJob = serviceScope.launch {
            controller.snapshot.collectLatest { snapshot ->
                when (snapshot.state) {
                    VoiceSessionState.LISTENING -> {
                        updateNotification("Listening continuously on LAN")
                    }
                    VoiceSessionState.RECOGNIZER_RESTARTING -> {
                        updateNotification("Listening (refreshing recognizer)...")
                    }
                    VoiceSessionState.INTERRUPTED -> {
                        updateNotification(snapshot.statusMessage ?: "Voice session paused")
                    }
                    VoiceSessionState.CONNECTING,
                    VoiceSessionState.STARTING -> {
                        updateNotification("Preparing microphone...")
                    }
                    VoiceSessionState.IDLE,
                    VoiceSessionState.ERROR -> {
                        if (hasStartedRecognitionInService) {
                            stopForegroundAndSelf()
                        }
                    }
                    VoiceSessionState.STOPPING -> {
                        updateNotification("Stopping microphone...")
                    }
                }
            }
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestAudioFocus() {
        val manager = audioManager ?: return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
        audioFocusRequest = request
        manager.requestAudioFocus(request)
    }

    private fun abandonAudioFocus() {
        val request = audioFocusRequest ?: return
        audioManager?.abandonAudioFocusRequest(request)
        audioFocusRequest = null
    }

    private fun stopForegroundAndSelf() {
        hasStartedRecognitionInService = false
        abandonAudioFocus()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "ORBIT Live Voice",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active microphone session for Voice Command PC"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(contentText: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_ROUTE, AppRoute.VoiceCommand.route)
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, VoiceSessionService::class.java).apply {
            action = ACTION_STOP_VOICE
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("ORBIT Live Voice")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPendingIntent)
            .addAction(
                android.R.drawable.ic_media_pause,
                "Stop Listening",
                stopPendingIntent
            )
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        controller.stopSession(reason = "App task closed")
        stopForegroundAndSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stateObserverJob?.cancel()
        controller.stopSession()
        abandonAudioFocus()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
