package com.linger.wear.data.storage

import com.linger.wear.core.model.Song
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class AudioTagException(message: String) : IOException(message)

internal object AudioTagWriter {
    private const val MAX_TAG = 24 * 1024 * 1024

    fun supports(format: String) = format in setOf("mp3", "flac")

    fun write(source: File, destination: File, format: String, jpeg500: ByteArray, song: Song, check: () -> Unit) {
        if (!supports(format)) bad("此音频格式暂不支持嵌入封面：$format")
        if (jpeg500.size < 4 || jpeg500.size > MAX_TAG || jpeg500[0] != 0xff.toByte() || jpeg500[1] != 0xd8.toByte()) {
            bad("500×500 封面无效")
        }
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(jpeg500, 0, jpeg500.size, bounds)
        if (bounds.outWidth != 500 || bounds.outHeight != 500) bad("封面不是 500×500")
        source.inputStream().buffered().use { input ->
            FileOutputStream(destination).use { file ->
                val output = file.buffered()
                when (format) {
                    "mp3" -> mp3(input, output, jpeg500, song)
                    "flac" -> flac(input, output, jpeg500, song, check)
                }
                copy(input, output, check)
                output.flush()
            }
        }
    }

    private fun mp3(input: InputStream, output: OutputStream, jpeg: ByteArray, song: Song) {
        input.mark(10)
        val header = input.readNBytes(10)
        val hasTag = header.size == 10 && header.text(0, 3) == "ID3"
        val version = if (hasTag) header.u(3) else 3
        val frames = ByteArrayOutputStream()
        val existing = mutableSetOf<String>()
        if (hasTag) {
            if (version !in 3..4 || header.u(5) != 0) bad("此 MP3 的 ID3 标签版本或扩展暂不支持")
            val size = syncSize(header, 6)
            if (size > MAX_TAG) bad("MP3 标签过大")
            val tag = input.exact(size)
            var offset = 0
            while (offset < tag.size) {
                if (tag[offset] == 0.toByte()) {
                    if ((offset until tag.size).any { tag[it] != 0.toByte() }) bad("MP3 标签填充损坏")
                    break
                }
                if (tag.size - offset < 10) bad("MP3 标签不完整")
                val id = tag.text(offset, 4)
                if (id.any { it !in 'A'..'Z' && it !in '0'..'9' }) bad("MP3 标签名称无效")
                val length = if (version == 4) syncSize(tag, offset + 4) else intSize(tag, offset + 4)
                if (length <= 0 || length > tag.size - offset - 10) bad("MP3 标签长度无效")
                val start = offset + 10
                val end = start + length
                val replaceFront = if (id == "APIC") {
                    val flags = tag.u(offset + 9)
                    val supported = if (version == 4) flags and 0x40.inv() == 0 else flags == 0
                    if (!supported) bad("此 MP3 封面标签使用不支持的扩展")
                    val separator = (start + 1 until end).firstOrNull { tag[it] == 0.toByte() }
                        ?: bad("MP3 封面标签损坏")
                    if (separator + 1 >= end) bad("MP3 封面标签损坏")
                    tag.u(separator + 1) == 3
                } else false
                if (!replaceFront) frames.write(tag, offset, end - offset)
                existing += id
                offset = end
            }
        } else {
            input.reset()
        }
        val apic = byteArrayOf(0) + "image/jpeg".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 3, 0) + jpeg
        val leading = ByteArrayOutputStream().apply { frame(this, version, "APIC", apic) }
        val values = listOf(
            "TIT2" to song.title, "TPE1" to song.artist, "TPE2" to song.albumArtist,
            "TALB" to song.album, "TCON" to song.genre, "TRCK" to song.track?.toString(),
            "TPOS" to song.discNumber?.toString(),
            (if (version == 4) "TDRC" else "TYER") to song.year?.toString(),
        )
        for ((id, value) in values) {
            if (value.isNullOrBlank() || id in existing || (id in setOf("TDRC", "TYER") && existing.any { it in setOf("TDRC", "TYER") })) continue
            val encoded = if (version == 4) byteArrayOf(3) + value.toByteArray(Charsets.UTF_8)
                else byteArrayOf(1) + value.toByteArray(Charsets.UTF_16)
            frame(frames, version, id, encoded)
        }
        output.write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), version.toByte(), 0, 0))
        output.write(syncBytes(leading.size() + frames.size()))
        leading.writeTo(output)
        frames.writeTo(output)
    }

    private fun frame(output: OutputStream, version: Int, id: String, bytes: ByteArray) {
        output.write(id.toByteArray(Charsets.US_ASCII))
        output.write(if (version == 4) syncBytes(bytes.size) else ByteBuffer.allocate(4).putInt(bytes.size).array())
        output.write(byteArrayOf(0, 0))
        output.write(bytes)
    }

    private fun flac(input: InputStream, output: OutputStream, jpeg: ByteArray, song: Song, check: () -> Unit) {
        val magic = input.exact(4)
        if (magic.text(0, 4) != "fLaC") bad("不支持带外部标签的 FLAC 文件")
        output.write(magic)
        var last = false
        var first = true
        var comment = false
        while (!last) {
            check()
            val header = input.exact(4)
            last = header.u(0) and 128 != 0
            val kind = header.u(0) and 127
            val size = (header.u(1) shl 16) or (header.u(2) shl 8) or header.u(3)
            if (first && (kind != 0 || size != 34) || kind == 127) bad("FLAC 元数据无效")
            first = false
            val bytes = input.exact(size)
            when (kind) {
                4 -> {
                    if (comment) bad("FLAC 评论区重复")
                    comment = true
                    flacBlock(output, kind, vorbisComments(bytes, song))
                }
                6 -> {
                    if (bytes.size < 4) bad("FLAC 封面块损坏")
                    if (intSize(bytes, 0) != 3) flacBlock(output, kind, bytes)
                }
                else -> flacBlock(output, kind, bytes)
            }
        }
        if (!comment) flacBlock(output, 4, vorbisComments(null, song))
        flacBlock(output, 6, flacPicture(jpeg), last = true)
    }

    private fun flacBlock(output: OutputStream, kind: Int, bytes: ByteArray, last: Boolean = false) {
        val size = bytes.size
        if (size > 0xFFFFFF) bad("FLAC 标签过大")
        output.write(byteArrayOf((kind or if (last) 128 else 0).toByte(), (size shr 16).toByte(), (size shr 8).toByte(), size.toByte()))
        output.write(bytes)
    }

    private fun flacPicture(jpeg: ByteArray): ByteArray = ByteArrayOutputStream().also { bytes ->
        val picture = DataOutputStream(bytes)
        val mime = "image/jpeg".toByteArray(Charsets.US_ASCII)
        picture.writeInt(3)
        picture.writeInt(mime.size)
        picture.write(mime)
        picture.writeInt(0)
        picture.writeInt(500)
        picture.writeInt(500)
        picture.writeInt(24)
        picture.writeInt(0)
        picture.writeInt(jpeg.size)
        picture.write(jpeg)
    }.toByteArray()

    private fun vorbisComments(previous: ByteArray?, song: Song): ByteArray {
        val tags = mutableListOf<ByteArray>()
        val vendor = if (previous == null) "Linger".toByteArray() else {
            val input = DataInputStream(ByteArrayInputStream(previous))
            val originalVendor = input.leField()
            val count = Integer.reverseBytes(input.readInt())
            if (count < 0 || count > input.available() / 4) bad("音频评论区无效")
            repeat(count) { tags += input.leField() }
            if (input.available() != 0) bad("FLAC 评论区长度无效")
            originalVendor
        }
        val keys = tags.map { it.toString(Charsets.UTF_8).substringBefore('=').uppercase() }.toSet()
        val values = listOf(
            "TITLE" to song.title, "ARTIST" to song.artist, "ALBUMARTIST" to song.albumArtist,
            "ALBUM" to song.album, "GENRE" to song.genre, "TRACKNUMBER" to song.track?.toString(),
            "DISCNUMBER" to song.discNumber?.toString(), "DATE" to song.year?.toString(),
        )
        for ((key, value) in values) {
            if (key !in keys && !(key == "DATE" && "YEAR" in keys) && !value.isNullOrBlank()) {
                tags += "$key=$value".toByteArray(Charsets.UTF_8)
            }
        }
        return ByteArrayOutputStream().also { bytes ->
            val out = DataOutputStream(bytes)
            out.writeInt(Integer.reverseBytes(vendor.size))
            out.write(vendor)
            out.writeInt(Integer.reverseBytes(tags.size))
            tags.forEach {
                out.writeInt(Integer.reverseBytes(it.size))
                out.write(it)
            }
        }.toByteArray()
    }

    private fun DataInputStream.leField(): ByteArray {
        val size = Integer.reverseBytes(readInt())
        if (size < 0 || size > available()) bad("音频评论区长度无效")
        return exact(size)
    }

    private fun InputStream.exact(size: Int): ByteArray = readNBytes(size).also {
        if (it.size != size) bad("音频标签不完整")
    }

    private fun copy(input: InputStream, output: OutputStream, check: () -> Unit) {
        val buffer = ByteArray(128 * 1024)
        while (true) {
            check()
            val size = input.read(buffer)
            if (size < 0) return
            output.write(buffer, 0, size)
        }
    }

    private fun ByteArray.u(i: Int) = this[i].toInt() and 255
    private fun ByteArray.text(i: Int, size: Int) = String(this, i, size, Charsets.US_ASCII)
    private fun syncSize(bytes: ByteArray, i: Int): Int {
        var size = 0
        for (j in i until i + 4) {
            val b = bytes.u(j)
            if (b > 127) bad("ID3 长度无效")
            size = (size shl 7) or b
        }
        return size
    }
    private fun syncBytes(size: Int) = ByteArray(4) { i -> ((size shr (7 * (3 - i))) and 127).toByte() }
    private fun intSize(bytes: ByteArray, i: Int) = ByteBuffer.wrap(bytes, i, 4).order(ByteOrder.BIG_ENDIAN).int
    private fun bad(message: String): Nothing = throw AudioTagException(message)
}
