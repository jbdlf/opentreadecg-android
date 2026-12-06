package org.opentreadecg.core

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.opentreadecg.core.export.*

class ExportTest {
    private val digest = sha256Hex("abc".byteInputStream())
    private val local = ArtifactExportRecord(ExportTargetType.ECG_CSV, "trace-1.csv", digest)
    private val machine = ExportStateMachine

    @Test fun verifiesBothHashAndNameBeforeSuccess() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", digest)
        assertEquals(ExportStatus.LOCAL_ONLY, local.status)
        val writing = machine.documentCreated(machine.begin(local, "tree-A"), "document-A")
        val wrongHash = machine.verify(writing, "trace-1.csv", "f".repeat(64))
        assertEquals(ExportStatus.FAILED, wrongHash.status)
        assertEquals("sha256_mismatch", wrongHash.lastError)
        val nameBad = machine.verify(writing, "trace-1 (1).csv", digest)
        assertEquals("name_mismatch", nameBad.lastError)
        assertNull(nameBad.exportedDocumentUri)
        val retry = machine.begin(wrongHash, "tree-A")
        assertEquals("document-A", retry.exportedDocumentUri)
        assertEquals(2, retry.attempts)
        assertEquals(retry, machine.begin(retry, "tree-A"))
        val done = machine.verify(retry, "trace-1.csv", digest.uppercase())
        assertEquals(ExportStatus.EXPORTED, done.status)
        assertEquals(done, machine.begin(done, "tree-A"))
        val forced = machine.begin(done, "tree-A", forceReexport = true)
        assertEquals(ExportStatus.EXPORTING, forced.status)
        assertNull(forced.exportedDocumentUri)
        assertEquals(done, machine.recover(done))
        assertNull(machine.begin(done, "tree-B").exportedDocumentUri)
    }

    @Test fun interruptedExportPreservesDestinationAndRetriesIdempotently() {
        val fit = ArtifactExportRecord(ExportTargetType.WORKOUT_FIT, "workout.fit", digest)
        val writing = machine.documentCreated(machine.begin(fit, "tree-F"), "document-F")
        val restored = Json.decodeFromString<ArtifactExportRecord>(Json.encodeToString(writing))
        val failed = machine.recover(restored)
        assertEquals(ExportStatus.FAILED, failed.status)
        assertEquals("document-F", failed.exportedDocumentUri)
        assertEquals("tree-F", failed.destinationTreeUri)
        assertEquals(failed, machine.recover(failed))
        assertThrows(IllegalStateException::class.java) { machine.documentCreated(failed, "another") }
        assertEquals(ExportStatus.LOCAL_ONLY, local.status)
    }
}
