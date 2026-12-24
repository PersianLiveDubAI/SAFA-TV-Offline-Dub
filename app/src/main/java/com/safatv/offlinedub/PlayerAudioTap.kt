package com.safatv.offlinedub

import android.media.*
import android.media.projection.MediaProjection
import android.os.Build
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** Captures the audible playback mix and writes it as an AAC track in a temporary MP4. */
internal class PlaybackAudioMp4Capture(
    private val projection: MediaProjection,
    private val output: File
) {
    private val running = AtomicBoolean(false)
    private var record: AudioRecord? = null
    private var worker: Thread? = null
    @Volatile private var failure: Throwable? = null

    fun start() {
        check(Build.VERSION.SDK_INT >= 29) { "ضبط صدای پخش به Android 10 یا بالاتر نیاز دارد." }
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .addMatchingUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBytes = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(16_384)
        val audioRecord = AudioRecord.Builder().setAudioFormat(format)
            .setBufferSizeInBytes(minBytes * 2).setAudioPlaybackCaptureConfig(config).build()
        check(audioRecord.state == AudioRecord.STATE_INITIALIZED) { "ضبط صدای خروجی راه‌اندازی نشد." }
        output.parentFile?.mkdirs()
        record = audioRecord
        running.set(true)
        audioRecord.startRecording()
        worker = Thread({ encodeLoop(audioRecord, minBytes) }, "Safa-AAC-Capture").apply {
            isDaemon = true
            start()
        }
    }

    private fun encodeLoop(ar: AudioRecord, bufferBytes: Int) {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var track = -1
        var totalFrames = 0L
        try {
            val mime = MediaFormat.MIMETYPE_AUDIO_AAC
            val encFormat = MediaFormat.createAudioFormat(mime, SAMPLE_RATE, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, bufferBytes)
            }
            codec = MediaCodec.createEncoderByType(mime)
            codec.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val info = MediaCodec.BufferInfo()
            // Small PCM chunks fit even on hardware AAC encoders with small input buffers.
            val pcm = ByteArray(4096)
            var inputEnded = false
            var outputEnded = false
            while (!outputEnded) {
                if (running.get()) {
                    val count = ar.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
                    if (count > 0) {
                        val usable = count - count % 4
                        val inputIndex = codec.dequeueInputBuffer(10_000)
                        if (inputIndex >= 0) {
                            val input = codec.getInputBuffer(inputIndex)!!
                            input.clear(); input.put(pcm, 0, usable)
                            val frames = usable / 4
                            val pts = totalFrames * 1_000_000L / SAMPLE_RATE
                            codec.queueInputBuffer(inputIndex, 0, usable, pts, 0)
                            totalFrames += frames
                        }
                    }
                } else if (!inputEnded) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val pts = totalFrames * 1_000_000L / SAMPLE_RATE
                        codec.queueInputBuffer(inputIndex, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEnded = true
                    }
                }
                while (true) {
                    val outIndex = codec.dequeueOutputBuffer(info, 0)
                    when {
                        outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            check(!muxerStarted)
                            track = muxer.addTrack(codec.outputFormat)
                            muxer.start(); muxerStarted = true
                        }
                        outIndex >= 0 -> {
                            val data = codec.getOutputBuffer(outIndex)
                            if (data != null && info.size > 0 && muxerStarted &&
                                (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                data.position(info.offset); data.limit(info.offset + info.size)
                                muxer.writeSampleData(track, data, info)
                            }
                            val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            codec.releaseOutputBuffer(outIndex, false)
                            if (eos) outputEnded = true
                        }
                    }
                }
            }
            if (!muxerStarted) throw IllegalStateException("صدای قابل ضبط دریافت نشد.")
        } catch (t: Throwable) {
            failure = t
        } finally {
            runCatching { ar.stop() }; runCatching { ar.release() }
            runCatching { codec?.stop() }; runCatching { codec?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            if (failure != null || !output.exists() || output.length() == 0L) output.delete()
        }
    }

    fun stop() {
        running.set(false)
        try { worker?.join(5000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        if (worker?.isAlive == true) { record?.let { runCatching { it.stop() } }; worker?.join(1000) }
        record = null
        worker = null
    }

    companion object { private const val SAMPLE_RATE = 48_000 }
}
