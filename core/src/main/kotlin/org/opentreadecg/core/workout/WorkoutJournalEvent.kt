package org.opentreadecg.core.workout

import kotlinx.serialization.Serializable
import org.opentreadecg.core.ftms.FtmsTreadmillReading

@Serializable
sealed class WorkoutJournalEvent {
    abstract val nowEpochMs: Long
    @Serializable data class Start(override val nowEpochMs: Long, val autoLapDistanceM: Double? = 1000.0,
        val hrZones: HrZoneConfig = HrZoneConfig()) : WorkoutJournalEvent()
    @Serializable data class Ftms(override val nowEpochMs: Long, val reading: FtmsTreadmillReading) : WorkoutJournalEvent()
    @Serializable data class Disconnected(override val nowEpochMs: Long) : WorkoutJournalEvent()
    @Serializable data class PolarHr(override val nowEpochMs: Long, val bpm: Int) : WorkoutJournalEvent()
    @Serializable data class Tick(override val nowEpochMs: Long) : WorkoutJournalEvent()
    @Serializable data class Pause(override val nowEpochMs: Long) : WorkoutJournalEvent()
    @Serializable data class Resume(override val nowEpochMs: Long) : WorkoutJournalEvent()
    @Serializable data class ManualLap(override val nowEpochMs: Long) : WorkoutJournalEvent()
    @Serializable data class Marker(override val nowEpochMs: Long, val text: String) : WorkoutJournalEvent()
    @Serializable data class Finish(override val nowEpochMs: Long) : WorkoutJournalEvent()
}

/** An interrupted journal ends at its last durable input, excluding downtime after the crash. */
fun replayWorkout(events: Sequence<WorkoutJournalEvent>): WorkoutResult {
    val iterator = events.iterator()
    require(iterator.hasNext())
    val start = iterator.next() as? WorkoutJournalEvent.Start ?: error("Missing workout start")
    val engine = WorkoutSessionEngine(start.autoLapDistanceM, start.hrZones)
    engine.start(start.nowEpochMs)
    var lastMs = start.nowEpochMs
    for (event in iterator) {
        lastMs = event.nowEpochMs
        when (event) {
            is WorkoutJournalEvent.Start -> error("Duplicate workout start")
            is WorkoutJournalEvent.Ftms -> engine.onFtmsReading(event.reading, lastMs)
            is WorkoutJournalEvent.Disconnected -> engine.onFtmsDisconnected()
            is WorkoutJournalEvent.PolarHr -> engine.onPolarHeartRate(event.bpm, lastMs)
            is WorkoutJournalEvent.Tick -> engine.tick(lastMs)
            is WorkoutJournalEvent.Pause -> engine.pause(lastMs)
            is WorkoutJournalEvent.Resume -> engine.resume(lastMs)
            is WorkoutJournalEvent.ManualLap -> engine.triggerManualLap(lastMs)
            is WorkoutJournalEvent.Marker -> engine.addMarker(event.text, lastMs)
            is WorkoutJournalEvent.Finish -> {
                require(!iterator.hasNext())
                return engine.finish(lastMs)
            }
        }
    }
    return engine.finish(lastMs)
}
