package com.linger.wear.playback

import android.net.Uri
import com.linger.wear.data.db.CacheFileVersion
import com.linger.wear.data.db.LocalAudioEntity
import com.linger.wear.data.db.cacheFileVersion
import java.io.File

object PlaybackLocalIndex {
    private data class Index(
        val fingerprints: Map<String, LocalAudioEntity> = emptyMap(),
        val songIds: Map<String, List<LocalAudioEntity>> = emptyMap(),
    )

    @Volatile private var index = Index()
    @Volatile private var rejected = emptySet<CacheFileVersion>()

    @Synchronized
    fun replace(records: List<LocalAudioEntity>) {
        if (rejected.isNotEmpty()) rejected = rejected.intersect(records.mapTo(HashSet()) { it.cacheFileVersion() })
        val previous = index.fingerprints
        if (records.size == previous.size) {
            val prior = previous.values.iterator()
            if (records.all { record -> record.samePlaybackRecord(prior.next()) }) return
        }
        index = Index(records.associateBy { it.fingerprint }, records.groupBy { it.songId })
    }

    private fun LocalAudioEntity.samePlaybackRecord(other: LocalAudioEntity): Boolean =
        fingerprint == other.fingerprint && filePath == other.filePath && completedAt == other.completedAt &&
            size == other.size && songId == other.songId && kind == other.kind && source == other.source &&
            effectiveBitrate == other.effectiveBitrate && lossless == other.lossless &&
            qualityEncoded == other.qualityEncoded && format == other.format

    internal fun reject(record: LocalAudioEntity) = rejectVersions(listOf(record.cacheFileVersion()))

    @Synchronized
    internal fun rejectVersions(versions: List<CacheFileVersion>) {
        if (versions.isNotEmpty()) rejected = rejected + versions
    }

    @Synchronized
    fun clear() {
        index = Index()
        rejected = emptySet()
    }

    internal fun isRejected(record: LocalAudioEntity): Boolean =
        rejected.isNotEmpty() && record.cacheFileVersion() in rejected

    fun resolve(fingerprint: String?, songId: String?): LocalAudioEntity? {
        val current = index
        val versions = rejected
        fun LocalAudioEntity.usable() = (versions.isEmpty() || cacheFileVersion() !in versions) && isPresent(filePath, size)
        val candidates = songId?.let(current.songIds::get)
        var newest: LocalAudioEntity? = null
        candidates?.forEach { candidate ->
            if (candidate.completedAt >= (newest?.completedAt ?: 0L) && candidate.usable()) newest = candidate
        }
        return newest ?: fingerprint?.let(current.fingerprints::get)?.takeIf { it.usable() }
    }

    fun isPresent(path: String, size: Long): Boolean {
        val uri = localUri(path) ?: return false
        if (uri.scheme != "file") return true
        val file = File(uri.path ?: return false)
        return file.isFile && file.canRead() && (size <= 0L || file.length() == size)
    }

    fun localUri(path: String): Uri? {
        val uri = Uri.parse(path)
        return when (uri.scheme) {
            "content" -> uri.takeIf { !it.authority.isNullOrBlank() }
            "file" -> uri.takeIf { it.path?.let { p -> File(p).isAbsolute } == true }
            null -> File(path).takeIf { it.isAbsolute }?.let(Uri::fromFile)
            else -> null
        }
    }

    internal fun LocalAudioEntity.sameVersion(other: LocalAudioEntity): Boolean =
        fingerprint == other.fingerprint && filePath == other.filePath && completedAt == other.completedAt
}
