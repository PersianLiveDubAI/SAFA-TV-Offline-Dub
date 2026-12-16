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
        val length: Int,
        val sampleRate: Int,
        val channels: Int,
        val encoding: Int
    )

    private val listeners = CopyOnWriteArrayList<(ShortArray) -> Unit>()
    private val queue = ArrayBlockingQueue<PcmChunk>(16)
    // Reuse PCM buffers so the player's render thread does not allocate a new array per block.
    private val bufferPool = ArrayBlockingQueue<ByteArray>(24)
    @Volatile private var workerStarted = false

    fun addListener(listener: (ShortArray) -> Unit) { listeners.add(listener) }
    fun removeListener(listener: (ShortArray) -> Unit) {
        listeners.remove(listener)
        if (listeners.isEmpty()) {
            while (true) recycle(queue.poll() ?: break)
        }
    }
    internal fun hasListeners(): Boolean = listeners.isNotEmpty()

    private fun acquireBuffer(required: Int): ByteArray {
        // PCM block sizes are normally stable; a single non-blocking pool read keeps
        // the ExoPlayer render thread free of queue scans and unnecessary lock traffic.
        val candidate = bufferPool.poll()
        if (candidate == null) return ByteArray(required)
        if (candidate.size >= required) return candidate
        bufferPool.offer(candidate)
        return ByteArray(required)
    }

    private fun recycle(chunk: PcmChunk?) {
        if (chunk != null && chunk.bytes.size <= 256 * 1024) bufferPool.offer(chunk.bytes)
    }

    /**
     * Copies only the current PCM block on the render thread. Downmixing and resampling
     * are deferred to a bounded worker queue; stale observation blocks are dropped under load.
     * The original PCM is passed through unchanged by PlayerPcmTapProcessor below.
     */
    internal fun enqueuePcm(buffer: ByteBuffer, sampleRate: Int, channels: Int, encoding: Int) {
        if (listeners.isEmpty() || !buffer.hasRemaining() || sampleRate <= 0 || channels <= 0) return
        if (encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT) return
        val source = buffer.duplicate()
        val length = source.remaining()
        val bytes = acquireBuffer(length)
        source.get(bytes, 0, length)
        val chunk = PcmChunk(bytes, length, sampleRate, channels, encoding)
        if (!queue.offer(chunk)) {
            recycle(queue.poll())
            if (!queue.offer(chunk)) recycle(chunk)
        }
        startWorker()
    }

    @Synchronized private fun startWorker() {
        if (workerStarted) return
        workerStarted = true
        Thread({
            var lastRate = -1
            var lastChannels = -1
            var lastEncoding = -1
            var position = 0.0
            while (true) {
                val chunk = try { queue.take() } catch (_: InterruptedException) { continue }
                try {
                    if (listeners.isEmpty()) continue
                    if (chunk.sampleRate != lastRate || chunk.channels != lastChannels || chunk.encoding != lastEncoding) {
                        lastRate = chunk.sampleRate
                        lastChannels = chunk.channels
                        lastEncoding = chunk.encoding
                        position = 0.0
                    }
                    val input = ByteBuffer.wrap(chunk.bytes, 0, chunk.length).order(ByteOrder.LITTLE_ENDIAN)
                    val channels = max(1, chunk.channels)
                    val bytesPerSample = if (chunk.encoding == C.ENCODING_PCM_FLOAT) 4 else 2
                    val frames = chunk.length / (bytesPerSample * channels)
                    if (frames <= 0) continue
                    val ratio = chunk.sampleRate.toDouble() / 16000.0
                    val mono = ShortArray((frames / ratio + 3).toInt().coerceAtLeast(1))
                    var out = 0
                    while (position < frames && out < mono.size) {
                        val frame0 = position.toInt().coerceIn(0, frames - 1)
                        val frame1 = (frame0 + 1).coerceAtMost(frames - 1)
                        val fraction = (position - frame0).toFloat()
                        var sum = 0f
                        repeat(channels) { channel ->
                            val offset0 = (frame0 * channels + channel) * bytesPerSample
                            val offset1 = (frame1 * channels + channel) * bytesPerSample
                            val a = if (chunk.encoding == C.ENCODING_PCM_FLOAT)
                                input.getFloat(offset0).coerceIn(-1f, 1f) * 32767f
                            else input.getShort(offset0).toFloat()
                            val b = if (chunk.encoding == C.ENCODING_PCM_FLOAT)
                                input.getFloat(offset1).coerceIn(-1f, 1f) * 32767f
                            else input.getShort(offset1).toFloat()
                            sum += a + (b - a) * fraction
                        }
                        mono[out++] = (sum / channels).toInt().coerceIn(-32768, 32767).toShort()
                        position += ratio
                    }
                    position -= frames
                    if (out > 0) {
                        val samples = if (out == mono.size) mono else mono.copyOf(out)
                        listeners.forEach { callback -> runCatching { callback(samples) } }
                    }
                } catch (_: Exception) {
                    // A malformed block must never terminate audio capture.
                } finally {
                    recycle(chunk)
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
        (inputFormat.encoding == C.ENCODING_PCM_16BIT || inputFormat.encoding == C.ENCODING_PCM_FLOAT)

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        if (PlayerAudioTap.hasListeners()) {
            PlayerAudioTap.enqueuePcm(inputBuffer, inputFormat.sampleRate, inputFormat.channelCount, inputFormat.encoding)
        }
        // Zero-copy pass-through: avoid allocating/copying a new direct buffer on
        // ExoPlayer's real-time audio thread. The slice has independent position/limit
        // while preserving the original decoded PCM bytes for the downstream AudioSink.
        outputBuffer = inputBuffer.slice().order(inputBuffer.order())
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
