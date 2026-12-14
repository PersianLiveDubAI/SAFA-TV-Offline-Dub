package com.safatv.offlinedub

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.max

/** Non-blocking PCM tap placed in ExoPlayer's decoded audio path. */
object PlayerAudioTap {
    private val listeners = CopyOnWriteArrayList<(ShortArray) -> Unit>()

    fun addListener(listener: (ShortArray) -> Unit) { listeners.add(listener) }
    fun removeListener(listener: (ShortArray) -> Unit) { listeners.remove(listener) }
    internal fun publish(samples: ShortArray) {
        if (listeners.isEmpty() || samples.isEmpty()) return
        listeners.forEach { callback -> runCatching { callback(samples) } }
    }
    internal fun hasListeners(): Boolean = listeners.isNotEmpty()
}

@UnstableApi
class PlayerPcmTapProcessor : AudioProcessor {
    private var inputFormat = AudioProcessor.AudioFormat.NOT_SET
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var ended = false
    private var resamplePosition = 0.0

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        inputFormat = inputAudioFormat
        resamplePosition = 0.0
        return inputAudioFormat
    }

    override fun isActive(): Boolean = inputFormat != AudioProcessor.AudioFormat.NOT_SET &&
        inputFormat.sampleRate > 0 && inputFormat.channelCount > 0 && inputFormat.encoding == C.ENCODING_PCM_16BIT

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val duplicate = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val channels = max(1, inputFormat.channelCount)
        val basePosition = duplicate.position()
        val frames = duplicate.remaining() / (2 * channels)
        if (frames > 0 && PlayerAudioTap.hasListeners()) {
            val ratio = inputFormat.sampleRate.toDouble() / 16000.0
            val mono = ShortArray((frames / ratio + 2).toInt().coerceAtLeast(1))
            var out = 0
            while (resamplePosition < frames && out < mono.size) {
                val frame = resamplePosition.toInt().coerceIn(0, frames - 1)
                var sum = 0
                repeat(channels) { sum += duplicate.getShort(basePosition + (frame * channels + it) * 2).toInt() }
                mono[out++] = (sum / channels).toShort()
                resamplePosition += ratio
            }
            resamplePosition -= frames
            if (out > 0) PlayerAudioTap.publish(if (out == mono.size) mono else mono.copyOf(out))
        }
        // AudioProcessor must consume the input buffer. Return a duplicate to the sink
        // while advancing the original, otherwise ExoPlayer can stall on this processor.
        val passthrough = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        inputBuffer.position(inputBuffer.limit())
        outputBuffer = passthrough
    }

    override fun getOutput(): ByteBuffer {
        val result = outputBuffer
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return result
    }
    override fun queueEndOfStream() { ended = true }
    override fun isEnded(): Boolean = ended && !outputBuffer.hasRemaining()
    override fun flush() { outputBuffer = AudioProcessor.EMPTY_BUFFER; ended = false; resamplePosition = 0.0 }
    override fun reset() { flush(); inputFormat = AudioProcessor.AudioFormat.NOT_SET }
}
