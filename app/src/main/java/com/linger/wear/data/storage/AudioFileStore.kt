package com.linger.wear.data.storage

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import com.linger.wear.core.model.LocalKind
import com.linger.wear.core.model.Song
import com.linger.wear.data.network.localizedSongTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

class AudioFileStore(private val context: Context, private val paths: LingerPaths) {
    private val resolver get() = context.contentResolver
    private val collection get() = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    internal fun stageDirectory(kind: LocalKind): File = when (kind) {
        LocalKind.DOWNLOAD -> File(context.filesDir, "linger-transfer-stage")
        LocalKind.CACHE -> File(paths.cacheRoot, "ManualStage")
    }

    internal fun cacheDestination(taskId: UUID, format: String): File =
        File(paths.audioCacheDir, "linger-manual-$taskId.$format")

    internal fun createPendingDownload(taskId: UUID, format: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "linger-transfer-$taskId.$format")
            put(MediaStore.Audio.Media.MIME_TYPE, mimeFor(format))
            put(MediaStore.Audio.Media.RELATIVE_PATH, TRANSFER_PATH)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        return resolver.insert(collection, values) ?: throw IOException("无法创建储存文件")
    }

    internal fun openPendingDownload(uri: Uri) = resolver.openFileDescriptor(uri, "w")
        ?: throw IOException("无法写入储存文件")

    internal fun downloadName(song: Song, format: String) =
        "${sanitize(song.artist)} - ${sanitize(context.localizedSongTitle(song))}.$format"

    internal fun removeStalePending(taskId: UUID) {
        runCatching { pendingDownloads(taskId).forEach { remove(it.path) } }
    }

    internal fun publishDownload(uri: Uri, displayName: String) {
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.RELATIVE_PATH, DOWNLOAD_PATH)
            put(MediaStore.Audio.Media.IS_PENDING, 0)
        }
        if (resolver.update(uri, values, null, null) != 1) throw IOException("无法发布储存文件")
    }

    internal data class PendingDownload(val taskId: String, val path: String)

    internal fun pendingDownloads(taskId: UUID? = null): List<PendingDownload> {
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
            val selection = if (taskId == null) "relative_path = ?" else "relative_path = ? AND _display_name LIKE ?"
            val values = if (taskId == null) arrayOf(TRANSFER_PATH) else arrayOf(TRANSFER_PATH, "linger-transfer-$taskId.%")
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, values)
        }
        return buildList {
            resolver.query(collection, arrayOf("_id", "_display_name"), args, null)?.use { rows ->
                while (rows.moveToNext()) {
                    val name = PENDING_NAME.matchEntire(rows.getString(1).orEmpty()) ?: continue
                    add(PendingDownload(name.groupValues[1], ContentUris.withAppendedId(collection, rows.getLong(0)).toString()))
                }
            }
        }
    }

    suspend fun deleteFile(filePath: String) = withContext(Dispatchers.IO) { runCatching { remove(filePath) } }

    internal fun remove(filePath: String): Boolean = if (filePath.startsWith("content:")) {
        val uri = Uri.parse(filePath)
        if (resolver.delete(uri, null, null) > 0) true else runCatching {
            val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
            resolver.query(uri, arrayOf("_id"), args, null)?.use { !it.moveToFirst() } ?: false
        }.getOrDefault(false)
    } else {
        val file = File(filePath)
        !file.exists() || file.delete()
    }

    suspend fun exists(filePath: String): Boolean = withContext(Dispatchers.IO) {
        (runCatching { size(filePath) }.getOrNull() ?: 0) > 0
    }

    internal fun size(filePath: String): Long? = runCatching {
        if (filePath.isBlank()) return@runCatching null
        if (filePath.startsWith("content:")) {
            resolver.openFileDescriptor(Uri.parse(filePath), "r")?.use { it.statSize }
        } else {
            File(filePath).takeIf { it.isFile }?.length()
        }
    }.getOrNull()

    fun cacheDirectorySize(): Long = paths.audioCacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun mimeFor(extension: String): String = when (extension) {
        "mp3" -> "audio/mpeg"
        "ogg", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        else -> "audio/*"
    }

    private fun sanitize(value: String): String = value.map {
        if (it in "\\/:*?\"<>|" || it.isISOControl()) '_' else it
    }.joinToString("").trim().take(36).ifBlank { "Linger" }

    private companion object {
        val DOWNLOAD_PATH = "${Environment.DIRECTORY_MUSIC}/Linger/"
        val TRANSFER_PATH = "${Environment.DIRECTORY_MUSIC}/.linger-stage/"
        val PENDING_NAME = Regex("linger-transfer-([0-9a-f-]{36})\\.[a-z0-9]{1,12}")
    }
}
