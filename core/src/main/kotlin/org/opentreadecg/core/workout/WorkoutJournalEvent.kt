@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package org.opentreadecg.core.workout

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.opentreadecg.core.ftms.FtmsTreadmillReading

@Serializable
sealed class WorkoutJournalEvent {
    abstract val nowEpochMs: Long

    @Serializable
    @SerialName("start")
    data class Start(
        override val nowEpochMs: Long,
        @EncodeDefault(EncodeDefault.Mode.ALWAYS) val autoLapDistanceM: Double? = 1000.0,
        @EncodeDefault(EncodeDefault.Mode.ALWAYS) val hrZones: HrZoneConfig = HrZoneConfig(),
        @EncodeDefault(EncodeDefault.Mode.ALWAYS) val schemaVersion: Int = 1,
    ) : WorkoutJournalEvent()

    @Serializable
    @SerialName("ftms")
    data class Ftms(override val nowEpochMs: Long, val reading: FtmsTreadmillReading) : WorkoutJournalEvent()

    @Serializable
    @SerialName("disconnected")
    data class Disconnected(override val nowEpochMs: Long) : WorkoutJournalEvent()

    @Serializable
    @SerialName("polar_hr")
    data class PolarHr(override val nowEpochMs: Long, val bpm: Int) : WorkoutJournalEvent()

    @Serializable
    @SerialName("tick")
    data class Tick(override val nowEpochMs: Long) : WorkoutJournalEvent()

    @Serializable
    @SerialName("pause")
    data class Pause(override val nowEpochMs: Long) : WorkoutJournalEvent()

    @Serializable
    @SerialName("resume")
    data class Resume(override val nowEpochMs: Long) : WorkoutJournalEvent()

    @Serializable
    @SerialName("manual_lap")
    data class ManualLap(override val nowEpochMs: Long) : WorkoutJournalEvent()

    @Serializable
    @SerialName("marker")
    data class Marker(override val nowEpochMs: Long, val text: String) : WorkoutJournalEvent()

    @Serializable
    @SerialName("finish")
    data class Finish(override val nowEpochMs: Long) : WorkoutJournalEvent()
}

/** An interrupted journal ends at its last durable input, excluding downtime after the crash. */
fun replayWorkout(events: Sequence<WorkoutJournalEvent>): WorkoutResult {
    val iterator = events.iterator()
    require(iterator.hasNext()) { "Empty workout journal" }
    val start = iterator.next() as? WorkoutJournalEvent.Start ?: error("Missing workout start")
    val engine = WorkoutSessionEngine(start.autoLapDistanceM, start.hrZones)
    engine.start(start.nowEpochMs)
    var lastMs = start.nowEpochMs
    for (event in iterator) {
        lastMs = event.nowEpochMs
        when (event) {
            is WorkoutJournalEvent.Start -> Unit // ignore duplicate start safely
            is WorkoutJournalEvent.Ftms -> engine.onFtmsReading(event.reading, lastMs)
            is WorkoutJournalEvent.Disconnected -> engine.onFtmsDisconnected()
            is WorkoutJournalEvent.PolarHr -> engine.onPolarHeartRate(event.bpm, lastMs)
            is WorkoutJournalEvent.Tick -> engine.tick(lastMs)
            is WorkoutJournalEvent.Pause -> engine.pause(lastMs)
            is WorkoutJournalEvent.Resume -> engine.resume(lastMs)
            is WorkoutJournalEvent.ManualLap -> engine.triggerManualLap(lastMs)
            is WorkoutJournalEvent.Marker -> engine.addMarker(event.text, lastMs)
            is WorkoutJournalEvent.Finish -> return engine.finish(lastMs)
        }
    }
    return engine.finish(lastMs)
}
