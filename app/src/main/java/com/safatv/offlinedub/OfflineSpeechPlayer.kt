package com.safatv.offlinedub

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Reuses one streaming AudioTrack across consecutive offline TTS segments. */
internal class OfflineSpeechPlayer {
    @Volatile private var track: AudioTrack? = null
    @Volatile private var sampleRate: Int = 0

    @Synchronized
    private fun obtainTrack(rate: Int): AudioTrack {
        val existing = track
        if (existing != null && existing.state == AudioTrack.STATE_INITIALIZED && sampleRate == rate) {
            return existing
        }
        releaseTrack()
        val minBuffer = AudioTrack.getMinBufferSize(
            rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT
        )
        check(minBuffer > 0) { "اندازه بافر صدای فارسی پشتیبانی نمی‌شود." }
        val created = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuffer, rate * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        check(created.state == AudioTrack.STATE_INITIALIZED) {
            "ساخت خروجی صدای فارسی ناموفق بود."
        }
        track = created
        sampleRate = rate
        return created
    }

    suspend fun play(samples: FloatArray, rate: Int) = withContext(Dispatchers.IO) {
        if (samples.isEmpty()) return@withContext
        val output = obtainTrack(rate)
        if (output.playState != AudioTrack.PLAYSTATE_PLAYING) output.play()
        val startFrame = output.playbackHeadPosition.toLong() and 0xffffffffL
        var offset = 0
        val block = (rate / 10).coerceAtLeast(1024)
        while (offset < samples.size) {
            currentCoroutineContext().ensureActive()
            val count = minOf(block, samples.size - offset)
            val written = output.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
            if (written < 0) throw IllegalStateException("پخش صدای فارسی ناموفق بود: $written")
            if (written == 0) delay(5) else offset += written
        }
        val targetFrame = (startFrame + samples.size.toLong()) and 0xffffffffL
        while (true) {
            currentCoroutineContext().ensureActive()
            val playedFrame = output.playbackHeadPosition.toLong() and 0xffffffffL
            val remaining = (targetFrame - playedFrame) and 0xffffffffL
            if (remaining == 0L || remaining > 0x7fffffffL) break
            delay(20)
        }
    }

    @Synchronized
    fun reset() {
        track?.let {
            runCatching { if (it.playState == AudioTrack.PLAYSTATE_PLAYING) it.pause() }
            runCatching { it.flush() }
        }
    }

    @Synchronized
    private fun releaseTrack() {
        track?.let {
            runCatching { it.pause() }
            runCatching { it.flush() }
            runCatching { it.release() }
        }
        track = null
        sampleRate = 0
    }

    @Synchronized
    fun release() = releaseTrack()
}
