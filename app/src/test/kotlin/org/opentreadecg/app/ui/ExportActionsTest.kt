package org.opentreadecg.app.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opentreadecg.app.model.AppSettings
import org.opentreadecg.core.export.ExportTargetType

class ExportActionsTest {
    @Test
    fun concurrentFolderSwitchAndClearDoesNotRevokeSharedGrant() = runBlocking<Unit> {
        var settings = AppSettings(ecgSafTreeUri = "content://tree/A", ecgSafFolderLabel = "Folder A")
        val activeGrants = mutableSetOf("content://tree/A")
        val labelGate = CompletableDeferred<Unit>()
        val labelStarted = CompletableDeferred<Unit>()
        val coordinator = FolderGrantCoordinator(
            mutex = Mutex(),
            readSettings = { settings },
            updateSettings = { transform -> settings = transform(settings) },
            persistGrant = { uri -> activeGrants += uri },
            releaseGrant = { uri -> activeGrants -= uri },
        )

        // Pick folder A for FIT while its label lookup is still suspended, then clear ECG concurrently.
        val fitPick = async(Dispatchers.Default) {
            coordinator.setFolder(ExportTargetType.WORKOUT_FIT, "content://tree/A") {
                labelStarted.complete(Unit)
                labelGate.await()
                "Folder A"
            }
        }
        labelStarted.await()
        val ecgClear = async(Dispatchers.Default) {
            coordinator.setFolder(ExportTargetType.ECG_CSV, null)
        }
        labelGate.complete(Unit)
        fitPick.await()
        ecgClear.await()

        assertEquals(null, settings.ecgSafTreeUri)
        assertEquals("content://tree/A", settings.fitSafTreeUri)
        assertTrue("FIT still uses folder A, so its grant must remain active", "content://tree/A" in activeGrants)
    }
}
