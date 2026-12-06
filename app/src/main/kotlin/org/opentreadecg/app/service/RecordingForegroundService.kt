package org.opentreadecg.app.service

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
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.opentreadecg.app.AppContainer
import org.opentreadecg.app.MainActivity
import org.opentreadecg.app.R
import org.opentreadecg.app.appContainer
import org.opentreadecg.app.data.logError
import org.opentreadecg.app.model.AppSettings
import org.opentreadecg.app.model.BleConnectionState
import org.opentreadecg.app.model.LiveRecordingSnapshot
import org.opentreadecg.app.model.RecordingMode
import org.opentreadecg.app.model.RecordingWarnings
import org.opentreadecg.core.workout.WorkoutState

/**
 * Keeps the process and CPU alive while recording, connects the sensors and exports on finish.
 * All fields are confined to the main thread. If the process is killed the service is not restarted;
 * the interrupted session is finalized at the next app start.
 */
class RecordingForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val container: AppContainer get() = appContainer
    private var wakeLock: PowerManager.WakeLock? = null
    private var startJob: Job? = null
    private var recording = false
    private var pendingFinishes = 0
    private var latestStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        channel.description = getString(R.string.notification_channel_description)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        scope.launch {
            container.recordingState.map(::notificationKey).distinctUntilChanged().collect {
                if (recording || pendingFinishes > 0) {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_START -> startRecording(intent)
            ACTION_PAUSE -> container.recordingActor.pause()
            ACTION_RESUME -> container.recordingActor.resume()
            ACTION_FINISH -> finishRecording()
        }
        stopIfDone()
        return START_NOT_STICKY
    }

    private fun startRecording(intent: Intent) {
        // Every startForegroundService() call must be answered, even when already recording.
        if (!promoteToForeground() || recording) return
        val mode = intent.getStringExtra(EXTRA_MODE)
            ?.let { name -> RecordingMode.entries.find { it.name == name } }
        if (mode == null) {
            container.releaseSensorsFromRecording()
            return
        }
        container.reserveSensorsForRecording()
        recording = true
        acquireWakeLock()
        startJob = scope.launch {
            val started = try {
                beginSession(mode)
            } catch (e: Exception) {
                container.diagnosticLogger.logError("recording_start_failed", e)
                container.recordingActor.warn(RecordingWarnings.SERVICE_START_FAILED)
                false
            }
            if (!started) {
                recording = false
                container.releaseSensorsFromRecording()
                disconnectSensors()
                stopIfDone()
            }
        }
    }

    private suspend fun beginSession(mode: RecordingMode): Boolean {
        val settings = container.settingsStore.settings.first()
        val h10Id = settings.h10DeviceId
        val treadmill = settings.ftmsAddress
        if ((mode.usesH10 && h10Id == null) || (mode.usesTreadmill && treadmill == null)) {
            container.recordingActor.warn(RecordingWarnings.DEVICE_NOT_CONFIGURED)
            return false
        }
        container.recordingActor.start(RecordingConfig(mode, settings)) ?: return false
        if (mode.usesH10 && h10Id != null) {
            container.polarController.connect(h10Id)
        } else {
            container.polarController.disconnect()
        }
        if (mode.usesTreadmill && treadmill != null) {
            container.ftmsController.connect(treadmill, settings.inclineProfileFor(treadmill))
        } else {
            container.ftmsController.disconnect()
        }
        return true
    }

    private fun finishRecording() {
        if (!recording) return
        pendingFinishes++
        scope.launch {
            try {
                startJob?.join()
                if (recording) {
                    recording = false
                    container.releaseSensorsFromRecording()
                    disconnectSensors()
                    val handoff = launchApplicationFinishAndExport()
                    withTimeoutOrNull(EXPORT_GRACE_MS) { handoff.join() }
                }
            } catch (e: Exception) {
                container.diagnosticLogger.logError("recording_finish_failed", e)
            } finally {
                pendingFinishes--
                stopIfDone()
            }
        }
    }

    /**
     * Runs finalization and the auto-export decision inside [AppContainer.applicationScope] so service
     * destruction mid-finish never drops auto-export or leaves resources uncleaned.
     */
    private fun launchApplicationFinishAndExport(): Job {
        val finishDeferred = container.recordingActor.finish()
        return container.applicationScope.launch {
            val session = try {
                finishDeferred.await()
            } catch (e: Exception) {
                container.diagnosticLogger.logError("app_finish_await_failed", e)
                null
            } ?: return@launch
            try {
                val settings = container.settingsStore.settings.first()
                if (settings.autoExportOnFinish) {
                    container.safExporter.exportSession(session.sessionId, settings)
                }
            } catch (e: Exception) {
                container.diagnosticLogger.logError("auto_export_handoff_failed", e)
            }
        }
    }

    private fun disconnectSensors() {
        container.polarController.disconnect()
        container.ftmsController.disconnect()
    }

    private fun stopIfDone() {
        if (recording || pendingFinishes > 0) return
        releaseWakeLock()
        // Has no effect if a newer start request is already on its way.
        stopSelfResult(latestStartId)
    }

    override fun onDestroy() {
        if (recording) {
            recording = false
            container.releaseSensorsFromRecording()
            disconnectSensors()
            // Stopped from outside: application-scoped job still saves and runs auto-export.
            launchApplicationFinishAndExport()
        } else {
            container.releaseSensorsFromRecording()
        }
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    private fun promoteToForeground(): Boolean = try {
        startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        true
    } catch (e: RuntimeException) {
        // SecurityException without Bluetooth permission, or a disallowed background start.
        container.diagnosticLogger.logError("foreground_start_failed", e)
        container.recordingActor.warn(RecordingWarnings.SERVICE_START_FAILED)
        false
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenTreadECG:recording")
            .apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    private data class NotificationKey(val state: WorkoutState, val mode: RecordingMode?, val sensorMissing: Boolean)

    private fun notificationKey(snapshot: LiveRecordingSnapshot): NotificationKey {
        val mode = snapshot.mode
        val h10Missing = mode?.usesH10 == true && snapshot.h10State != BleConnectionState.CONNECTED
        val ftmsMissing = mode?.usesTreadmill == true && snapshot.ftmsState != BleConnectionState.CONNECTED
        return NotificationKey(snapshot.workoutState, mode, h10Missing || ftmsMissing)
    }

    private fun buildNotification(): Notification {
        val snapshot = container.recordingState.value
        val key = notificationKey(snapshot)
        val title = when (key.state) {
            WorkoutState.IDLE -> R.string.notification_starting
            WorkoutState.RECORDING -> R.string.notification_recording
            WorkoutState.PAUSED -> R.string.notification_paused
            // A previous session may still read FINISHED while a new one is starting.
            WorkoutState.FINISHED ->
                if (pendingFinishes > 0) R.string.notification_saving else R.string.notification_starting
        }
        val active = key.state == WorkoutState.RECORDING || key.state == WorkoutState.PAUSED
        val text = when {
            active && key.sensorMissing -> R.string.notification_sensor_connecting
            key.mode == RecordingMode.H10_ONLY -> R.string.notification_mode_h10
            key.mode == RecordingMode.H10_AND_TREADMILL -> R.string.notification_mode_h10_treadmill
            key.mode == RecordingMode.TREADMILL_ONLY -> R.string.notification_mode_treadmill
            else -> null
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(title))
            .setContentText(text?.let(::getString))
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setShowWhen(false)
        when (key.state) {
            WorkoutState.RECORDING -> builder
                // The system animates the timer, so the notification needs no per-second update.
                .setUsesChronometer(true)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis() - snapshot.timerMs)
                .addAction(0, getString(R.string.notification_action_pause), serviceAction(ACTION_PAUSE))
            WorkoutState.PAUSED ->
                builder.addAction(0, getString(R.string.notification_action_resume), serviceAction(ACTION_RESUME))
            else -> Unit
        }
        return builder.build()
    }

    private fun serviceAction(action: String): PendingIntent =
        PendingIntent.getService(this, 0, intent(this, action), PendingIntent.FLAG_IMMUTABLE)

    companion object {
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_START = "org.opentreadecg.app.action.START"
        private const val ACTION_PAUSE = "org.opentreadecg.app.action.PAUSE"
        private const val ACTION_RESUME = "org.opentreadecg.app.action.RESUME"
        private const val ACTION_FINISH = "org.opentreadecg.app.action.FINISH"
        private const val EXTRA_MODE = "mode"
        private const val WAKE_LOCK_TIMEOUT_MS = 24 * 60 * 60 * 1000L
        private const val EXPORT_GRACE_MS = 3 * 60 * 1000L

        private fun intent(context: Context, action: String) =
            Intent(context, RecordingForegroundService::class.java).setAction(action)

        /** Call from a visible activity. Returns false if a Bluetooth permission is missing. */
        fun start(context: Context, mode: RecordingMode): Boolean {
            val permissions = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            val granted = permissions.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
            if (!granted) return false
            context.startForegroundService(intent(context, ACTION_START).putExtra(EXTRA_MODE, mode.name))
            return true
        }

        /** Saves the session, then stops the service. Pause, lap and marker go straight to the actor. */
        fun finish(context: Context) {
            context.startService(intent(context, ACTION_FINISH))
        }
    }
}
