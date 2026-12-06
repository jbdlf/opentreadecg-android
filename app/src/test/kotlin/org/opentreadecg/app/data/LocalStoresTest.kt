package org.opentreadecg.app.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.opentreadecg.app.model.AppSettings
import org.opentreadecg.core.ftms.InclineScaleProfile
import org.opentreadecg.core.workout.HrZoneConfig

class LocalStoresTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun settingsRoundTripAcrossInstances() = runBlocking<Unit> {
        val file = File(folder.root, "settings.preferences_pb")
        suspend fun <T> withStore(block: suspend (SettingsStore) -> T): T {
            val scope = CoroutineScope(Dispatchers.IO + Job())
            return try {
                block(SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { file }))
            } finally {
                scope.coroutineContext.job.cancelAndJoin()
            }
        }
        withStore { assertEquals(AppSettings(), it.settings.first()) }
        val custom = AppSettings(
            h10DeviceId = "00000000",
            h10DeviceName = "Synthetic H10",
            ftmsAddress = "00:00:00:00:00:01",
            ftmsName = "Synthetic treadmill",
            inclineProfiles = mapOf("00:00:00:00:00:01" to InclineScaleProfile.MatrixVision15Pct),
            hrZones = HrZoneConfig(130, 150),
            autoLapEnabled = false,
            autoLapDistanceM = 500.0,
            ecgSafTreeUri = "content://synthetic/ecg",
            ecgSafFolderLabel = "ECG",
            fitSafTreeUri = "content://synthetic/fit",
            fitSafFolderLabel = "FIT",
            autoExportOnFinish = false,
            diagnosticLoggingEnabled = true,
            disclaimerAccepted = true,
        )
        withStore { store ->
            store.update { custom }
            store.setInclineProfile("00:00:00:00:00:02", InclineScaleProfile.Custom(0.5))
        }
        withStore { store ->
            val stored = store.settings.first()
            assertEquals(InclineScaleProfile.Custom(0.5), stored.inclineProfileFor("00:00:00:00:00:02"))
            assertEquals(InclineScaleProfile.Standard, stored.inclineProfileFor("00:00:00:00:00:03"))
            assertEquals(custom.copy(inclineProfiles = stored.inclineProfiles), stored)
            store.update { it.copy(ecgSafTreeUri = null) }
            assertEquals(null, store.settings.first().ecgSafTreeUri)
        }
    }

    @Test
    fun diagnosticsAreOffByDefaultBoundedAndClearable() = runBlocking<Unit> {
        val logger = DiagnosticLogger(folder.root, this, maxFileBytes = 500)
        logger.log("ignored", emptyMap())
        assertTrue(logger.files().isEmpty())
        assertFalse(File(folder.root, "diagnostics").exists())

        logger.enabled = true
        repeat(100) { logger.log("event", mapOf("index" to it)) }
        val files = logger.files()
        assertEquals(3, files.size)
        assertTrue(files.all { it.length() <= 500 && it.parentFile == File(folder.root, "diagnostics") })
        assertTrue(files.first().readLines().last().contains("\"index\":\"99\""))

        logger.clear()
        assertTrue(logger.files().isEmpty())
    }
}
