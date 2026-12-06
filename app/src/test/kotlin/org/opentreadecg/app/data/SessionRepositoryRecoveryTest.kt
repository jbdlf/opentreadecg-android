package org.opentreadecg.app.data

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.opentreadecg.app.model.RecordingMode
import org.opentreadecg.core.ecg.EcgCsvValidator
import org.opentreadecg.core.ecg.EcgCsvWriter
import org.opentreadecg.core.export.ExportStateMachine
import org.opentreadecg.core.export.ExportStatus
import org.opentreadecg.core.export.ExportTargetType
import org.opentreadecg.core.export.sha256Hex
import org.opentreadecg.core.fit.FitSummaryReader
import org.opentreadecg.core.ftms.FtmsTreadmillReading
import org.opentreadecg.core.workout.LapTrigger
import org.opentreadecg.core.workout.WorkoutJournalEvent

private const val START_MS = 1_773_568_800_000L // synthetic: 2026-03-15T10:00:00Z
private const val HEADER = "UNIX Timestamp,ECG,HR,RR,Marker\n"

class SessionRepositoryRecoveryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val root: File get() = folder.root

    /** A new instance stands for a new process: nothing in memory survives. */
    private fun newProcess() = SessionRepository(root, Dispatchers.IO)

    private fun artifact(id: String, name: String) = File(root, "artifacts/$id/$name")

    private fun rows(count: Int, firstIndex: Int = 0) = buildString {
        for (i in firstIndex until firstIndex + count) {
            append(START_MS * 1_000_000L + i * 7_692_308L).append(",0.1250,,,\n")
        }
    }

    private fun writeInterruptedWorkout(file: File) {
        WorkoutJournalWriter(file).use { journal ->
            journal.append(WorkoutJournalEvent.Start(START_MS))
            for (second in 0..60) {
                val now = START_MS + second * 1000L
                val reading = FtmsTreadmillReading(speedKmh = 10.8, totalDistanceM = 500 + second * 3, inclinePct = 2.0)
                journal.append(WorkoutJournalEvent.Ftms(now, reading))
                journal.append(WorkoutJournalEvent.PolarHr(now, 120))
                journal.append(WorkoutJournalEvent.Tick(now))
            }
            journal.append(WorkoutJournalEvent.ManualLap(START_MS + 60_000))
            journal.append(WorkoutJournalEvent.Pause(START_MS + 60_000))
            journal.append(WorkoutJournalEvent.Resume(START_MS + 90_000))
            journal.append(WorkoutJournalEvent.Marker(START_MS + 95_000, "effort"))
            journal.append(WorkoutJournalEvent.Tick(START_MS + 100_000))
        }
    }

    @Test
    fun interruptedSessionIsRecoveredIntoValidArtifacts() = runBlocking<Unit> {
        val workspace = newProcess().createSession(RecordingMode.H10_AND_TREADMILL, START_MS)
        val id = workspace.metadata.sessionId
        val prefix = workspace.filePrefix
        writeInterruptedWorkout(workspace.journalFile)
        workspace.journalFile.appendText("""{"type":"tick","nowEpoc""")
        File(workspace.directory, "$prefix-1.csv").writeText(HEADER + rows(130))
        File(workspace.directory, "$prefix-2.csv").writeText(HEADER + rows(130, 130) + "17735688020000")
        File(workspace.directory, "$prefix-3.csv").writeText(HEADER)

        val repository = newProcess()
        val recovered = repository.recoverInterruptedSessions().single()

        // The torn part is not the last one here, so run the whole output through the contract validator.
        val csvFiles = listOf(artifact(id, "$prefix-1.csv"), artifact(id, "$prefix-2.csv"))
        assertEquals(260L, EcgCsvValidator.validate(csvFiles).sampleCount)
        assertFalse(artifact(id, "$prefix-3.csv").exists())

        val fit = FitSummaryReader.read(artifact(id, "$prefix.fit"))
        assertEquals(180.0, fit.distanceM!!, 0.0)
        assertEquals(70_000L, fit.timerMs)
        assertEquals(2, fit.laps.size)
        assertEquals(0L, fit.laps.first().fields[24])
        assertEquals(62, fit.records.size)
        assertEquals(120L, fit.session.fields[16])

        assertFalse(recovered.inProgress)
        assertEquals(260L, recovered.sampleCount)
        assertEquals(START_MS + 100_000, recovered.endEpochMs)
        assertEquals(70_000L, recovered.timerMs)
        assertEquals(120, recovered.avgHrBpm)
        assertEquals(listOf("effort"), recovered.markers.map { it.text })
        assertEquals(
            listOf(ExportTargetType.ECG_CSV, ExportTargetType.ECG_CSV, ExportTargetType.WORKOUT_FIT),
            recovered.artifacts.map { it.export.targetType },
        )
        for (item in recovered.artifacts) {
            val file = File(root, item.relativePath)
            assertEquals(item.byteSize, file.length())
            assertEquals(item.export.sha256Hex, sha256Hex(file))
        }
        assertTrue(workspace.directory.listFiles()!!.none { it.extension in setOf("csv", "fit", "tmp") })

        assertEquals(listOf(recovered), repository.history.value)
        assertTrue(repository.recoverInterruptedSessions().isEmpty())
        assertEquals(recovered, newProcess().session(id))
    }

    @Test
    fun tornTailIsCutAtTheLastCompleteRow() = runBlocking<Unit> {
        val tails = listOf(
            "1773568900",
            "1773568900000000000,0.1",
            "\u0000".repeat(4096) + "\n" + rows(3, 500),
            "1773568900000000000,0.1,,\n",
            "1773568900000000000,..,-1,0,\"unclosed\n",
            "1773568900000000000,0.1,-1,,\n",
            "1773568900000000000,0.1,,0,\n",
            rows(1, 0),
            "x".repeat(20_000) + "\n",
        )
        for ((index, tail) in tails.withIndex()) {
            val file = File(root, "case$index-1.csv")
            file.writeText(HEADER + rows(50) + tail)
            assertEquals("Case $index", 50L, EcgCsvSalvage.repair(file, 0)!!.rows)
            assertEquals("Case $index", HEADER + rows(50), file.readText())
            assertEquals("Case $index passes validator", 50L, EcgCsvValidator.validate(listOf(file)).sampleCount)
        }
    }

    @Test
    fun crashAfterFtmsProgressAndManualLapBeforeFirstTickIsNotDeleted() = runBlocking<Unit> {
        val workspace = newProcess().createSession(RecordingMode.TREADMILL_ONLY, START_MS)
        val id = workspace.metadata.sessionId
        WorkoutJournalWriter(workspace.journalFile).use { journal ->
            journal.append(WorkoutJournalEvent.Start(START_MS))
            journal.append(WorkoutJournalEvent.Ftms(START_MS + 200, FtmsTreadmillReading(speedKmh = 9.0, totalDistanceM = 100)))
            journal.append(WorkoutJournalEvent.Ftms(START_MS + 600, FtmsTreadmillReading(speedKmh = 9.0, totalDistanceM = 115)))
            journal.append(WorkoutJournalEvent.ManualLap(START_MS + 800))
        }
        val recovered = newProcess().recoverInterruptedSessions().single()
        assertEquals(id, recovered.sessionId)
        assertEquals(15.0, recovered.distanceM, 0.0)
        assertEquals(1, recovered.lapCount)
        val fit = FitSummaryReader.read(artifact(id, "${workspace.filePrefix}.fit"))
        assertEquals(15.0, fit.distanceM!!, 0.0)
    }

    @Test
    fun syncedRowsAreNeverCutAndMarkersSurvive() {
        val writer = EcgCsvWriter(root, "real")
        writer.addMarker(START_MS * 1_000_000L, "rest, \"seated\" é")
        writer.onHeartRate(61, listOf(1000, 1010))
        for (i in 0 until 20) writer.writeSample(START_MS * 1_000_000L + i, -i)
        writer.close()
        val file = File(root, "real-1.csv")
        val original = file.readBytes()
        assertEquals(20L, EcgCsvSalvage.repair(file, 0)!!.rows)
        assertTrue(original.contentEquals(file.readBytes()))

        val trusted = File(root, "trusted-1.csv")
        trusted.writeText(HEADER + rows(2) + "unexpected\n" + rows(2, 5))
        assertEquals(5L, EcgCsvSalvage.repair(trusted, trusted.length())!!.rows)
    }

    @Test
    fun partsAreOrderedNumerically() {
        val names = listOf("a_g2-1.csv", "a-10.csv", "a-2.csv", "a-1.csv", "a_g10-1.csv", "a_g2-2.csv")
        assertEquals(
            listOf("a-1.csv", "a-2.csv", "a-10.csv", "a_g2-1.csv", "a_g2-2.csv", "a_g10-1.csv"),
            names.map(::File).sortedWith(EcgCsvSalvage.partOrder).map { it.name },
        )
    }

    @Test
    fun finalizationInterruptedBetweenMovesIsCompleted() = runBlocking<Unit> {
        val workspace = newProcess().createSession(RecordingMode.H10_ONLY, START_MS)
        val id = workspace.metadata.sessionId
        val prefix = workspace.filePrefix
        WorkoutJournalWriter(workspace.journalFile).use {
            it.append(WorkoutJournalEvent.Start(START_MS))
            it.append(WorkoutJournalEvent.Tick(START_MS + 1000))
            it.append(WorkoutJournalEvent.Finish(START_MS + 2000))
        }
        artifact(id, "$prefix-1.csv").apply { parentFile!!.mkdirs() }.writeText(HEADER + rows(130))
        File(workspace.directory, "$prefix-2.csv").writeText(HEADER + rows(130, 130))

        val recovered = newProcess().recoverInterruptedSessions().single()
        assertEquals(listOf("$prefix-1.csv", "$prefix-2.csv"), recovered.artifacts.map { it.fileName })
        assertEquals(260L, recovered.sampleCount)
        assertEquals(2000L, recovered.timerMs)
        assertFalse("ECG-only sessions have no FIT", artifact(id, "$prefix.fit").exists())
    }

    @Test
    fun ecgIsRecoveredWithoutAUsableJournal() = runBlocking<Unit> {
        val workspace = newProcess().createSession(RecordingMode.H10_AND_TREADMILL, START_MS)
        workspace.journalFile.writeText("garbage\n")
        File(workspace.directory, "${workspace.filePrefix}-1.csv").writeText(HEADER + rows(1301))
        val recovered = newProcess().recoverInterruptedSessions().single()
        assertEquals(1301L, recovered.sampleCount)
        assertEquals(START_MS + 10_000, recovered.endEpochMs)
        assertEquals(1, recovered.artifacts.size)
    }

    @Test
    fun sessionThatRecordedNothingIsDropped() = runBlocking<Unit> {
        val workspace = newProcess().createSession(RecordingMode.H10_ONLY, START_MS)
        File(workspace.directory, "${workspace.filePrefix}-1.csv").writeText("")
        val repository = newProcess()
        assertTrue(repository.recoverInterruptedSessions().isEmpty())
        assertTrue(repository.history.value.isEmpty())
        assertFalse(workspace.directory.exists())
    }

    @Test
    fun recoveryLeavesTheActiveSessionAlone() = runBlocking<Unit> {
        val repository = newProcess()
        val workspace = repository.createSession(RecordingMode.H10_ONLY, START_MS)
        val csv = File(workspace.directory, "${workspace.filePrefix}-1.csv")
        csv.writeText(HEADER + "partial")
        assertTrue(repository.recoverInterruptedSessions().isEmpty())
        assertEquals(HEADER + "partial", csv.readText())
        assertFalse(repository.deleteSession(workspace.metadata.sessionId))
    }

    @Test
    fun onlyListedArtifactsOfFinishedSessionsAreShareable() = runBlocking<Unit> {
        val workspace = newProcess().createSession(RecordingMode.TREADMILL_ONLY, START_MS)
        val id = workspace.metadata.sessionId
        val fitName = "${workspace.filePrefix}.fit"
        writeInterruptedWorkout(workspace.journalFile)
        val repository = newProcess()
        assertNull(repository.resolveShareableArtifact(id, fitName))
        repository.recoverInterruptedSessions()

        assertEquals(artifact(id, fitName).canonicalFile, repository.resolveShareableArtifact(id, fitName))
        artifact(id, "stray.csv").writeText("x")
        for (name in listOf("stray.csv", "session.json", "../../sessions/$id/session.json", "", "..")) {
            assertNull(name, repository.resolveShareableArtifact(id, name))
        }
        assertNull(repository.resolveShareableArtifact("../artifacts/$id", fitName))

        // Even tampered metadata cannot point outside the session's artifact directory.
        val metadataFile = File(workspace.directory, "session.json")
        metadataFile.writeText(
            metadataFile.readText().replace("\"artifacts/$id/$fitName\"", "\"sessions/$id/workout_journal.jsonl\""),
        )
        val tampered = newProcess()
        assertNotNull(tampered.session(id))
        assertNull(tampered.resolveShareableArtifact(id, fitName))
    }

    @Test
    fun historyIsNewestFirstAndDeletionRemovesBothDirectories() = runBlocking<Unit> {
        val ids = listOf(0L, 7_200_000L, 3_600_000L).map { offset ->
            val workspace = newProcess().createSession(RecordingMode.TREADMILL_ONLY, START_MS + offset)
            writeInterruptedWorkout(workspace.journalFile)
            workspace.metadata.sessionId
        }
        val repository = newProcess()
        repository.recoverInterruptedSessions()
        assertEquals(listOf(ids[1], ids[2], ids[0]), repository.history.value.map { it.sessionId })

        assertTrue(repository.deleteSession(ids[1]))
        assertEquals(listOf(ids[2], ids[0]), repository.history.value.map { it.sessionId })
        assertFalse(File(root, "sessions/${ids[1]}").exists())
        assertFalse(File(root, "artifacts/${ids[1]}").exists())
        assertFalse(repository.deleteSession(ids[1]))
    }

    @Test
    fun interruptedExportBecomesFailedAndKeepsItsDocument() = runBlocking<Unit> {
        val workspace = newProcess().createSession(RecordingMode.TREADMILL_ONLY, START_MS)
        val id = workspace.metadata.sessionId
        val fitName = "${workspace.filePrefix}.fit"
        writeInterruptedWorkout(workspace.journalFile)
        val repository = newProcess()
        repository.recoverInterruptedSessions()
        repository.updateExport(id, fitName) {
            ExportStateMachine.documentCreated(ExportStateMachine.begin(it, "tree"), "doc")
        }
        val record = newProcess().session(id)!!.artifacts.single().export
        assertEquals(ExportStatus.FAILED, record.status)
        assertEquals("doc", record.exportedDocumentUri)
    }

    @Test
    fun journalReplayStopsAtTheFirstTornLine() {
        val file = File(root, "journal.jsonl")
        WorkoutJournalWriter(file).use {
            it.append(WorkoutJournalEvent.Start(START_MS, autoLapDistanceM = null))
            it.append(WorkoutJournalEvent.Tick(START_MS + 1000))
        }
        file.appendText("\u0000\u0000\n" + """{"type":"tick","nowEpochMs":${START_MS + 9000}}""" + "\n")
        val workout = replayJournal(file)!!
        assertEquals(1000L, workout.timerMs)
        assertEquals(listOf(LapTrigger.SESSION_END), workout.laps.map { it.trigger })
        assertNull(replayJournal(File(root, "missing.jsonl")))
    }
}
