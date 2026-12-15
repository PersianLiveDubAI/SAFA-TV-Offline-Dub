package com.safatv.offlinedub

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.max

/** PCM observers are always called from a dedicated worker, never ExoPlayer's audio thread. */
object PlayerAudioTap {
    private data class PcmChunk(
        val bytes: ByteArray,
        val sampleRate: Int,
        val channels: Int
    )

    private val listeners = CopyOnWriteArrayList<(ShortArray) -> Unit>()
    private val queue = ArrayBlockingQueue<PcmChunk>(8)
    @Volatile private var workerStarted = false

    fun addListener(listener: (ShortArray) -> Unit) { listeners.add(listener) }
    fun removeListener(listener: (ShortArray) -> Unit) {
        listeners.remove(listener)
        if (listeners.isEmpty()) queue.clear()
    }
    internal fun hasListeners(): Boolean = listeners.isNotEmpty()

    /**
     * Copies only the current PCM block on the render thread. Downmixing and resampling
     * are deferred to a bounded worker queue; stale blocks are dropped under CPU pressure.
     */
    internal fun enqueuePcm(buffer: ByteBuffer, sampleRate: Int, channels: Int) {
        if (listeners.isEmpty() || !buffer.hasRemaining() || sampleRate <= 0 || channels <= 0) return
        val source = buffer.duplicate()
        val bytes = ByteArray(source.remaining())
        source.get(bytes)
        val chunk = PcmChunk(bytes, sampleRate, channels)
        if (!queue.offer(chunk)) {
            queue.poll()
            queue.offer(chunk)
        }
        startWorker()
    }

    @Synchronized private fun startWorker() {
        if (workerStarted) return
        workerStarted = true
        Thread({
            var lastRate = -1
            var position = 0.0
            while (true) {
                try {
                    val chunk = queue.take()
                    if (listeners.isEmpty()) continue
                    if (chunk.sampleRate != lastRate) {
                        lastRate = chunk.sampleRate
                        position = 0.0
                    }
                    val input = ByteBuffer.wrap(chunk.bytes).order(ByteOrder.LITTLE_ENDIAN)
                    val channels = max(1, chunk.channels)
                    val frames = input.remaining() / (2 * channels)
                    if (frames <= 0) continue
                    val ratio = chunk.sampleRate.toDouble() / 16000.0
                    val mono = ShortArray((frames / ratio + 2).toInt().coerceAtLeast(1))
                    var out = 0
                    while (position < frames && out < mono.size) {
                        val frame = position.toInt().coerceIn(0, frames - 1)
                        var sum = 0
                        repeat(channels) { sum += input.getShort((frame * channels + it) * 2).toInt() }
                        mono[out++] = (sum / channels).toShort()
                        position += ratio
                    }
                    position -= frames
                    if (out > 0) {
                        val samples = if (out == mono.size) mono else mono.copyOf(out)
                        listeners.forEach { callback -> runCatching { callback(samples) } }
                    }
                } catch (_: InterruptedException) {
                    // This singleton worker is process-scoped; continue if interrupted.
                } catch (_: Exception) {
                    // A malformed block must never terminate audio capture.
                }
            }
        }, "Safa-PCM-Tap").apply { isDaemon = true; start() }
    }
}

@UnstableApi
class PlayerPcmTapProcessor : AudioProcessor {
    private var inputFormat = AudioProcessor.AudioFormat.NOT_SET
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var ended = false

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        inputFormat = inputAudioFormat
        return inputAudioFormat
    }

    override fun isActive(): Boolean = inputFormat != AudioProcessor.AudioFormat.NOT_SET &&
        inputFormat.sampleRate > 0 && inputFormat.channelCount > 0 &&
        inputFormat.encoding == C.ENCODING_PCM_16BIT

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        if (PlayerAudioTap.hasListeners()) {
            PlayerAudioTap.enqueuePcm(inputBuffer, inputFormat.sampleRate, inputFormat.channelCount)
        }
        // Keep the original decoded PCM unchanged for the audio sink.
        outputBuffer = inputBuffer.duplicate()
        inputBuffer.position(inputBuffer.limit())
    }

    override fun getOutput(): ByteBuffer {
        val result = outputBuffer
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return result
    }

    override fun queueEndOfStream() { ended = true }
    override fun isEnded(): Boolean = ended && !outputBuffer.hasRemaining()
    override fun flush() { outputBuffer = AudioProcessor.EMPTY_BUFFER; ended = false }
    override fun reset() { flush(); inputFormat = AudioProcessor.AudioFormat.NOT_SET }
}
