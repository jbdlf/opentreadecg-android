package org.opentreadecg.app.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.opentreadecg.app.model.AppSettings
import org.opentreadecg.app.model.RecordingMode
import org.opentreadecg.core.export.ExportStatus
import org.opentreadecg.core.workout.WorkoutJournalEvent

class SafExporterTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class Document(val tree: String, var name: String, var bytes: ByteArray = ByteArray(0))

    private class FakeGateway : SafDocumentGateway {
        val documents = LinkedHashMap<String, Document>()
        var created = 0
        var revoked = false
        var inconclusiveFind = false
        var inconclusiveLookup = false
        var renameOnCreate: String? = null
        var corruptWrites = false
        var failWrites = false
        var onWrite: () -> Unit = {}

        override fun lookupDocument(documentUri: String): SafLookupResult {
            if (inconclusiveLookup) return SafLookupResult.Inconclusive("provider_busy")
            val doc = documents[documentUri] ?: return SafLookupResult.NotFound
            return SafLookupResult.Found(doc.name)
        }

        @Synchronized
        override fun findByName(treeUri: String, fileName: String): SafFindResult {
            if (revoked) throw SecurityException()
            val match = documents.entries.find { it.value.tree == treeUri && it.value.name == fileName }?.key
            if (match != null) return SafFindResult.Found(match)
            if (inconclusiveFind) return SafFindResult.Inconclusive("provider_loading")
            return SafFindResult.NotFoundComplete
        }

        @Synchronized
        override fun create(treeUri: String, mimeType: String, fileName: String): String {
            val uri = "doc${created++}:$mimeType"
            documents[uri] = Document(treeUri, renameOnCreate ?: fileName)
            return uri
        }

        override fun openForOverwrite(documentUri: String): OutputStream {
            onWrite()
            if (failWrites) throw IOException()
            val document = documents[documentUri] ?: throw FileNotFoundException()
            return object : ByteArrayOutputStream() {
                override fun close() {
                    document.bytes = if (corruptWrites) byteArrayOf(1) else toByteArray()
                }
            }
        }

        override fun openForRead(documentUri: String): InputStream =
            documents[documentUri]?.bytes?.inputStream() ?: throw FileNotFoundException()

        override fun delete(documentUri: String) {
            documents -= documentUri
        }
    }

    private val gateway = FakeGateway()
    private lateinit var repository: SessionRepository
    private lateinit var exporter: SafExporter
    private lateinit var id: String
    private lateinit var csvName: String
    private lateinit var fitName: String

    @Before
    fun setUp() = runBlocking {
        val workspace = SessionRepository(folder.root).createSession(RecordingMode.H10_AND_TREADMILL, 1_773_568_800_000L)
        id = workspace.metadata.sessionId
        csvName = "${workspace.filePrefix}-1.csv"
        fitName = "${workspace.filePrefix}.fit"
        File(workspace.directory, csvName)
            .writeText("UNIX Timestamp,ECG,HR,RR,Marker\n1773568800000000000,0.1000,,,\n")
        WorkoutJournalWriter(workspace.journalFile).use {
            it.append(WorkoutJournalEvent.Start(1_773_568_800_000L))
            it.append(WorkoutJournalEvent.Tick(1_773_568_801_000L))
        }
        repository = SessionRepository(folder.root)
        repository.recoverInterruptedSessions()
        exporter = SafExporter(repository, gateway)
    }

    private fun local(name: String) = File(folder.root, "artifacts/$id/$name").readBytes()

    @Test
    fun eachTypeGoesToItsOwnFolderAndRepeatingIsANoOp() = runBlocking<Unit> {
        val settings = AppSettings(ecgSafTreeUri = "ecg", fitSafTreeUri = "fit")
        val first = exporter.exportSession(id, settings)
        assertEquals(listOf(ExportStatus.EXPORTED, ExportStatus.EXPORTED), first.map { it.status })
        assertEquals(listOf("ecg" to csvName, "fit" to fitName), gateway.documents.values.map { it.tree to it.name })
        assertEquals(listOf("doc0:text/csv", "doc1:application/octet-stream"), gateway.documents.keys.toList())
        assertArrayEquals(local(csvName), gateway.documents.getValue("doc0:text/csv").bytes)

        assertEquals(first, exporter.exportSession(id, settings))
        assertEquals(2, gateway.created)
    }

    @Test
    fun unconfiguredFolderIsSkipped() = runBlocking<Unit> {
        assertEquals(1, exporter.exportSession(id, AppSettings(fitSafTreeUri = "fit")).size)
        assertEquals(ExportStatus.LOCAL_ONLY, repository.session(id)!!.artifacts.first().export.status)
    }

    @Test
    fun documentUriIsPersistedBeforeWritingAndReusedOnRetry() = runBlocking<Unit> {
        var persisted: String? = null
        gateway.onWrite = {
            persisted = runBlocking { SessionRepository(folder.root).session(id) }!!
                .artifacts.single { it.fileName == csvName }.export.exportedDocumentUri
        }
        gateway.failWrites = true
        val failed = exporter.exportArtifact(id, csvName, "ecg")!!
        assertEquals(ExportStatus.FAILED, failed.status)
        assertEquals("io_error", failed.lastError)
        assertEquals("doc0:text/csv", persisted)

        gateway.failWrites = false
        assertEquals(ExportStatus.EXPORTED, exporter.exportArtifact(id, csvName, "ecg")!!.status)
        assertEquals(1, gateway.created)
    }

    @Test
    fun existingDocumentWithTheExactNameIsOverwritten() = runBlocking<Unit> {
        gateway.documents["existing"] = Document("ecg", csvName, byteArrayOf(9))
        val record = exporter.exportArtifact(id, csvName, "ecg")!!
        assertEquals("existing", record.exportedDocumentUri)
        assertEquals(0, gateway.created)
        assertArrayEquals(local(csvName), gateway.documents.getValue("existing").bytes)
    }

    @Test
    fun corruptedContentAndWrongNameAreNotReportedAsExported() = runBlocking<Unit> {
        gateway.corruptWrites = true
        assertEquals("sha256_mismatch", exporter.exportArtifact(id, csvName, "ecg")!!.lastError)

        gateway.renameOnCreate = "$fitName.bin"
        val renamed = exporter.exportArtifact(id, fitName, "fit")!!
        assertEquals(ExportStatus.FAILED, renamed.status)
        assertEquals("name_mismatch", renamed.lastError)
        assertTrue("Misnamed document is cleaned up", gateway.documents.values.none { it.tree == "fit" })
    }

    @Test
    fun forceReexportRestoresADeletedFile() = runBlocking<Unit> {
        exporter.exportArtifact(id, csvName, "ecg")
        gateway.documents.clear()
        exporter.exportArtifact(id, csvName, "ecg")
        assertTrue(gateway.documents.isEmpty())
        assertEquals(ExportStatus.EXPORTED, exporter.exportArtifact(id, csvName, "ecg", forceReexport = true)!!.status)
        assertEquals(1, gateway.documents.size)
    }

    @Test
    fun revokedFolderFailsCleanlyAndKeepsTheLocalFile() = runBlocking<Unit> {
        gateway.revoked = true
        assertEquals("permission_revoked", exporter.exportArtifact(id, csvName, "ecg")!!.lastError)
        assertTrue(local(csvName).isNotEmpty())
        assertNull(exporter.exportArtifact(id, "unknown.csv", "ecg"))
    }

    @Test
    fun inconclusivePartialListingDoesNotCreateDuplicate() = runBlocking<Unit> {
        gateway.inconclusiveFind = true
        val first = exporter.exportArtifact(id, csvName, "ecg")!!
        assertEquals(ExportStatus.FAILED, first.status)
        assertEquals("provider_inconclusive", first.lastError)
        assertEquals(0, gateway.created)

        // Complete listing now reveals the existing file created before crash: reuse it without creating a copy.
        gateway.inconclusiveFind = false
        gateway.documents["existing-pre-crash"] = Document("ecg", csvName)
        val second = exporter.exportArtifact(id, csvName, "ecg")!!
        assertEquals(ExportStatus.EXPORTED, second.status)
        assertEquals("existing-pre-crash", second.exportedDocumentUri)
        assertEquals(0, gateway.created)
    }

    @Test
    fun concurrentRequestsCreateOneDocument() = runBlocking<Unit> {
        val results = List(20) { async(Dispatchers.Default) { exporter.exportArtifact(id, csvName, "ecg") } }.awaitAll()
        assertTrue(results.all { it!!.status == ExportStatus.EXPORTED })
        assertEquals(1, gateway.created)
    }
}
