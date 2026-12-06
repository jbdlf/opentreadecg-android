package org.opentreadecg.app.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.opentreadecg.app.ble.ftms.FtmsBleController
import org.opentreadecg.app.ble.ftms.FtmsListener
import org.opentreadecg.app.ble.polar.EcgBatch
import org.opentreadecg.app.ble.polar.H10Listener
import org.opentreadecg.app.ble.polar.HrPacket
import org.opentreadecg.app.ble.polar.PolarH10Controller
import org.opentreadecg.app.model.BleConnectionState
import org.opentreadecg.core.ftms.FtmsTreadmillReading

/**
 * Feeds sensor events into the actor for the life of the process, so the setup screen can preview
 * live signals before recording. Data goes through listeners, which unlike flows never drop events.
 */
class SensorEventBridge(
    private val polar: PolarH10Controller,
    private val ftms: FtmsBleController,
    private val actor: RecordingEngineActor,
    private val clock: RecordingClock,
) {
    fun attach(scope: CoroutineScope) {
        polar.listener = object : H10Listener {
            override fun onEcgBatch(batch: EcgBatch) = actor.submit(RecordingCommand.Ecg(batch))
            override fun onHeartRate(packet: HrPacket) = actor.submit(RecordingCommand.HeartRate(packet))
        }
        ftms.listener = object : FtmsListener {
            override fun onReading(reading: FtmsTreadmillReading, monotonicNs: Long) =
                actor.submit(RecordingCommand.Ftms(reading, monotonicNs))

            override fun onConnectionState(state: BleConnectionState) =
                actor.submit(RecordingCommand.FtmsStateChanged(state, clock.monotonicNs()))
        }
        scope.launch {
            polar.status.collect { actor.submit(RecordingCommand.H10StatusChanged(it, clock.monotonicNs())) }
        }
    }
}
