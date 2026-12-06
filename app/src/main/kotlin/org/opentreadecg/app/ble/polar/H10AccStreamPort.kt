package org.opentreadecg.app.ble.polar

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

class H10AccBatch(val sensorNs: LongArray, val xMg: IntArray, val yMg: IntArray, val zMg: IntArray)

/** Extension point for accelerometer-derived cadence and posture in v2. */
interface H10AccStreamPort {
    val isEnabled: Boolean
    fun accBatches(deviceId: String): Flow<H10AccBatch>
}

object DisabledH10AccStream : H10AccStreamPort {
    override val isEnabled = false
    override fun accBatches(deviceId: String): Flow<H10AccBatch> = emptyFlow()
}
