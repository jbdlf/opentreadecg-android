package org.opentreadecg.app.ble.ftms

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.os.SystemClock
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.opentreadecg.app.data.DiagnosticSink
import org.opentreadecg.app.data.logError
import org.opentreadecg.app.model.BleConnectionState
import org.opentreadecg.app.model.DeviceKind
import org.opentreadecg.app.model.ScannedDevice
import org.opentreadecg.core.ftms.FtmsTreadmillReading
import org.opentreadecg.core.ftms.InclineScaleProfile
import org.opentreadecg.core.ftms.suggestProfileForDeviceName

/** Called synchronously from Bluetooth threads; implementations must only enqueue. */
interface FtmsListener {
    fun onReading(reading: FtmsTreadmillReading, monotonicNs: Long)
    fun onConnectionState(state: BleConnectionState)
}

/**
 * Read-only FTMS client: the only write it ever issues is the Treadmill Data notification descriptor.
 * Callers must hold `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT`.
 */
@SuppressLint("MissingPermission")
class FtmsBleController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val diagnostics: DiagnosticSink = DiagnosticSink.None,
) {
    @Volatile
    var listener: FtmsListener? = null

    private val mutableState = MutableStateFlow(BleConnectionState.DISCONNECTED)
    val connectionState: StateFlow<BleConnectionState> = mutableState.asStateFlow()

    private val bluetoothManager get() = context.getSystemService(BluetoothManager::class.java)

    /** Guards every field below, plus the decoder and state changes tied to a connection generation. */
    private val lock = Any()
    private var target: String? = null
    private var connectionJob: Job? = null
    private var connectionGeneration = 0L
    private var decoder = FtmsStreamDecoder()

    fun scanTreadmills(): Flow<ScannedDevice> = callbackFlow {
        val scanner = bluetoothManager?.adapter?.bluetoothLeScanner
        if (scanner == null) {
            close(IOException("Bluetooth is off"))
            return@callbackFlow
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord
                val name = record?.deviceName ?: result.device.name
                val advertisesFtms = record?.serviceUuids.orEmpty().contains(ParcelUuid(FTMS_SERVICE))
                val serviceData = record?.getServiceData(ParcelUuid(FTMS_SERVICE))
                if (!isTreadmillAdvertisement(name, advertisesFtms, serviceData)) return
                trySend(
                    ScannedDevice(
                        id = result.device.address,
                        name = name ?: result.device.address,
                        rssi = result.rssi,
                        kind = DeviceKind.FTMS_TREADMILL,
                        suggestedInclineProfile = suggestProfileForDeviceName(name),
                    ),
                )
            }

            override fun onScanFailed(errorCode: Int) {
                close(IOException("Scan failed: $errorCode"))
            }
        }
        // Unfiltered at the radio because some consoles leave the FTMS UUID out of their advertisement.
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, callback)
        awaitClose { runCatching { scanner.stopScan(callback) } }
    }

    fun connect(address: String, profile: InclineScaleProfile) {
        synchronized(lock) {
            if (target == address) {
                decoder.profile = profile
                return
            }
            val previous = connectionJob
            previous?.cancel()
            connectionGeneration++
            target = address
            decoder = FtmsStreamDecoder(profile)
            setState(BleConnectionState.CONNECTING)
            connectionJob = scope.launch {
                previous?.join() // its GATT client is closed before a new one opens
                maintainConnection(address)
            }
        }
    }

    /** Applies to the connected treadmill immediately. */
    fun setInclineProfile(address: String, profile: InclineScaleProfile) = synchronized(lock) {
        if (target == address) decoder.profile = profile
    }

    fun disconnect() = synchronized(lock) {
        if (target != null) {
            target = null
            connectionGeneration++
            connectionJob?.cancel()
            setState(BleConnectionState.DISCONNECTED)
        }
    }

    private fun setState(state: BleConnectionState) {
        if (mutableState.value == state) return
        mutableState.value = state
        listener?.onConnectionState(state)
    }

    private suspend fun maintainConnection(address: String) {
        val job = currentCoroutineContext().job
        var failures = 0
        while (true) {
            val generation = synchronized(lock) {
                if (!job.isActive || target != address) return
                connectionGeneration
            }
            val session = GattSession(generation)
            var streamed = false
            try {
                runConnection(address, session) { streamed = true }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                diagnostics.logError("ftms_connection_ended", e)
                if (e is SecurityException || e is IllegalArgumentException) {
                    // Missing permission or invalid address: retrying cannot help.
                    synchronized(lock) {
                        if (connectionGeneration == generation) {
                            target = null
                            setState(BleConnectionState.ERROR)
                        }
                    }
                    return
                }
            }
            failures = if (streamed) 1 else failures + 1
            synchronized(lock) {
                if (connectionGeneration != generation) return
                connectionGeneration++
                decoder.onDisconnect()
                setState(if (failures >= ERROR_AFTER) BleConnectionState.ERROR else BleConnectionState.RECONNECTING)
            }
            delay(reconnectDelayMs(failures))
        }
    }

    private suspend fun runConnection(address: String, session: GattSession, onStreaming: () -> Unit) {
        val adapter = bluetoothManager?.adapter?.takeIf { it.isEnabled } ?: throw IOException("Bluetooth is off")
        val gatt = adapter.getRemoteDevice(address)
            .connectGatt(context, false, session, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("GATT client unavailable")
        try {
            session.connected.awaitStep("connect", CONNECT_TIMEOUT_MS)

            if (!gatt.discoverServices()) throw IOException("Service discovery rejected")
            session.servicesDiscovered.awaitStep("discover", STEP_TIMEOUT_MS)
            val characteristic = gatt.getService(FTMS_SERVICE)?.getCharacteristic(TREADMILL_DATA)
                ?: throw IOException("Treadmill Data not found")
            val descriptor = characteristic.getDescriptor(CLIENT_CONFIGURATION)
                ?: throw IOException("Notification descriptor not found")

            if (!gatt.setCharacteristicNotification(characteristic, true)) throw IOException("Notifications rejected")
            val write = gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            if (write != BluetoothStatusCodes.SUCCESS) throw IOException("Descriptor write rejected: $write")
            session.descriptorWritten.awaitStep("subscribe", STEP_TIMEOUT_MS)

            synchronized(lock) {
                if (connectionGeneration == session.generation) {
                    session.acceptingNotifications = true
                    setState(BleConnectionState.CONNECTED)
                }
            }
            onStreaming()
            session.disconnected.await()
        } finally {
            synchronized(lock) { session.acceptingNotifications = false }
            runCatching { gatt.disconnect() }
            gatt.close()
        }
    }

    private suspend fun CompletableDeferred<Unit>.awaitStep(step: String, timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) { await() } ?: throw IOException("Timed out: $step")
    }

    /** Belongs to exactly one connection attempt, so late callbacks can only complete their own steps. */
    private inner class GattSession(val generation: Long) : BluetoothGattCallback() {
        val connected = CompletableDeferred<Unit>()
        val servicesDiscovered = CompletableDeferred<Unit>()
        val descriptorWritten = CompletableDeferred<Unit>()
        val disconnected = CompletableDeferred<Unit>()
        var acceptingNotifications = false // guarded by [lock]

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                connected.complete(Unit)
            } else if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                synchronized(lock) { acceptingNotifications = false }
                val error = IOException("GATT disconnected: $status")
                diagnostics.log("ftms_gatt_disconnected", mapOf("status" to status))
                connected.completeExceptionally(error)
                servicesDiscovered.completeExceptionally(error)
                descriptorWritten.completeExceptionally(error)
                disconnected.complete(Unit)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) =
            servicesDiscovered.finish(status)

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) =
            descriptorWritten.finish(status)

        private fun CompletableDeferred<Unit>.finish(status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                complete(Unit)
            } else {
                completeExceptionally(IOException("GATT status $status"))
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (characteristic.uuid != TREADMILL_DATA) return
            val now = SystemClock.elapsedRealtimeNanos()
            synchronized(lock) {
                if (connectionGeneration != generation || !acceptingNotifications) return
                decoder.accept(value, now / 1_000_000L)?.let { listener?.onReading(it, now) }
            }
        }
    }

    internal companion object {
        val FTMS_SERVICE: UUID = UUID.fromString("00001826-0000-1000-8000-00805f9b34fb")
        val TREADMILL_DATA: UUID = UUID.fromString("00002acd-0000-1000-8000-00805f9b34fb")
        val CLIENT_CONFIGURATION: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val CONNECT_TIMEOUT_MS = 20_000L
        const val STEP_TIMEOUT_MS = 10_000L
        const val ERROR_AFTER = 5

        /** 1, 2, 4, 8, 16, then 30 s. Retries continue for as long as the treadmill is wanted. */
        fun reconnectDelayMs(failures: Int): Long =
            (1_000L shl (failures - 1).coerceIn(0, 5)).coerceAtMost(30_000L)
    }
}
