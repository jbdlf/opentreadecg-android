package org.opentreadecg.app

import android.app.Application
import android.content.Context
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import org.opentreadecg.app.ble.ftms.FtmsBleController
import org.opentreadecg.app.ble.polar.EcgRingBuffer
import org.opentreadecg.app.ble.polar.PolarH10Controller
import org.opentreadecg.app.data.AndroidSafDocumentGateway
import org.opentreadecg.app.data.DiagnosticLogger
import org.opentreadecg.app.data.SafExporter
import org.opentreadecg.app.data.SessionRepository
import org.opentreadecg.app.data.SettingsStore
import org.opentreadecg.app.data.ShareIntentFactory
import org.opentreadecg.app.data.logError
import org.opentreadecg.app.model.LiveRecordingSnapshot
import org.opentreadecg.app.service.RecordingClock
import org.opentreadecg.app.service.RecordingEngineActor
import org.opentreadecg.app.service.SensorEventBridge

class OpenTreadEcgApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.start()
    }
}

val Context.appContainer: AppContainer get() = (applicationContext as OpenTreadEcgApp).container

/** Process-wide singletons. [applicationScope] outlives the service so finalization always completes. */
class AppContainer(context: Context) {
    val applicationScope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, error -> diagnosticLogger.logError("background_task_failed", error) },
    )
    val diagnosticLogger: DiagnosticLogger = DiagnosticLogger(context.filesDir, applicationScope)
    val settingsStore = SettingsStore.create(context, applicationScope)
    val sessionRepository = SessionRepository(context.filesDir, diagnostics = diagnosticLogger)
    val safGateway = AndroidSafDocumentGateway(context.contentResolver)
    val safExporter = SafExporter(sessionRepository, safGateway, diagnostics = diagnosticLogger)
    val shareIntents = ShareIntentFactory(context, sessionRepository, diagnosticLogger)

    val ecgRingBuffer = EcgRingBuffer()
    val polarController = PolarH10Controller(context, applicationScope, diagnosticLogger)
    val ftmsController = FtmsBleController(context, applicationScope, diagnosticLogger)

    /** Serializes SAF folder grant acquisition, settings updates, and permission release across targets. */
    val folderGrantMutex = Mutex()

    /** Reserved synchronously when Start is accepted so Home preview cleanup never cuts off a starting session. */
    private val recordingSensorOwner = AtomicBoolean(false)
    val isRecordingSensorOwner: Boolean get() = recordingSensorOwner.get()
    fun reserveSensorsForRecording() = recordingSensorOwner.set(true)
    fun releaseSensorsFromRecording() = recordingSensorOwner.set(false)

    private val clock = object : RecordingClock {
        override fun wallClockMs() = System.currentTimeMillis()
        override fun monotonicNs() = SystemClock.elapsedRealtimeNanos()
    }
    val recordingActor = RecordingEngineActor(
        scope = applicationScope,
        repository = sessionRepository,
        ringBuffer = ecgRingBuffer,
        clock = clock,
        diagnostics = diagnosticLogger,
    )
    val recordingState: StateFlow<LiveRecordingSnapshot> = recordingActor.state

    fun start() {
        SensorEventBridge(polarController, ftmsController, recordingActor, clock).attach(applicationScope)
        applicationScope.launch {
            settingsStore.settings.collect { diagnosticLogger.enabled = it.diagnosticLoggingEnabled }
        }
        applicationScope.launch { sessionRepository.recoverInterruptedSessions() }
    }
}
