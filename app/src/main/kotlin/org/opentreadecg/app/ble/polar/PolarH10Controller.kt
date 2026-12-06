package org.opentreadecg.app.ble.polar

import android.content.Context
import android.os.SystemClock
import com.polar.androidcommunications.api.ble.model.DisInfo
import com.polar.sdk.api.PolarBleApi
import com.polar.sdk.api.PolarBleApi.PolarBleSdkFeature
import com.polar.sdk.api.PolarBleApiCallback
import com.polar.sdk.api.PolarBleApiDefaultImpl
import com.polar.sdk.api.PolarBleDisconnectInfo
import com.polar.sdk.api.model.EcgSample
import com.polar.sdk.api.model.PolarDeviceInfo
import com.polar.sdk.api.model.PolarEcgData
import com.polar.sdk.api.model.PolarHealthThermometerData
import com.polar.sdk.api.model.PolarHrData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.opentreadecg.app.data.DiagnosticSink
import org.opentreadecg.app.data.logError
import org.opentreadecg.app.model.BleConnectionState
import org.opentreadecg.app.model.DeviceKind
import org.opentreadecg.app.model.ScannedDevice

/** One ECG notification. [sensorNs] is the H10 clock and [monotonicNs] the phone's arrival time. */
class EcgBatch(val sensorNs: LongArray, val microvolts: IntArray, val monotonicNs: Long) {
    init {
        require(sensorNs.size == microvolts.size)
    }
}

/** [rrs] holds raw 1/1024 s ticks and [rrsMs] the same intervals in milliseconds. */
class HrPacket(val bpm: Int, val rrs: List<Int>, val rrsMs: List<Int>, val monotonicNs: Long)

data class H10Status(
    val state: BleConnectionState = BleConnectionState.DISCONNECTED,
    val batteryPct: Int? = null,
    val contactStatus: Boolean? = null,
    val contactSupported: Boolean = false,
    /** True while ECG batches keep arriving. */
    val signalFresh: Boolean = false,
)

/** Called synchronously from SDK threads; implementations must only enqueue. */
interface H10Listener {
    fun onEcgBatch(batch: EcgBatch)
    fun onHeartRate(packet: HrPacket)
}

class PolarH10Controller(
    private val context: Context,
    private val scope: CoroutineScope,
    private val diagnostics: DiagnosticSink = DiagnosticSink.None,
    val accStream: H10AccStreamPort = DisabledH10AccStream,
) {
    @Volatile
    var listener: H10Listener? = null

    private val mutableStatus = MutableStateFlow(H10Status())
    val status: StateFlow<H10Status> = mutableStatus.asStateFlow()

    /** Guards the target device, [generation] and jobs against concurrent SDK callbacks. */
    private val lock = Any()
    private var target: String? = null
    private var streamJob: Job? = null
    private var watchdogJob: Job? = null

    /** Changes on every connect, disconnect and stream restart, so late emissions are dropped. */
    @Volatile
    private var generation = 0L

    @Volatile
    private var lastEcgNs = 0L

    /** Last connection attempt or stream start, whichever came later. */
    @Volatile
    private var lastActionNs = 0L

    // SDK calls run in order and outside [lock], because SDK callbacks take [lock] themselves.
    private val sdkCommands = Dispatchers.Default.limitedParallelism(1)
    private val streamLifecycleMutex = Mutex()

    private val readyFeatures = MutableStateFlow<Set<PolarBleSdkFeature>>(emptySet())

    // Created on first use because the SDK needs the Bluetooth permissions to be granted already.
    private val api: PolarBleApi by lazy {
        PolarBleApiDefaultImpl.defaultImplementation(
            context.applicationContext,
            setOf(
                PolarBleSdkFeature.FEATURE_HR,
                PolarBleSdkFeature.FEATURE_POLAR_ONLINE_STREAMING,
                PolarBleSdkFeature.FEATURE_BATTERY_INFO,
                PolarBleSdkFeature.FEATURE_DEVICE_INFO,
            ),
        ).apply {
            setApiCallback(callback)
            setAutomaticReconnection(true)
        }
    }

    /** Scans while collected. Fails if Bluetooth is off or the permission is missing. */
    fun scanDevices(): Flow<ScannedDevice> = flow { emitAll(api.searchForDevice()) }
        .filter { it.name.contains("H10", ignoreCase = true) }
        .map { ScannedDevice(it.deviceId, it.name, it.rssi, DeviceKind.POLAR_H10) }

    fun connect(deviceId: String) {
        synchronized(lock) {
            if (target.equals(deviceId, ignoreCase = true)) return
            disconnectLocked()
            target = deviceId
            generation++
            lastEcgNs = 0L
            mutableStatus.value = H10Status(state = BleConnectionState.CONNECTING)
            requestConnectionLocked(deviceId)
            watchdogJob = scope.launch { watch() }
        }
    }

    fun disconnect() = synchronized(lock) { disconnectLocked() }

    private fun disconnectLocked() {
        val previous = target ?: return
        target = null
        generation++
        watchdogJob?.cancel()
        streamJob?.cancel()
        readyFeatures.value = emptySet()
        mutableStatus.value = H10Status()
        scope.launch(sdkCommands) {
            try {
                api.disconnectFromDevice(previous)
            } catch (e: Exception) {
                diagnostics.logError("h10_disconnect_failed", e)
            }
        }
    }

    private fun requestConnectionLocked(deviceId: String) {
        lastActionNs = SystemClock.elapsedRealtimeNanos()
        scope.launch(sdkCommands) {
            try {
                api.connectToDevice(deviceId)
            } catch (e: Exception) {
                diagnostics.logError("h10_connect_failed", e)
                synchronized(lock) {
                    if (target == deviceId) mutableStatus.update { it.copy(state = BleConnectionState.ERROR) }
                }
            }
        }
    }

    private suspend fun watch() {
        while (true) {
            delay(1_000)
            synchronized(lock) {
                val deviceId = target ?: return
                val now = SystemClock.elapsedRealtimeNanos()
                val connected = status.value.state == BleConnectionState.CONNECTED
                val fresh = connected && lastEcgNs != 0L && now - lastEcgNs < FRESH_NS
                mutableStatus.update { it.copy(signalFresh = fresh) }
                if (now - maxOf(lastActionNs, lastEcgNs) >= STALL_NS) {
                    if (connected) {
                        diagnostics.log("h10_stream_restart", emptyMap())
                        startStreamsLocked(deviceId)
                    } else {
                        // The SDK reconnects by itself, but a search that died (e.g. radio off) does not resume.
                        requestConnectionLocked(deviceId)
                    }
                }
            }
        }
    }

    private fun startStreamsLocked(deviceId: String) {
        val oldJob = streamJob
        streamJob = null
        lastActionNs = SystemClock.elapsedRealtimeNanos()
        val current = ++generation
        scope.launch {
            streamLifecycleMutex.withLock {
                // Wait for old collectors to complete SDK PMD teardown before launching replacements.
                oldJob?.cancelAndJoin()
                synchronized(lock) {
                    if (target != deviceId || generation != current) return@withLock
                    streamJob = scope.launch {
                        launch {
                            keepCollecting("ecg", PolarBleSdkFeature.FEATURE_POLAR_ONLINE_STREAMING) {
                                val settings = api.requestStreamSettings(deviceId, PolarBleApi.PolarDeviceDataType.ECG)
                                api.startEcgStreaming(deviceId, settings.maxSettings()).collect { onEcg(current, it) }
                            }
                        }
                        launch {
                            keepCollecting("hr", PolarBleSdkFeature.FEATURE_HR) {
                                api.startHrStreaming(deviceId).collect { onHr(current, it) }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Restarts a stream that ends or fails until this connection's job is cancelled. */
    private suspend fun keepCollecting(name: String, feature: PolarBleSdkFeature, collect: suspend () -> Unit) {
        while (true) {
            readyFeatures.first { feature in it }
            try {
                collect()
            } catch (e: Throwable) {
                // The SDK may end its flows with its own CancellationException; only obey ours.
                currentCoroutineContext().ensureActive()
                if (e is Error) throw e
                diagnostics.log("h10_stream_error", mapOf("stream" to name, "error" to e.javaClass.simpleName))
            }
            delay(STREAM_RETRY_MS)
        }
    }

    private fun onEcg(streamGeneration: Long, data: PolarEcgData) {
        val samples = data.samples.filterIsInstance<EcgSample>()
        if (samples.isEmpty()) return
        val now = SystemClock.elapsedRealtimeNanos()
        val batch = EcgBatch(
            sensorNs = LongArray(samples.size) { samples[it].timeStamp },
            microvolts = IntArray(samples.size) { samples[it].voltage },
            monotonicNs = now,
        )
        synchronized(lock) {
            if (streamGeneration != generation) return
            lastEcgNs = now
            listener?.onEcgBatch(batch)
        }
    }

    private fun onHr(streamGeneration: Long, data: PolarHrData) {
        if (data.samples.isEmpty()) return
        val now = SystemClock.elapsedRealtimeNanos()
        synchronized(lock) {
            if (streamGeneration != generation) return
            for (sample in data.samples) {
                mutableStatus.update {
                    it.copy(
                        contactStatus = sample.contactStatus.takeIf { sample.contactStatusSupported },
                        contactSupported = sample.contactStatusSupported,
                    )
                }
                listener?.onHeartRate(HrPacket(sample.hr, sample.rrs, sample.rrsMs, now))
            }
        }
    }

    private val callback = object : PolarBleApiCallback() {
        override fun blePowerStateChanged(powered: Boolean) = synchronized(lock) {
            diagnostics.log("bluetooth_power", mapOf("on" to powered))
            if (target != null && !powered) onConnectionLostLocked()
        }

        override fun deviceConnecting(polarDeviceInfo: PolarDeviceInfo) = ifTarget(polarDeviceInfo) {
            mutableStatus.update {
                if (it.state == BleConnectionState.ERROR) it.copy(state = BleConnectionState.CONNECTING) else it
            }
        }

        override fun deviceConnected(polarDeviceInfo: PolarDeviceInfo) = ifTarget(polarDeviceInfo) { deviceId ->
            diagnostics.log("h10_connected", emptyMap())
            mutableStatus.update { it.copy(state = BleConnectionState.CONNECTED) }
            startStreamsLocked(deviceId)
        }

        override fun deviceDisconnected(polarDeviceInfo: PolarDeviceInfo, info: PolarBleDisconnectInfo) =
            ifTarget(polarDeviceInfo) {
                diagnostics.log("h10_disconnected", mapOf("reason" to info.reason, "gatt" to info.gattStatus))
                if (status.value.state == BleConnectionState.CONNECTING) {
                    // The previous link just closed and the SDK ignored our request meanwhile: retry soon.
                    lastActionNs = SystemClock.elapsedRealtimeNanos() - STALL_NS + QUICK_RETRY_NS
                } else {
                    onConnectionLostLocked()
                }
            }

        override fun bleSdkFeatureReady(identifier: String, feature: PolarBleSdkFeature) = synchronized(lock) {
            if (identifier.equals(target, ignoreCase = true)) readyFeatures.update { it + feature }
        }

        override fun batteryLevelReceived(identifier: String, level: Int) = synchronized(lock) {
            if (identifier.equals(target, ignoreCase = true)) mutableStatus.update { it.copy(batteryPct = level) }
        }

        override fun disInformationReceived(identifier: String, disInfo: DisInfo) = Unit

        override fun htsNotificationReceived(identifier: String, data: PolarHealthThermometerData) = Unit
    }

    private fun onConnectionLostLocked() {
        generation++
        streamJob?.cancel()
        readyFeatures.value = emptySet()
        lastActionNs = SystemClock.elapsedRealtimeNanos()
        mutableStatus.update {
            it.copy(state = BleConnectionState.RECONNECTING, contactStatus = null, signalFresh = false)
        }
    }

    private inline fun ifTarget(info: PolarDeviceInfo, action: (String) -> Unit) = synchronized(lock) {
        val deviceId = target
        if (deviceId != null && info.deviceId.equals(deviceId, ignoreCase = true)) action(deviceId)
    }

    private companion object {
        const val FRESH_NS = 3_000_000_000L
        const val STALL_NS = 30_000_000_000L
        const val QUICK_RETRY_NS = 2_000_000_000L
        const val STREAM_RETRY_MS = 2_000L
    }
}
