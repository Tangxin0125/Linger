package com.linger.wear.data.storage

import android.content.Context
import android.net.Uri
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

internal data class LocalAudioFileStats(
    val audioBytes: Long? = null,
    val durationUs: Long? = null,
    val bitRateBps: Long? = null,
    val bitDepth: Int? = null,
) {
    companion object {
        fun read(context: Context, path: String, format: String?, size: Long?): LocalAudioFileStats? {
            if (format != "flac" && format != "mp3" && format != "wav") return null
            val uri = Uri.parse(path)
            fun parse(channel: FileChannel, start: Long, length: Long): LocalAudioFileStats? {
                val header = Header(channel, start, length)
                return when (format) {
                    "flac" -> header.flac()
                    "mp3" -> header.mp3()
                    else -> header.wav()
                }
            }
            return runCatching {
                if (uri.scheme == "content") {
                    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
                        asset.createInputStream().use { stream ->
                            val start = asset.startOffset
                            val length = asset.length.takeIf { it > 0 } ?: size ?: (stream.channel.size() - start)
                            parse(stream.channel, start, length)
                        }
                    }
                } else {
                    FileInputStream(if (uri.scheme == "file") uri.path ?: path else path).use { stream ->
                        parse(stream.channel, 0, stream.channel.size())
                    }
                }
            }.getOrNull()
        }
    }
}

private class Header(private val channel: FileChannel, private val start: Long, private val length: Long) {
    private val buffer = ByteBuffer.allocate(34).order(ByteOrder.LITTLE_ENDIAN)

    private fun read(offset: Long, count: Int): Boolean {
        if (offset < 0 || offset > length - count) return false
        buffer.clear()
        buffer.limit(count)
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, start + offset + buffer.position()) <= 0) return false
        }
        return true
    }

    private fun u8(index: Int): Int = buffer.get(index).toInt() and 0xff
    private fun u16(index: Int): Int = buffer.getShort(index).toInt() and 0xffff
    private fun u32(index: Int): Long = buffer.getInt(index).toLong() and 0xffffffffL
    private fun matches(offset: Int, magic: String): Boolean = magic.indices.all { u8(offset + it) == magic[it].code }

    private fun afterId3(): Long {
        var offset = 0L
        repeat(8) {
            if (!read(offset, 10) || !matches(0, "ID3")) return offset
            var size = 0
            for (index in 6..9) {
                val byte = u8(index)
                if (byte > 0x7f) return offset
                size = (size shl 7) or byte
            }
            val footer = if (u8(3) == 4 && u8(5) and 0x10 != 0) 10 else 0
            offset += 10L + size + footer
        }
        return offset
    }

    private fun audioEnd(): Long = if (read(length - 128, 3) && matches(0, "TAG")) length - 128 else length

    fun mp3(): LocalAudioFileStats? {
        val first = afterId3()
        val bytes = (audioEnd() - first).takeIf { it > 0 } ?: return null
        return LocalAudioFileStats(audioBytes = bytes)
    }

    fun flac(): LocalAudioFileStats? {
        var offset = afterId3()
        if (!read(offset, 8) || !matches(0, "fLaC") || u8(4) and 0x7f != 0) return null
        var last = u8(4) and 0x80 != 0
        if (u8(5) != 0 || u8(6) != 0 || u8(7) != 34 || !read(offset + 8, 34)) return null
        val sampleRate = (u8(10) shl 12) or (u8(11) shl 4) or (u8(12) ushr 4)
        val bitDepth = ((((u8(12) and 1) shl 4) or (u8(13) ushr 4)) + 1).takeIf { it in 4..32 }
        var samples = (u8(13) and 0x0f).toLong()
        for (index in 14..17) samples = (samples shl 8) or u8(index).toLong()
        val duration = if (sampleRate > 0 && samples > 0) samples * 1_000_000 / sampleRate else null
        offset += 42
        var remainingBlocks = 128
        while (!last && remainingBlocks-- > 0 && read(offset, 4)) {
            last = u8(0) and 0x80 != 0
            offset += 4L + ((u8(1) shl 16) or (u8(2) shl 8) or u8(3))
        }
        return LocalAudioFileStats(
            audioBytes = if (last) (audioEnd() - offset).takeIf { it > 0 } else null,
            durationUs = duration,
            bitDepth = bitDepth,
        )
    }

    fun wav(): LocalAudioFileStats? {
        if (!read(0, 12) || !matches(0, "RIFF") || !matches(8, "WAVE")) return null
        val end = minOf(length, u32(4) + 8)
        var offset = 12L
        repeat(128) {
            if (offset > end - 8 || !read(offset, 8)) return null
            val size = u32(4)
            if (size > end - offset - 8) return null
            if (matches(0, "fmt ")) {
                if (size < 16 || !read(offset + 8, minOf(size, 26L).toInt())) return null
                val encoding = u16(0)
                val subFormat = if (encoding == 0xfffe && size >= 40 && u16(16) >= 22) u16(24) else encoding
                if (subFormat != 1 && subFormat != 3) return null  
                val bits = u16(14)
                val validBits = if (encoding == 0xfffe) u16(18).takeIf { it in 1..bits } else null
                return LocalAudioFileStats(
                    bitRateBps = (u32(4) * 8 * u16(12)).takeIf { it > 0 },  
                    bitDepth = validBits ?: bits.takeIf { it in 1..64 },
                )
            }
            offset += 8 + size + (size and 1)
        }
        return null
    }
}
