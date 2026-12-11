package org.froonn.all_in_one.feature.share.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.share.model.ShareFilenameSanitizer
import org.froonn.all_in_one.feature.share.model.StagedShareFile

interface ShareFilePreparer {
    suspend fun prepareUri(uri: Uri, convertHeicToJpg: Boolean): StagedShareFile?
}

interface ShareUploadDirProvider {
    fun resolveIncomingDir(): File
}

class AndroidShareUploadDirProvider(
    private val context: Context,
) : ShareUploadDirProvider {
    override fun resolveIncomingDir(): File {
        val downloadsDir = runCatching {
            if (Environment.isExternalStorageManager()) {
                File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "AllInOne",
                )
            } else {
                null
            }
        }.getOrNull()

        val target = downloadsDir ?: File(context.filesDir, "share_received")
        target.mkdirs()
        return target
    }
}

class AndroidShareFilePreparer(
    private val context: Context,
    private val timeProvider: TimeProvider,
) : ShareFilePreparer {

    private val stagingRoot: File
        get() = File(context.cacheDir, "share_staging").apply { mkdirs() }

    override suspend fun prepareUri(
        uri: Uri,
        convertHeicToJpg: Boolean,
    ): StagedShareFile? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val rawMime = resolver.getType(uri) ?: "application/octet-stream"
        val rawName = queryDisplayName(uri) ?: "shared_${System.currentTimeMillis()}"
        val cleanName = ShareFilenameSanitizer.sanitize(rawName, fallback = "shared.bin")

        val fileId = UUID.randomUUID().toString()
        val itemDir = File(stagingRoot, fileId).apply { mkdirs() }

        val shouldConvert = convertHeicToJpg && ShareFilenameSanitizer.isHeic(cleanName, rawMime)
        if (shouldConvert) {
            val jpgName = ShareFilenameSanitizer.replaceExtensionWithJpg(cleanName)
            val destFile = File(itemDir, jpgName)
            val converted = convertHeicUriToJpg(uri, destFile)
            if (converted && destFile.exists() && destFile.length() > 0L) {
                return@withContext StagedShareFile(
                    id = fileId,
                    displayName = jpgName,
                    mimeType = "image/jpeg",
                    sizeBytes = destFile.length(),
                    file = destFile,
                    createdAtMillis = timeProvider.nowMillis(),
                    convertedFromHeic = true,
                )
            }
        }

        // Fallback or normal file: stream copy in 64 KB chunks without RAM buffering
        val destFile = File(itemDir, cleanName)
        val copied = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            } != null
        }.getOrDefault(false)

        if (!copied || !destFile.exists()) {
            itemDir.deleteRecursively()
            return@withContext null
        }

        StagedShareFile(
            id = fileId,
            displayName = cleanName,
            mimeType = rawMime,
            sizeBytes = destFile.length(),
            file = destFile,
            createdAtMillis = timeProvider.nowMillis(),
            convertedFromHeic = false,
        )
    }

    private fun convertHeicUriToJpg(uri: Uri, destFile: File): Boolean = runCatching {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        try {
            FileOutputStream(destFile).use { output ->
                val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
                output.flush()
                ok
            }
        } finally {
            bitmap.recycle()
        }
    }.getOrDefault(false)

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else {
                null
            }
        }
    }.getOrNull() ?: uri.lastPathSegment

    companion object {
        private const val JPEG_QUALITY = 92
    }
}
