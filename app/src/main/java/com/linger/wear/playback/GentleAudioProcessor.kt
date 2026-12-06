package com.linger.wear.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sign

class GentleAudioProcessor : BaseAudioProcessor() {
    private data class FadeWindow(val startMs: Long, val endMs: Long)

    @Volatile private var softTarget = 0f
    @Volatile private var fadeWindow: FadeWindow? = null
    private var softAmount = 0f
    private var lowPass = FloatArray(0)
    private var pcm16Scratch = ShortArray(0)
    private var reverbShort = FloatArray(0)
    private var reverbLong = FloatArray(0)
    private var reverbIndex = 0
    private var reverbShortFrames = 0
    private var reverbLongFrames = 0

    fun setSoftListening(enabled: Boolean) {
        softTarget = if (enabled) 1f else 0f
    }

    fun setFadeWindow(startMs: Long, endMs: Long) {
        fadeWindow = if (startMs > 0L && endMs > startMs) FadeWindow(startMs, endMs) else null
    }

    override fun onConfigure(format: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        when (format.encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT -> format
            else -> AudioProcessor.AudioFormat.NOT_SET
        }

    override fun queueInput(input: ByteBuffer) {
        if (!input.hasRemaining()) return
        val bytes = input.remaining()
        val output = replaceOutputBuffer(bytes)
        val fraction = fadeWindow?.let { window ->
            val elapsed = (System.currentTimeMillis() - window.startMs).coerceAtLeast(0L)
            (elapsed.toFloat() / (window.endMs - window.startMs).toFloat()).coerceAtMost(1f)
        } ?: 0f
        val target = softTarget
        if (target != softAmount) {
            val frames = bytes / inputAudioFormat.bytesPerFrame
            val step = frames.toFloat() / (inputAudioFormat.sampleRate * 2f)
            val difference = target - softAmount
            softAmount = if (abs(difference) <= step) target else softAmount + difference.sign * step
        }
        if (softAmount <= 0.0001f && fraction <= 0.0001f) {
            output.put(input)
            output.flip()
            return
        }

        val amount = maxOf(softAmount, fraction)
        val shelfMix = amount * 0.68f
        val compressorMix = amount * 0.9f
        val makeupGain = 1f + softAmount
        val headroom = softAmount * 0.18f
        val knee = 1f - headroom
        val gain = 1f - fraction * fraction
        val wet = fraction * 0.32f
        val hasReverb = wet > 0f
        val shortGain = 0.42f * wet
        val longGain = 0.24f * wet
        val channels = inputAudioFormat.channelCount
        val floatPcm = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val frames = bytes / inputAudioFormat.bytesPerFrame
        val dryMix = 1f - shelfMix
        if (!floatPcm && fraction == 0f) {
            val samples = frames * channels
            if (pcm16Scratch.size < samples) pcm16Scratch = ShortArray(samples)
            val pcm = pcm16Scratch
            input.asShortBuffer().get(pcm, 0, samples)
            var index = 0
            repeat(frames) {
                for (channel in 0 until channels) {
                    val sample = pcm[index].toFloat() / 32768f
                    val value = shapeSample(sample, channel, dryMix, shelfMix, compressorMix, makeupGain, headroom, knee)
                    pcm[index++] = toPcm16(value)
                }
            }
            input.position(input.position() + samples * Short.SIZE_BYTES)
            output.asShortBuffer().put(pcm, 0, samples)
            output.position(samples * Short.SIZE_BYTES)
            output.put(input)
            output.flip()
            return
        }
        if (hasReverb && reverbShort.isEmpty()) {
            reverbShort = FloatArray(reverbLongFrames * channels)
            reverbLong = FloatArray(reverbLongFrames * channels)
        }
        repeat(frames) {
            val writeOffset: Int
            val shortOffset: Int
            if (hasReverb) {
                writeOffset = reverbIndex * channels
                var shortFrame = reverbIndex - reverbShortFrames
                if (shortFrame < 0) shortFrame += reverbLongFrames
                shortOffset = shortFrame * channels
            } else {
                writeOffset = 0
                shortOffset = 0
            }
            for (channel in 0 until channels) {
                val sample = if (floatPcm) input.float else input.short.toFloat() / 32768f
                var value = shapeSample(sample, channel, dryMix, shelfMix, compressorMix, makeupGain, headroom, knee)
                if (hasReverb) {
                    val writeIndex = writeOffset + channel
                    val delayedShort = reverbShort[shortOffset + channel]
                    val delayedLong = reverbLong[writeIndex]
                    val reverberated = value + delayedShort * shortGain + delayedLong * longGain
                    reverbShort[writeIndex] = (value + delayedLong * 0.16f).coerceIn(-1f, 1f)
                    reverbLong[writeIndex] = (value + delayedShort * 0.12f).coerceIn(-1f, 1f)
                    value = reverberated
                }
                val processed = value * gain
                if (floatPcm) output.putFloat(processed.coerceIn(-1f, 1f))
                else output.putShort(toPcm16(processed))
            }
            if (hasReverb && ++reverbIndex == reverbLongFrames) reverbIndex = 0
        }
        output.put(input)
        output.flip()
    }

    @Suppress("NOTHING_TO_INLINE")  
    private inline fun shapeSample(
        sample: Float,
        channel: Int,
        dryMix: Float,
        shelfMix: Float,
        compressorMix: Float,
        makeupGain: Float,
        headroom: Float,
        knee: Float,
    ): Float {
        val previous = lowPass[channel]
        val filtered = previous + 0.012f * (sample - previous)
        lowPass[channel] = filtered
        var value = sample * dryMix + filtered * shelfMix
        val level = abs(value)
        if (level > 0.66f) {
            val compressed = 0.66f + (level - 0.66f) / 3.0f
            value += (sign(value) * compressed - value) * compressorMix
        }
        value *= makeupGain
        if (headroom > 0f) {
            val peak = abs(value)
            if (peak > knee) {
                val excess = peak - knee
                value = value.sign * (knee + headroom * (excess / (headroom + excess)))
            }
        }
        return value
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun toPcm16(value: Float): Short = (value.coerceIn(-1f, 1f) * 32767f).toInt().toShort()

    override fun onFlush() {
        val channels = if (isActive) inputAudioFormat.channelCount else 0
        val rate = if (isActive) inputAudioFormat.sampleRate else 0
        val longFrames = (rate * 0.23f).toInt()
        if (lowPass.size == channels) lowPass.fill(0f) else lowPass = FloatArray(channels)
        if (reverbLongFrames == longFrames && reverbLong.size == longFrames * channels) {
            reverbShort.fill(0f)
            reverbLong.fill(0f)
        } else {
            reverbShort = FloatArray(0)
            reverbLong = FloatArray(0)
        }
        reverbIndex = 0
        reverbShortFrames = (rate * 0.11f).toInt().coerceAtLeast(1)
        reverbLongFrames = longFrames.coerceAtLeast(1)
    }

    override fun onReset() {
        softAmount = 0f
        pcm16Scratch = ShortArray(0)
        onFlush()
    }
}
