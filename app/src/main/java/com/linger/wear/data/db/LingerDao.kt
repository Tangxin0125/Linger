package com.linger.wear.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class CacheFileVersion(val fingerprint: String, val filePath: String, val completedAt: Long, val size: Long)

data class SongSyncState(val id: String, val starredAt: Long?, val json: String)

data class CachedSongRow(
    val songId: String,
    val filePath: String,
    val size: Long,
    val qualityEncoded: String,
    val songJson: String?,
)

data class DownloadedSongRow(val songId: String, val filePath: String, val songJson: String?)

internal fun LocalAudioEntity.cacheFileVersion() = CacheFileVersion(fingerprint, filePath, completedAt, size)

@Dao
interface LingerDao {

    @Upsert
    suspend fun upsertSongs(songs: List<SongEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSongIfAbsent(song: SongEntity): Long

    @Query("SELECT * FROM songs WHERE id = :id")
    suspend fun song(id: String): SongEntity?

    @Query("SELECT * FROM songs WHERE id = :id")
    fun observeSong(id: String): Flow<SongEntity?>

    @Query("SELECT * FROM songs WHERE id IN (:ids)")
    suspend fun songs(ids: List<String>): List<SongEntity>

    @Query("SELECT id, starredAt, json FROM songs WHERE id IN (:ids)")
    suspend fun songSyncStates(ids: List<String>): List<SongSyncState>

    @Query("UPDATE songs SET starredAt = :starredAt WHERE id = :id")
    suspend fun setStarred(id: String, starredAt: Long?)

    @Query("UPDATE songs SET starredAt = :previous WHERE id = :id AND starredAt IS :optimistic")
    suspend fun restoreStarred(id: String, optimistic: Long?, previous: Long?)

    @Query("UPDATE songs SET starredAt = NULL WHERE starredAt IS NOT NULL")
    suspend fun clearAllStarred()

    @Query("SELECT id FROM songs WHERE starredAt IS NOT NULL")
    suspend fun starredIds(): List<String>

    @Query("UPDATE songs SET starredAt = NULL WHERE id IN (:ids)")
    suspend fun clearStarred(ids: List<String>)

    @Query("DELETE FROM local_audio WHERE filePath = :path")
    suspend fun deleteLocalAudioByPath(path: String)

    @Query(
        """
        SELECT DISTINCT s.* FROM songs s
        INNER JOIN local_audio l ON l.songId = s.id
        WHERE s.starredAt IS NOT NULL AND l.kind = 'CACHE' AND l.completedAt > 0
        AND (l.filePath LIKE 'file:%' OR l.filePath LIKE 'content:%' OR l.filePath LIKE '/%')
        ORDER BY s.starredAt DESC
        """
    )
    fun observeOfflineFavorites(): Flow<List<SongEntity>>

    @Query("SELECT * FROM songs WHERE starredAt IS NOT NULL ORDER BY starredAt DESC")
    fun observeFavoriteSongs(): Flow<List<SongEntity>>

    @Query(
        """
        SELECT DISTINCT s.* FROM songs s
        INNER JOIN local_audio l ON l.songId = s.id
        WHERE l.kind = 'DOWNLOAD' AND l.completedAt > 0
        AND (l.filePath LIKE 'file:%' OR l.filePath LIKE 'content:%' OR l.filePath LIKE '/%')
        ORDER BY s.title COLLATE NOCASE
        """
    )
    fun observeDownloadedSongs(): Flow<List<SongEntity>>

    @Query(
        """
        SELECT DISTINCT s.* FROM songs s
        INNER JOIN local_audio l ON l.songId = s.id
        WHERE l.kind = :kind
        ORDER BY s.title COLLATE NOCASE
        """
    )
    suspend fun songsWithLocalKind(kind: String): List<SongEntity>

    @Query("""
        SELECT * FROM local_audio WHERE kind = 'CACHE' AND completedAt > 0
        AND (filePath LIKE 'file:%' OR filePath LIKE 'content:%' OR filePath LIKE '/%')
    """)
    fun observeCacheRecords(): Flow<List<LocalAudioEntity>>

    @Query("""
        SELECT songId, filePath, size, qualityEncoded, songJson FROM local_audio
        WHERE kind = 'CACHE' AND completedAt > 0
        AND (filePath LIKE 'file:%' OR filePath LIKE 'content:%' OR filePath LIKE '/%')
        ORDER BY lastAccess, completedAt, fingerprint
    """)
    fun observeCachedSongRows(): Flow<List<CachedSongRow>>

    @Query("""
        SELECT * FROM local_audio WHERE kind = 'CACHE' AND songId = :songId AND completedAt > 0
        AND (filePath LIKE 'file:%' OR filePath LIKE 'content:%' OR filePath LIKE '/%')
    """)
    suspend fun cachedAudioForSong(songId: String): List<LocalAudioEntity>

    @Query("""
        SELECT * FROM local_audio WHERE kind = 'CACHE' AND songId = :songId AND completedAt > 0
        AND (filePath LIKE 'file:%' OR filePath LIKE 'content:%' OR filePath LIKE '/%')
        ORDER BY completedAt DESC, rowid LIMIT 1
    """)
    suspend fun latestCachedAudioForSong(songId: String): LocalAudioEntity?

    @Query("""
        DELETE FROM local_audio WHERE kind = 'CACHE'
        AND NOT (filePath LIKE 'file:%' OR filePath LIKE 'content:%' OR filePath LIKE '/%')
    """)
    suspend fun deleteLegacyCacheRecords()

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLocalAudioIfAbsent(local: LocalAudioEntity): Long

    @Upsert
    suspend fun upsertLocalAudio(local: LocalAudioEntity)

    @Query("SELECT * FROM local_audio WHERE fingerprint = :fingerprint AND kind = :kind")
    suspend fun localAudio(fingerprint: String, kind: String): LocalAudioEntity?

    @Query(
        """
        SELECT * FROM local_audio WHERE fingerprint = :fingerprint
        ORDER BY CASE kind WHEN 'DOWNLOAD' THEN 0 ELSE 1 END, effectiveBitrate DESC
        LIMIT 1
        """
    )
    suspend fun bestLocalAudio(fingerprint: String): LocalAudioEntity?

    @Query("SELECT * FROM local_audio WHERE songId = :songId ORDER BY effectiveBitrate DESC")
    fun observeLocalAudioForSong(songId: String): Flow<List<LocalAudioEntity>>

    @Query("SELECT * FROM local_audio WHERE songId = :songId ORDER BY effectiveBitrate DESC")
    suspend fun localAudioForSong(songId: String): List<LocalAudioEntity>

    @Query("SELECT * FROM local_audio")
    fun observeAllLocalAudio(): Flow<List<LocalAudioEntity>>

    @Query("SELECT * FROM local_audio")
    suspend fun allLocalAudio(): List<LocalAudioEntity>

    @Query("SELECT songId, filePath, songJson FROM local_audio WHERE kind = 'DOWNLOAD' AND completedAt > 0")
    suspend fun downloadedSongRows(): List<DownloadedSongRow>

    @Query("SELECT fingerprint, filePath, completedAt, size FROM local_audio WHERE kind = 'CACHE'")
    suspend fun cacheFileVersions(): List<CacheFileVersion>

    @Query("""
        SELECT COALESCE(SUM(size), 0) FROM local_audio
        WHERE kind = 'CACHE' AND completedAt > 0 AND size > 0
        AND (filePath LIKE '/%' OR filePath LIKE 'file:%')
    """)
    suspend fun completedAudioCacheBytes(): Long

    @Query("SELECT filePath FROM local_audio WHERE kind = 'CACHE'")
    suspend fun cacheFilePaths(): List<String>

    @Query("""
        SELECT fingerprint, filePath, completedAt, size FROM local_audio
        WHERE kind = 'CACHE' AND completedAt > 0 AND size > 0
        AND (filePath LIKE '/%' OR filePath LIKE 'file:%')
        AND (:keepFingerprint IS NULL OR fingerprint != :keepFingerprint)
        ORDER BY lastAccess, completedAt, fingerprint
    """)
    suspend fun evictionCandidates(keepFingerprint: String?): List<CacheFileVersion>

    @Query("SELECT filePath FROM local_audio WHERE kind = 'DOWNLOAD' AND completedAt > 0 ORDER BY filePath")
    fun observeCompletedDownloadPaths(): Flow<List<String>>

    @Query("UPDATE local_audio SET lastAccess = :time WHERE fingerprint = :fingerprint AND kind = :kind")
    suspend fun touchLocalAudio(fingerprint: String, kind: String, time: Long)

    @Query("DELETE FROM local_audio WHERE fingerprint = :fingerprint AND kind = :kind")
    suspend fun deleteLocalAudio(fingerprint: String, kind: String)

    @Query("DELETE FROM local_audio WHERE kind = 'CACHE' AND fingerprint = :fingerprint AND filePath = :path AND completedAt = :completedAt")
    suspend fun deleteCacheVersion(fingerprint: String, path: String, completedAt: Long): Int

    @Query("DELETE FROM local_audio WHERE kind = 'CACHE'")
    suspend fun deleteAllCacheRecords()

    @Upsert
    suspend fun upsertPalette(palette: PaletteEntity)

    @Query("SELECT * FROM palettes WHERE coverArtId = :id")
    suspend fun palette(id: String): PaletteEntity?

    @Query("DELETE FROM palettes")
    suspend fun clearPalettes()

    @Upsert
    suspend fun saveQueue(queue: QueueEntity)

    @Query("SELECT * FROM play_queue WHERE id = 1")
    suspend fun queue(): QueueEntity?

    @Query("DELETE FROM play_queue")
    suspend fun clearQueue()

    @Query("DELETE FROM songs WHERE id NOT IN (SELECT songId FROM local_audio WHERE kind = 'DOWNLOAD')")
    suspend fun deleteSongsPreservingDownloads()

    @Query("DELETE FROM songs")
    suspend fun deleteAllSongs()

    @Query("SELECT fingerprint, songId, filePath, size, qualityEncoded FROM local_audio WHERE kind = 'CACHE' AND completedAt > 0 ORDER BY fingerprint")
    fun observeCollectionCacheFiles(): Flow<List<CollectionCacheFile>>

    @Query("SELECT fingerprint, songId, filePath, size, qualityEncoded FROM local_audio WHERE kind = 'CACHE' AND completedAt > 0 ORDER BY fingerprint")
    suspend fun collectionCacheFiles(): List<CollectionCacheFile>

    @Query("SELECT * FROM local_audio WHERE kind = 'CACHE' AND (fingerprint IN (:fingerprints) OR songId IN (:ids))")
    suspend fun collectionCacheRecords(fingerprints: List<String>, ids: List<String>): List<LocalAudioEntity>
}
