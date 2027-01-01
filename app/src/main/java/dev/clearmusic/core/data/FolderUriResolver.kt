package dev.clearmusic.core.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract

/**
 * Resolves a folder URI returned by Android's system DocumentsUI (`ACTION_OPEN_DOCUMENT_TREE`)
 * into a normalized absolute filesystem path suitable for recursive MediaStore folder matching.
 */
object FolderUriResolver {

    fun resolveTreeUri(context: Context, treeUri: Uri): String? {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: return null

        // Some OEM pickers return raw:/storage/emulated/0/...
        if (docId.startsWith("raw:")) {
            return LibraryFilter.normalizeFolder(docId.removePrefix("raw:")).ifEmpty { null }
        }

        val authority = treeUri.authority.orEmpty()
        if (authority == "com.android.providers.downloads.documents" && docId == "downloads") {
            @Suppress("DEPRECATION")
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath
            return LibraryFilter.normalizeFolder(dl).ifEmpty { null }
        }
        if (authority != "com.android.externalstorage.documents") {
            return null
        }

        val colonIdx = docId.indexOf(':')
        val volumeId = if (colonIdx >= 0) docId.substring(0, colonIdx) else docId
        val relative = if (colonIdx >= 0) docId.substring(colonIdx + 1).trim('/') else ""

        val rootPath = when {
            volumeId.equals("primary", ignoreCase = true) -> {
                @Suppress("DEPRECATION")
                Environment.getExternalStorageDirectory().absolutePath
            }
            volumeId.equals("home", ignoreCase = true) -> {
                @Suppress("DEPRECATION")
                val ext = Environment.getExternalStorageDirectory().absolutePath
                "$ext/Documents"
            }
            else -> resolveSecondaryVolumePath(context, volumeId) ?: "/storage/$volumeId"
        }

        val combined = if (relative.isEmpty()) rootPath else "${rootPath.trimEnd('/')}/$relative"
        return LibraryFilter.normalizeFolder(combined).ifEmpty { null }
    }

    private fun resolveSecondaryVolumePath(context: Context, volumeId: String): String? {
        val storageManager = context.getSystemService(StorageManager::class.java) ?: return null
        return storageManager.storageVolumes.firstOrNull { vol ->
            vol.uuid.equals(volumeId, ignoreCase = true)
        }?.let { vol ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                vol.directory?.absolutePath
            } else {
                "/storage/$volumeId"
            }
        }
    }
}
