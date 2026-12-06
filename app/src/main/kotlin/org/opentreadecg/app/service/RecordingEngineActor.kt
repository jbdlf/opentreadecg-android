package org.opentreadecg.app.service

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.opentreadecg.app.ble.polar.EcgBatch
import org.opentreadecg.app.ble.polar.EcgRingBuffer
import org.opentreadecg.app.ble.polar.H10Status
import org.opentreadecg.app.ble.polar.HrPacket
import org.opentreadecg.app.data.DiagnosticSink
import org.opentreadecg.app.data.SessionRepository
import org.opentreadecg.app.data.WorkoutJournalWriter
import org.opentreadecg.app.data.logError
import org.opentreadecg.app.model.AppSettings
import org.opentreadecg.app.model.BleConnectionState
import org.opentreadecg.app.model.LiveRecordingSnapshot
import org.opentreadecg.app.model.RecordingMode
import org.opentreadecg.app.model.RecordingWarnings
import org.opentreadecg.app.model.SessionMarker
import org.opentreadecg.app.model.SessionMetadata
import org.opentreadecg.core.ecg.EcgCsvWriter
import org.opentreadecg.core.ecg.EcgTimestampAnchorer
import org.opentreadecg.core.ftms.FtmsTreadmillReading
import org.opentreadecg.core.workout.HrZoneConfig
import org.opentreadecg.core.workout.SessionClock
import org.opentreadecg.core.workout.WorkoutJournalEvent
import org.opentreadecg.core.workout.WorkoutSessionEngine
import org.opentreadecg.core.workout.WorkoutState

interface RecordingClock {
    fun wallClockMs(): Long
    fun monotonicNs(): Long
}

data class RecordingConfig(
    val mode: RecordingMode,
    val autoLapDistanceM: Double?,
    val hrZones: HrZoneConfig,
) {
    constructor(mode: RecordingMode, settings: AppSettings) : this(
        mode = mode,
        autoLapDistanceM = settings.autoLapDistanceM.takeIf { settings.autoLapEnabled },
        hrZones = settings.hrZones,
    )
}

/** Every command carries the monotonic time at which it happened, not when it is processed. */
sealed interface RecordingCommand {
    val monotonicNs: Long

    class Start(
        val config: RecordingConfig,
        val wallClockMs: Long,
        override val monotonicNs: Long,
        val result: CompletableDeferred<SessionMetadata?>,
    ) : RecordingCommand

    class Ecg(val batch: EcgBatch) : RecordingCommand {
        override val monotonicNs get() = batch.monotonicNs
    }

    class HeartRate(val packet: HrPacket) : RecordingCommand {
        override val monotonicNs get() = packet.monotonicNs
    }

    class Ftms(val reading: FtmsTreadmillReading, override val monotonicNs: Long) : RecordingCommand
    class H10StatusChanged(val status: H10Status, override val monotonicNs: Long) : RecordingCommand
    class FtmsStateChanged(val state: BleConnectionState, override val monotonicNs: Long) : RecordingCommand
    class Tick(override val monotonicNs: Long) : RecordingCommand
    class AddMarker(val text: String, override val monotonicNs: Long) : RecordingCommand
    class Pause(override val monotonicNs: Long) : RecordingCommand
    class Resume(override val monotonicNs: Long) : RecordingCommand
    class ManualLap(override val monotonicNs: Long) : RecordingCommand
    class Warn(val key: String?, override val monotonicNs: Long) : RecordingCommand
    class DismissFinished(override val monotonicNs: Long) : RecordingCommand
    class Finish(
        override val monotonicNs: Long,
        val result: CompletableDeferred<SessionMetadata?>,
    ) : RecordingCommand
}

/**
 * Single writer for everything a recording touches. Commands are processed strictly in order, so once
 * `Finish` has run no late BLE event can reach the files; it can only refresh the live preview.
 *
 * ECG and RR keep being written while a workout is paused, because raw signal that was not captured
 * cannot be recovered. Pausing freezes the timer, distance, elevation, energy and FIT records.
 *
 * Has no Android dependencies. Pass `autoTick = false` to drive [RecordingCommand.Tick] manually.
 */
class RecordingEngineActor(
    private val scope: CoroutineScope,
    private val repository: SessionRepository,
    private val ringBuffer: EcgRingBuffer,
    private val clock: RecordingClock,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val diagnostics: DiagnosticSink = DiagnosticSink.None,
    private val autoTick: Boolean = true,
) {
    private val commands = Channel<RecordingCommand>(Channel.UNLIMITED)
    private val mutableState = MutableStateFlow(LiveRecordingSnapshot())
    val state: StateFlow<LiveRecordingSnapshot> = mutableState.asStateFlow()

    // Everything below is confined to the actor coroutine.
    private var active: ActiveSession? = null
    private var hrZones = HrZoneConfig()
    private var lastHeartRateNs = 0L
    private var lastFtmsNs = 0L

    init {
        scope.launch(io) { for (command in commands) process(command) }
    }

    fun submit(command: RecordingCommand) {
        commands.trySend(command)
    }

    /** Null if a session is already active or storage is unavailable. */
    suspend fun start(config: RecordingConfig): SessionMetadata? {
        val result = CompletableDeferred<SessionMetadata?>()
        submit(RecordingCommand.Start(config, clock.wallClockMs(), clock.monotonicNs(), result))
        return result.await()
    }

    fun pause() = submit(RecordingCommand.Pause(clock.monotonicNs()))
    fun resume() = submit(RecordingCommand.Resume(clock.monotonicNs()))
    fun manualLap() = submit(RecordingCommand.ManualLap(clock.monotonicNs()))
    fun addMarker(text: String) = submit(RecordingCommand.AddMarker(text, clock.monotonicNs()))
    fun warn(key: String?) = submit(RecordingCommand.Warn(key, clock.monotonicNs()))

    /** Returns the snapshot to idle after the UI has shown the finished session. */
    fun dismissFinished() = submit(RecordingCommand.DismissFinished(clock.monotonicNs()))

    /** Completes once artifacts are on disk. Null if nothing was active or finalization must be retried. */
    fun finish(): Deferred<SessionMetadata?> {
        val result = CompletableDeferred<SessionMetadata?>()
        submit(RecordingCommand.Finish(clock.monotonicNs(), result))
        return result
    }

    private suspend fun process(command: RecordingCommand) {
        try {
            when (command) {
                is RecordingCommand.Start -> command.result.complete(onStart(command))
                is RecordingCommand.Ecg -> onEcg(command.batch)
                is RecordingCommand.HeartRate -> onHeartRate(command.packet)
                is RecordingCommand.Ftms -> onFtms(command)
                is RecordingCommand.H10StatusChanged -> onH10Status(command.status)
                is RecordingCommand.FtmsStateChanged -> onFtmsState(command)
                is RecordingCommand.Tick -> onTick(command)
                is RecordingCommand.AddMarker -> onMarker(command)
                is RecordingCommand.Pause -> onPause(command)
                is RecordingCommand.Resume -> onResume(command)
                is RecordingCommand.ManualLap -> onManualLap(command)
                is RecordingCommand.Warn -> mutableState.update { it.copy(warningKey = command.key) }
                is RecordingCommand.DismissFinished -> if (active == null) {
                    mutableState.update { idleSnapshot(it) }
                }
                is RecordingCommand.Finish -> command.result.complete(onFinish(command))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // One failing command must never end the recording.
            diagnostics.logError("recording_command_failed", e)
            mutableState.update { it.copy(warningKey = RecordingWarnings.STORAGE_ERROR) }
        } finally {
            // No-ops after a normal completion; otherwise they release a waiting caller.
            when (command) {
                is RecordingCommand.Start -> command.result.complete(null)
                is RecordingCommand.Finish -> command.result.complete(null)
                else -> Unit
            }
        }
    }

    private suspend fun onStart(command: RecordingCommand.Start): SessionMetadata? {
        if (active != null) return null
        val config = command.config
        val workspace = repository.createSession(config.mode, command.wallClockMs)
        val journalWriter = try {
            WorkoutJournalWriter(workspace.journalFile)
        } catch (e: IOException) {
            repository.abortSession(workspace.metadata.sessionId)
            throw e
        }
        val csvWriter = try {
            if (config.mode.usesH10) EcgCsvWriter(workspace.directory, workspace.filePrefix) else null
        } catch (e: Exception) {
            runCatching { journalWriter.close() }
            repository.abortSession(workspace.metadata.sessionId)
            throw e
        }
        val session = ActiveSession(
            id = workspace.metadata.sessionId,
            mode = config.mode,
            clock = SessionClock(command.wallClockMs, command.monotonicNs / NS_PER_MS),
            engine = WorkoutSessionEngine(config.autoLapDistanceM, config.hrZones),
            journal = journalWriter,
            csv = csvWriter,
        )
        val now = session.epochMs(command.monotonicNs)
        // Require the initial Start event to be durable before reporting a successful start.
        try {
            session.journal.append(WorkoutJournalEvent.Start(now, config.autoLapDistanceM, config.hrZones))
        } catch (e: IOException) {
            runCatching { session.journal.close() }
            runCatching { session.csv?.close() }
            repository.abortSession(session.id)
            throw e
        }
        session.engine.start(now)
        active = session
        hrZones = config.hrZones
        ringBuffer.clear()
        mutableState.update {
            idleSnapshot(it).copy(
                mode = config.mode,
                workoutState = WorkoutState.RECORDING,
                activeSessionId = session.id,
                warningKey = null,
            )
        }
        if (autoTick) session.ticker = scope.launch { runTicker(session.clock) }
        return workspace.metadata
    }

    /** Fires just after each session-clock second so scheduling drift never skips a 1 Hz FIT record. */
    private suspend fun runTicker(sessionClock: SessionClock) {
        while (true) {
            val epochMs = sessionClock.nowEpochMs(clock.monotonicNs() / NS_PER_MS)
            delay(1_000 - epochMs % 1_000 + 5)
            submit(RecordingCommand.Tick(clock.monotonicNs()))
        }
    }

    private suspend fun onEcg(batch: EcgBatch) {
        val session = active
        if (session == null) {
            ringBuffer.appendMicrovolts(batch.microvolts)
            return
        }
        val csv = session.csv
        if (csv == null || session.ecgStopped) {
            ringBuffer.appendMicrovolts(batch.microvolts)
            return
        }
        val stamps = try {
            session.anchorer.anchorBatch(
                batch.sensorNs,
                session.clock.nowEpochNs(batch.monotonicNs),
                batch.monotonicNs,
            )
        } catch (e: IllegalArgumentException) {
            diagnostics.logError("ecg_batch_rejected", e)
            return
        }
        if (session.anchorer.lastGapNs > ECG_VISUAL_BREAK_GAP_NS) {
            ringBuffer.clear()
        }
        ringBuffer.appendMicrovolts(batch.microvolts)
        if (session.ecgSampleCount == 0L) {
            val preHr = session.pendingPreEcgHr
            session.pendingPreEcgHr = null
            if (preHr != null && batch.monotonicNs - preHr.monotonicNs in 0L..PRE_ECG_HR_WINDOW_NS) {
                csv.onHeartRate(
                    bpm = preHr.bpm,
                    rrs = preHr.rrs,
                    rrsMs = preHr.rrsMs,
                    arrivalUnixNs = session.clock.nowEpochNs(preHr.monotonicNs),
                )
            }
        }
        try {
            for (i in stamps.indices) {
                csv.writeSample(stamps[i], batch.microvolts[i])
                session.ecgSampleCount++
            }
        } catch (e: IOException) {
            stopEcg(session, RecordingWarnings.ECG_STORAGE_ERROR, e)
        } catch (e: IllegalArgumentException) {
            // The writer's 14 h / 7 M sample session bound. The workout itself goes on.
            stopEcg(session, RecordingWarnings.ECG_LIMIT_REACHED, e)
        }
        checkpointCsv(session, csv)
    }

    private fun stopEcg(session: ActiveSession, warning: String, error: Exception) {
        session.ecgStopped = true
        diagnostics.logError(warning, error)
        mutableState.update { it.copy(warningKey = warning) }
    }

    private suspend fun checkpointCsv(session: ActiveSession, csv: EcgCsvWriter) {
        val file = csv.currentPartFile() ?: return
        val offset = csv.lastSyncedByteOffset()
        if (file == session.checkpointFile && offset == session.checkpointOffset) return
        repository.checkpointCsv(session.id, file.name, offset)
        session.checkpointFile = file
        session.checkpointOffset = offset
    }

    private fun onHeartRate(packet: HrPacket) {
        val session = active
        if (session != null && !session.mode.usesH10) return
        val rrMs = if (packet.rrs.isEmpty()) {
            packet.rrsMs.filter { it > 0 }.map(Int::toDouble)
        } else {
            packet.rrs.filter { it > 0 }.map { it * 1000.0 / 1024.0 }
        }
        val bpm = packet.bpm.takeIf { it in VALID_BPM }
        if (bpm != null) lastHeartRateNs = packet.monotonicNs
        mutableState.update {
            it.copy(
                heartRateBpm = bpm ?: it.heartRateBpm,
                hrZone = bpm?.let(hrZones::zone) ?: it.hrZone,
                latestRrMs = rrMs.lastOrNull() ?: it.latestRrMs,
                rrCount = if (session != null) it.rrCount + rrMs.size else it.rrCount,
            )
        }
        if (session == null) return
        if (bpm != null) {
            val now = session.epochMs(packet.monotonicNs)
            journal(session, WorkoutJournalEvent.PolarHr(now, bpm))
            session.engine.onPolarHeartRate(bpm, now)
        }
        if (!session.ecgStopped) {
            if (session.ecgSampleCount == 0L) {
                // Keep only the freshest HR packet until the first ECG batch arrives so startup delay
                // never piles multiple pre-ECG RR intervals onto the opening CSV rows.
                session.pendingPreEcgHr = packet
            } else {
                session.csv?.onHeartRate(
                    bpm = packet.bpm,
                    rrs = packet.rrs,
                    rrsMs = packet.rrsMs,
                    arrivalUnixNs = session.clock.nowEpochNs(packet.monotonicNs),
                )
            }
        }
    }

    private fun onFtms(command: RecordingCommand.Ftms) {
        val session = active
        if (session != null && !session.mode.usesTreadmill) return
        val reading = command.reading
        if (session != null && session.engine.state == WorkoutState.RECORDING) {
            val now = session.epochMs(command.monotonicNs)
            journal(session, WorkoutJournalEvent.Ftms(now, reading))
            session.engine.onFtmsReading(reading, now)
        }
        mutableState.update {
            it.copy(
                speedKmh = reading.speedKmh ?: it.speedKmh,
                paceSecPerKm = (reading.speedKmh ?: it.speedKmh)?.takeIf { v -> v > 0 }?.let { v -> 3600 / v },
                inclinePct = reading.inclinePct ?: it.inclinePct,
                treadmillGripHrBpm = reading.treadmillGripHrBpm,
            )
        }
        lastFtmsNs = command.monotonicNs
        session?.let { publishProgress(it, command.monotonicNs) }
    }

    private fun onH10Status(status: H10Status) {
        mutableState.update {
            it.copy(
                h10State = status.state,
                h10BatteryPct = status.batteryPct,
                h10ContactStatus = status.contactStatus,
                h10ContactSupported = status.contactSupported,
                h10SignalFresh = status.signalFresh,
            )
        }
        if (active == null && status.state != BleConnectionState.CONNECTED) clearHeartRate()
    }

    private fun onFtmsState(command: RecordingCommand.FtmsStateChanged) {
        val wasConnected = mutableState.value.ftmsState == BleConnectionState.CONNECTED
        mutableState.update { it.copy(ftmsState = command.state) }
        if (!wasConnected || command.state == BleConnectionState.CONNECTED) return
        clearTreadmill()
        val session = active?.takeIf { it.mode.usesTreadmill } ?: return
        journal(session, WorkoutJournalEvent.Disconnected(session.epochMs(command.monotonicNs)))
        session.engine.onFtmsDisconnected()
    }

    private fun onTick(command: RecordingCommand.Tick) {
        val session = active ?: return
        val now = session.epochMs(command.monotonicNs)
        // A tick that yields no sample does not change the engine, so replay does not need it.
        if (session.engine.tick(now) != null) journal(session, WorkoutJournalEvent.Tick(now))
        if (command.monotonicNs - lastHeartRateNs > HEART_RATE_STALE_NS) clearHeartRate()
        if (command.monotonicNs - lastFtmsNs > session.engine.ftmsStaleMs * NS_PER_MS) clearTreadmill()
        publishProgress(session, command.monotonicNs)
    }

    private fun onMarker(command: RecordingCommand.AddMarker) {
        val session = active ?: return
        val text = sanitizeMarker(command.text) ?: return
        // Preserve the user's true tap time directly from SessionClock regardless of sensor enqueue ordering.
        val tapEpochMs = session.clock.nowEpochMs(command.monotonicNs / NS_PER_MS)
        journal(session, WorkoutJournalEvent.Marker(tapEpochMs, text))
        session.engine.addMarker(text, tapEpochMs)
        if (!session.ecgStopped) session.csv?.addMarker(session.clock.nowEpochNs(command.monotonicNs), text)
        mutableState.update {
            it.copy(recentMarkers = (it.recentMarkers + SessionMarker(tapEpochMs, text)).takeLast(RECENT_MARKERS))
        }
    }

    private fun onPause(command: RecordingCommand.Pause) {
        val session = active?.takeIf { it.engine.state == WorkoutState.RECORDING } ?: return
        val now = session.epochMs(command.monotonicNs)
        journal(session, WorkoutJournalEvent.Pause(now))
        session.engine.pause(now)
        publishProgress(session, command.monotonicNs)
    }

    private fun onResume(command: RecordingCommand.Resume) {
        val session = active?.takeIf { it.engine.state == WorkoutState.PAUSED } ?: return
        val now = session.epochMs(command.monotonicNs)
        journal(session, WorkoutJournalEvent.Resume(now))
        session.engine.resume(now)
        publishProgress(session, command.monotonicNs)
    }

    private fun onManualLap(command: RecordingCommand.ManualLap) {
        val session = active?.takeIf { it.engine.state == WorkoutState.RECORDING } ?: return
        val now = session.epochMs(command.monotonicNs)
        journal(session, WorkoutJournalEvent.ManualLap(now))
        session.engine.triggerManualLap(now)
        publishProgress(session, command.monotonicNs)
    }

    private suspend fun onFinish(command: RecordingCommand.Finish): SessionMetadata? {
        val session = active ?: return null
        active = null
        session.ticker?.cancel()
        val now = session.epochMs(command.monotonicNs)
        journal(session, WorkoutJournalEvent.Finish(now))
        runCatching { session.journal.close() }
        publishProgress(session, command.monotonicNs)
        val workout = session.engine.finish(now)
        mutableState.update { it.copy(workoutState = WorkoutState.FINISHED) }
        val finished = try {
            val ecg = session.csv?.close()
            repository.finalizeSession(
                sessionId = session.id,
                workout = workout,
                ecg = ecg.takeUnless { session.csv?.hasFailed == true },
                trailingRrMs = ecg?.trailingRrMs.orEmpty(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            diagnostics.logError("finalize_failed", e)
            mutableState.update { it.copy(warningKey = RecordingWarnings.FINALIZE_FAILED) }
            null
        }
        mutableState.update {
            it.copy(
                activeSessionId = null,
                lastFinishedSession = finished,
                currentLapNumber = workout.laps.size,
                ecgSampleCount = finished?.sampleCount ?: it.ecgSampleCount,
            )
        }
        return finished
    }

    /** Journal trouble is reported; sustained storage failure stops retrying so queues stay bounded. */
    private fun journal(session: ActiveSession, event: WorkoutJournalEvent) {
        if (session.journal.hasFailed) return
        try {
            session.journal.append(event)
        } catch (e: IOException) {
            diagnostics.logError("journal_write_failed", e)
            mutableState.update { it.copy(warningKey = RecordingWarnings.STORAGE_ERROR) }
        }
    }

    private fun publishProgress(session: ActiveSession, monotonicNs: Long) {
        val engine = session.engine
        val now = session.epochMs(monotonicNs)
        mutableState.update {
            it.copy(
                workoutState = engine.state,
                timerMs = engine.timerMs(now),
                elapsedMs = now - session.clock.startUtcMs,
                distanceM = engine.distanceM,
                totalAscentM = engine.totalAscentM,
                totalDescentM = engine.totalDescentM,
                caloriesKcal = engine.caloriesKcal,
                currentLapNumber = engine.currentLapNumber(),
                currentLapDistanceM = engine.currentLapDistanceM(),
                ecgSampleCount = session.ecgSampleCount,
            )
        }
    }

    private fun clearHeartRate() = mutableState.update { it.copy(heartRateBpm = null, hrZone = null, latestRrMs = null) }

    private fun clearTreadmill() = mutableState.update {
        it.copy(speedKmh = null, paceSecPerKm = null, inclinePct = null, treadmillGripHrBpm = null)
    }

    /** Resets workout values and keeps the live sensor preview. */
    private fun idleSnapshot(current: LiveRecordingSnapshot) = LiveRecordingSnapshot(
        speedKmh = current.speedKmh,
        paceSecPerKm = current.paceSecPerKm,
        inclinePct = current.inclinePct,
        treadmillGripHrBpm = current.treadmillGripHrBpm,
        heartRateBpm = current.heartRateBpm,
        hrZone = current.heartRateBpm?.let(hrZones::zone),
        latestRrMs = current.latestRrMs,
        h10State = current.h10State,
        h10BatteryPct = current.h10BatteryPct,
        h10ContactStatus = current.h10ContactStatus,
        h10ContactSupported = current.h10ContactSupported,
        h10SignalFresh = current.h10SignalFresh,
        ftmsState = current.ftmsState,
        warningKey = current.warningKey,
    )

    private class ActiveSession(
        val id: String,
        val mode: RecordingMode,
        val clock: SessionClock,
        val engine: WorkoutSessionEngine,
        val journal: WorkoutJournalWriter,
        val csv: EcgCsvWriter?,
    ) {
        val anchorer = EcgTimestampAnchorer()
        var ticker: Job? = null
        var ecgStopped = false
        var ecgSampleCount = 0L
        var pendingPreEcgHr: HrPacket? = null
        var checkpointFile: File? = null
        var checkpointOffset = 0L
        private var lastEpochMs = clock.startUtcMs

        /** Commands from different threads can be enqueued slightly out of order; time never goes back. */
        fun epochMs(monotonicNs: Long): Long =
            maxOf(lastEpochMs, clock.nowEpochMs(monotonicNs / NS_PER_MS)).also { lastEpochMs = it }
    }

    companion object {
        private const val NS_PER_MS = 1_000_000L
        private const val HEART_RATE_STALE_NS = 10_000_000_000L
        private const val ECG_VISUAL_BREAK_GAP_NS = 1_000_000_000L
        private const val PRE_ECG_HR_WINDOW_NS = 1_200_000_000L
        private const val RECENT_MARKERS = 5
        private const val MAX_MARKER_CHARS = 200
        private val VALID_BPM = 30..240

        /** Keeps a marker on one bounded CSV row. */
        internal fun sanitizeMarker(text: String): String? = text
            .map { if (it.isISOControl()) ' ' else it }.joinToString("")
            .trim().take(MAX_MARKER_CHARS)
            .let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
            .takeIf { it.isNotEmpty() }
    }
}
