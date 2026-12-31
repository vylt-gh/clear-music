package dev.clearmusic.core.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * Atomic JSON file writer ported from Clear Browser (`dev.clearbrowser.core.data.AtomicJsonFile`).
 * Serializes writes per destination path via bounded lock striping, syncs to disk, and renames over target.
 */
object AtomicJsonFile {

    private val lockStripes = Array(64) { Any() }

    private fun lockFor(file: File): Any {
        val hash = file.canonicalPathOrAbsolute().hashCode() and 0x7FFFFFFF
        return lockStripes[hash % lockStripes.size]
    }

    private fun File.canonicalPathOrAbsolute(): String =
        runCatching { canonicalPath }.getOrDefault(absolutePath)

    fun write(file: File, text: String) {
        synchronized(lockFor(file)) {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.${UUID.randomUUID()}$TEMP_SUFFIX")
            try {
                FileOutputStream(temp).use { fos ->
                    fos.write(text.toByteArray(Charsets.UTF_8))
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                if (!temp.renameTo(file)) {
                    val backup = File(file.parentFile, "${file.name}.bak")
                    val hadOriginal = file.exists()
                    if (hadOriginal) {
                        backup.delete()
                        file.renameTo(backup)
                    }
                    if (!temp.renameTo(file)) {
                        if (hadOriginal && backup.exists()) backup.renameTo(file)
                        throw IOException("Failed to atomically move temp file into ${file.absolutePath}")
                    }
                    backup.delete()
                }
            } catch (t: Throwable) {
                temp.delete()
                throw t
            }
        }
    }

    fun readTextOrNull(file: File): String? {
        synchronized(lockFor(file)) {
            if (file.exists()) {
                return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            }
            val backup = File(file.parentFile, "${file.name}.bak")
            if (backup.exists()) {
                return runCatching { backup.readText(Charsets.UTF_8) }.getOrNull()
            }
            return null
        }
    }

    fun delete(file: File) {
        synchronized(lockFor(file)) {
            file.delete()
            File(file.parentFile, "${file.name}.bak").delete()
            val prefix = "${file.name}."
            file.parentFile?.listFiles()?.forEach { sibling ->
                if (sibling.name.startsWith(prefix) && sibling.name.endsWith(TEMP_SUFFIX)) {
                    sibling.delete()
                }
            }
            File(file.absolutePath + TEMP_SUFFIX).delete()
        }
    }

    private const val TEMP_SUFFIX = ".tmp"
}
