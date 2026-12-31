package com.safatv.offlinedub

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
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
    // A short bounded queue absorbs normal scheduling jitter without allowing the
    // dubbing pipeline to build up seconds of stale live-TV audio.
    private val queue = ArrayBlockingQueue<PcmChunk>(64)
    private val bufferPool = ArrayBlockingQueue<ByteArray>(64)
    private val receivedChunks = AtomicLong(0)
    private val droppedChunks = AtomicLong(0)
    private val deliveredSamples = AtomicLong(0)
    @Volatile private var workerStarted = false

    fun addListener(listener: (ShortArray) -> Unit) { listeners.addIfAbsent(listener) }
    fun removeListener(listener: (ShortArray) -> Unit) {
        listeners.remove(listener)
        if (listeners.isEmpty()) {
            while (true) recycle(queue.poll() ?: break)
        }
    }
    internal fun hasListeners(): Boolean = listeners.isNotEmpty()

    /** Number of PCM blocks observed from ExoPlayer since process start. */
    fun capturedChunkCount(): Long = receivedChunks.get()

    private fun acquireBuffer(required: Int): ByteArray {
        val candidate = bufferPool.poll() ?: return ByteArray(required)
        return if (candidate.size >= required) candidate else ByteArray(required).also { bufferPool.offer(candidate) }
    }

    private fun recycle(chunk: PcmChunk?) {
        if (chunk != null && chunk.bytes.size <= 256 * 1024) bufferPool.offer(chunk.bytes)
    }

    private fun bytesPerSample(encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_8BIT -> 1
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
        else -> 0
    }

    /** Copies the current PCM block; never blocks ExoPlayer's render thread. */
    internal fun enqueuePcm(buffer: ByteBuffer, sampleRate: Int, channels: Int, encoding: Int) {
        val bps = bytesPerSample(encoding)
        if (listeners.isEmpty() || !buffer.hasRemaining() || sampleRate <= 0 || channels <= 0 || bps == 0) return
        val source = buffer.duplicate()
        val length = source.remaining()
        val usableLength = length - (length % (bps * channels))
        if (usableLength <= 0) return
        val bytes = acquireBuffer(usableLength)
        source.get(bytes, 0, usableLength)
        val chunk = PcmChunk(bytes, usableLength, sampleRate, channels, encoding)
        receivedChunks.incrementAndGet()
        if (!queue.offer(chunk)) {
            recycle(queue.poll())
            droppedChunks.incrementAndGet()
            if (!queue.offer(chunk)) {
                droppedChunks.incrementAndGet()
                recycle(chunk)
            }
        }
        startWorker()
    }

    private fun readSample(input: ByteBuffer, offset: Int, encoding: Int): Float = when (encoding) {
        C.ENCODING_PCM_FLOAT -> input.getFloat(offset).coerceIn(-1f, 1f)
        C.ENCODING_PCM_8BIT -> ((input.get(offset).toInt() and 0xff) - 128) / 128f
        C.ENCODING_PCM_16BIT -> input.getShort(offset).toFloat() / 32768f
        C.ENCODING_PCM_24BIT -> {
            var value = (input.get(offset).toInt() and 0xff) or
                ((input.get(offset + 1).toInt() and 0xff) shl 8) or
                ((input.get(offset + 2).toInt() and 0xff) shl 16)
            if ((value and 0x800000) != 0) value = value or -0x1000000
            value / 8388608f
        }
        C.ENCODING_PCM_32BIT -> input.getInt(offset).toDouble().div(2147483648.0).toFloat()
        else -> 0f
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
                    val bps = bytesPerSample(chunk.encoding)
                    val frames = chunk.length / (bps * channels)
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
                            val offset0 = (frame0 * channels + channel) * bps
                            val offset1 = (frame1 * channels + channel) * bps
                            val a = readSample(input, offset0, chunk.encoding)
                            val b = readSample(input, offset1, chunk.encoding)
                            sum += a + (b - a) * fraction
                        }
                        mono[out++] = (sum / channels * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                        position += ratio
                    }
                    position -= frames
                    if (out > 0) {
                        val samples = if (out == mono.size) mono else mono.copyOf(out)
                        deliveredSamples.addAndGet(samples.size.toLong())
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

/** Receives a read-only PCM copy from Media3's TeeAudioProcessor. */
@UnstableApi
class PlayerAudioTapAudioBufferSink : TeeAudioProcessor.AudioBufferSink {
    @Volatile private var sampleRateHz: Int = 0
    @Volatile private var channelCount: Int = 0
    @Volatile private var pcmEncoding: Int = C.ENCODING_INVALID

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        this.sampleRateHz = sampleRateHz
        this.channelCount = channelCount
        this.pcmEncoding = encoding
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (sampleRateHz > 0 && channelCount > 0) {
            PlayerAudioTap.enqueuePcm(buffer, sampleRateHz, channelCount, pcmEncoding)
        }
    }
}
