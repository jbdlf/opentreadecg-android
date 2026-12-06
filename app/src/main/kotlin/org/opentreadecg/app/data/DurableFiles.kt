package org.opentreadecg.app.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ

internal object DurableFiles {
    fun createDirectory(directory: File) {
        if (directory.isDirectory) return
        Files.createDirectories(directory.toPath())
        directory.parentFile?.let(::syncDirectory)
    }

    fun writeAtomically(target: File, bytes: ByteArray) {
        val temporary = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(temporary).use {
            it.write(bytes)
            it.fd.sync()
        }
        moveAtomically(temporary, target)
    }

    /** [source] must already be synced. Both directories are synced so the rename survives power loss. */
    fun moveAtomically(source: File, target: File) {
        val expectedBytes = source.length()
        Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        if (!target.isFile || target.length() != expectedBytes) throw IOException("Atomic move was not applied")
        val targetDirectory = checkNotNull(target.parentFile)
        syncDirectory(targetDirectory)
        source.parentFile?.takeIf { it != targetDirectory }?.let(::syncDirectory)
    }

    fun syncDirectory(directory: File) {
        FileChannel.open(directory.toPath(), READ).use { it.force(true) }
    }
}
