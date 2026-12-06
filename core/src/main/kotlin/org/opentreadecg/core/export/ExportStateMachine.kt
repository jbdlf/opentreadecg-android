package org.opentreadecg.core.export

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.serialization.Serializable

enum class ExportTargetType { ECG_CSV, WORKOUT_FIT }
enum class ExportStatus { LOCAL_ONLY, EXPORTING, EXPORTED, FAILED }

@Serializable
data class ArtifactExportRecord(
    val targetType: ExportTargetType,
    val expectedFileName: String,
    val sha256Hex: String,
    val status: ExportStatus = ExportStatus.LOCAL_ONLY,
    val destinationTreeUri: String? = null,
    val exportedDocumentUri: String? = null,
    val attempts: Int = 0,
    val lastError: String? = null,
) {
    init {
        require(sha256Hex.matches(Regex("[a-fA-F0-9]{64}")))
    }
}

fun sha256Hex(input: InputStream): String {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer)
        if (count == -1) break
        hash.update(buffer, 0, count)
    }
    return hash.digest().joinToString("") { "%02x".format(java.util.Locale.US, it) }
}

fun sha256Hex(file: File): String = file.inputStream().use(::sha256Hex)

object ExportStateMachine {
    fun begin(
        record: ArtifactExportRecord,
        destinationTreeUri: String,
        forceReexport: Boolean = false,
    ): ArtifactExportRecord {
        require(destinationTreeUri.isNotBlank())
        val sameTree = destinationTreeUri == record.destinationTreeUri
        if (sameTree && record.status == ExportStatus.EXPORTING) return record
        if (sameTree && record.status == ExportStatus.EXPORTED && !forceReexport) return record
        check(record.status != ExportStatus.EXPORTING)
        val reuseUri = sameTree && !(forceReexport && record.status == ExportStatus.EXPORTED)
        return record.copy(
            status = ExportStatus.EXPORTING,
            attempts = record.attempts + 1,
            destinationTreeUri = destinationTreeUri,
            exportedDocumentUri = record.exportedDocumentUri.takeIf { reuseUri },
            lastError = null,
        )
    }

    fun documentCreated(record: ArtifactExportRecord, uri: String): ArtifactExportRecord {
        check(record.status == ExportStatus.EXPORTING)
        require(uri.isNotBlank())
        return record.copy(exportedDocumentUri = uri)
    }

    fun verify(record: ArtifactExportRecord, displayName: String, actualSha256Hex: String): ArtifactExportRecord {
        check(record.status == ExportStatus.EXPORTING && record.exportedDocumentUri != null)
        if (displayName != record.expectedFileName) {
            return record.copy(
                status = ExportStatus.FAILED,
                exportedDocumentUri = null,
                lastError = "name_mismatch",
            )
        }
        if (!record.sha256Hex.equals(actualSha256Hex, ignoreCase = true)) {
            return fail(record, "sha256_mismatch")
        }
        return record.copy(status = ExportStatus.EXPORTED)
    }

    fun fail(record: ArtifactExportRecord, error: String): ArtifactExportRecord {
        check(record.status == ExportStatus.EXPORTING)
        return record.copy(status = ExportStatus.FAILED, lastError = error)
    }

    fun recover(record: ArtifactExportRecord): ArtifactExportRecord =
        if (record.status == ExportStatus.EXPORTING) fail(record, "interrupted") else record
}
