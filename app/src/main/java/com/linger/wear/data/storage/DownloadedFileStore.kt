package com.linger.wear.data.storage

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.linger.wear.core.model.Song
import com.linger.wear.data.db.EntityMappers.decodeLocalSong
import com.linger.wear.data.db.EntityMappers.toSong
import com.linger.wear.data.db.LingerDao
import com.linger.wear.playback.PlaybackEntry
import com.linger.wear.playback.PlaybackOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.IOException

data class DownloadedFile(
    val song: Song,
    val uri: String,
    val displayName: String,
    val sizeBytes: Long = 0,
    val mimeType: String? = null,
    val durationMs: Long = 0,
) {
    fun savedEntry(fromSavedSongsPage: Boolean): PlaybackEntry = PlaybackEntry(
        song = song,
        origin = PlaybackOrigin.SAVED,
        localUri = uri,
        fromSavedSongsPage = fromSavedSongsPage,
    )
}

data class DownloadedFilesSnapshot(
    val files: List<DownloadedFile>? = null,
    val failed: Boolean = false,
)

class DownloadedFileStore(
    context: Context,
    private val dao: LingerDao,
    scope: CoroutineScope,
) {
    private val resolver = context.contentResolver
    private val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val refresh = MutableStateFlow(0)
    @Volatile
    private var lastFiles: List<DownloadedFile>? = null

    @Volatile
    private var lastScan: Map<String, DownloadedFile> = emptyMap()

    fun infoFor(songId: String): DownloadedFile? = lastScan[songId]

    fun requestRefresh() { refresh.update { it + 1 } }

    private val mediaChanges = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) { trySend(Unit) }
        }
        val registered = try {
            resolver.registerContentObserver(collection, true, observer)
            true
        } catch (_: SecurityException) {
            false
        }
        trySend(Unit)  
        awaitClose { if (registered) resolver.unregisterContentObserver(observer) }
    }.conflate()

    val snapshots = combine(
        mediaChanges,
        dao.observeCompletedDownloadPaths().distinctUntilChanged(),
        refresh,
    ) { _, paths, _ -> paths.isNotEmpty() }
        .conflate()  
        .map { refreshSnapshot(it) }
        .flowOn(Dispatchers.IO)
        .stateIn(scope, SharingStarted.WhileSubscribed(2_000, 0), DownloadedFilesSnapshot())

    private suspend fun refreshSnapshot(hasCompletedDownloads: Boolean): DownloadedFilesSnapshot {
        repeat(2) { attempt ->
            try {
                val files = scan()
                if (attempt == 0 && files.isEmpty() && hasCompletedDownloads) {
                    delay(200)
                    return@repeat
                }
                if (files != lastFiles) {
                    lastScan = files.associateBy { it.song.id }
                    lastFiles = files
                }
                return DownloadedFilesSnapshot(lastFiles)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (attempt == 0) delay(200)
            }
        }
        return DownloadedFilesSnapshot(lastFiles?.takeIf { it.isNotEmpty() }, failed = true)
    }

    private suspend fun scan(): List<DownloadedFile> {
        val rows = queryMediaStore()
        if (rows.isEmpty()) return emptyList()

        val mediaPaths = rows.mapTo(HashSet()) { it.path }
        val known = dao.downloadedSongRows().asSequence()
            .filter { it.filePath in mediaPaths }
            .associateBy { it.filePath }
        val legacyIds = known.values.asSequence().filter { it.songJson.isNullOrBlank() }
            .map { it.songId }.distinct()
        val catalogue = buildMap {
            for (batch in legacyIds.chunked(400)) {
                for (row in dao.songs(batch)) put(row.id, row.toSong())
            }
        }

        val active = currentCoroutineContext()
        val seen = HashSet<String>()
        return rows.mapNotNull { row ->
            active.ensureActive()
            val local = known[row.path]
            val fromDb = decodeLocalSong(local?.songJson) ?: local?.songId?.let(catalogue::get)
            val song = if (fromDb != null) {
                fromDb.copy(
                    durationMs = fromDb.durationMs.takeIf { it > 0 } ?: row.durationMs,
                )
            } else {
                row.toSong()
            }
            if (!seen.add(song.id)) return@mapNotNull null
            DownloadedFile(
                song = song,
                uri = row.path,
                displayName = row.displayName,
                sizeBytes = row.sizeBytes,
                mimeType = row.mimeType,
                durationMs = row.durationMs,
            )
        }
    }

    suspend fun forget(uri: String) = withContext(Dispatchers.IO) {
        runCatching { dao.deleteLocalAudioByPath(uri) }
        runCatching { dao.deleteLocalAudioByPath(Uri.parse(uri).path.orEmpty()) }
        requestRefresh()
    }

    private suspend fun queryMediaStore(): List<MediaRow> {
        val active = currentCoroutineContext()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE,
        )
        val rows = mutableListOf<MediaRow>()
        val selection = "${MediaStore.Audio.Media.RELATIVE_PATH} IN (?, ?) AND " +
            "${MediaStore.Audio.Media.IS_PENDING} = 0"
        val folder = "${Environment.DIRECTORY_MUSIC}/Linger"
        val args = arrayOf("$folder/", folder)
        val cursor = resolver.query(
            collection,
            projection,
            selection,
            args,
            "${MediaStore.Audio.Media.DISPLAY_NAME} COLLATE NOCASE ASC",
        ) ?: throw IOException("MediaStore did not return a cursor")
        cursor.use {
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            while (cursor.moveToNext()) {
                active.ensureActive()
                val size = cursor.getLong(sizeCol)
                if (size <= 0L) continue
                val id = cursor.getLong(idCol)
                rows += MediaRow(
                    id = id,
                    path = ContentUris.withAppendedId(collection, id).toString(),
                    displayName = cursor.getString(nameCol).orEmpty(),
                    title = cursor.getString(titleCol),
                    artist = cursor.getString(artistCol),
                    album = cursor.getString(albumCol),
                    durationMs = cursor.getLong(durationCol),
                    mimeType = cursor.getString(mimeCol),
                    sizeBytes = size,
                )
            }
        }
        return rows
    }

    private data class MediaRow(
        val id: Long,
        val path: String,
        val displayName: String,
        val title: String?,
        val artist: String?,
        val album: String?,
        val durationMs: Long,
        val mimeType: String?,
        val sizeBytes: Long,
    ) {
        fun toSong(): Song {
            val extension = displayName.substringAfterLast('.', "")
                .lowercase()
                .takeIf { it.isNotBlank() }
            val base = displayName.substringBeforeLast('.', displayName)
            val fromName = base.split(" - ", limit = 2)
            val tagTitle = title?.takeIf { it.isNotBlank() && !it.equals("<unknown>") }
            val tagArtist = artist?.takeIf { it.isNotBlank() && !it.equals("<unknown>") }
            val resolvedTitle = tagTitle
                ?: fromName.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?: base
            val resolvedArtist = tagArtist
                ?: fromName.getOrNull(0)?.takeIf { fromName.size == 2 }
                .orEmpty()
            return Song(
                id = "local:$id",
                title = resolvedTitle,
                album = album?.takeIf { !it.equals("<unknown>") }.orEmpty(),
                artist = resolvedArtist,
                durationMs = durationMs,
                suffix = extension,
                size = null,
                coverArt = null,
            )
        }
    }
}
