package com.safatv.offlinedub

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Reuses a PCM-16 AudioTrack across consecutive offline TTS segments.
 *
 * PCM_FLOAT is not supported consistently by Android TV/receiver audio
 * implementations. Converting Sherpa's float samples to PCM-16 avoids a
 * device-specific AudioTrack initialization failure while keeping the source
 * samples and the main ExoPlayer audio path untouched.
 */
internal class OfflineSpeechPlayer {
    // The live dubbing worker and the manual "play again" action can both request
    // speech output. Serialize them so PCM writes never interleave on one AudioTrack.
    private val playbackMutex = Mutex()
    @Volatile private var track: AudioTrack? = null
    @Volatile private var sampleRate: Int = 0

    @Synchronized
    private fun obtainTrack(rate: Int): AudioTrack {
        require(rate in 8_000..96_000) { "نرخ نمونه‌برداری صدای دوبله نامعتبر است: $rate" }
        val existing = track
        if (existing != null && existing.state == AudioTrack.STATE_INITIALIZED && sampleRate == rate) {
            return existing
        }
        releaseTrack()
        val minBuffer = AudioTrack.getMinBufferSize(
            rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        check(minBuffer > 0) { "خروجی PCM-16 برای صدای دوبله روی این دستگاه پشتیبانی نمی‌شود." }
        val created = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuffer * 2, rate / 2 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        check(created.state == AudioTrack.STATE_INITIALIZED) {
            created.release()
            "ساخت خروجی صدای دوبله ناموفق بود."
        }
        track = created
        sampleRate = rate
        return created
    }

    suspend fun play(samples: FloatArray, rate: Int) = playbackMutex.withLock {
        withContext(Dispatchers.IO) {
        if (samples.isEmpty()) return@withContext
        val output = obtainTrack(rate)
        if (output.playState != AudioTrack.PLAYSTATE_PLAYING) output.play()
        val startFrame = output.playbackHeadPosition.toLong() and 0xffffffffL
        var offset = 0
        val block = (rate / 10).coerceAtLeast(1024)
        val pcm = ShortArray(minOf(block, samples.size))
        while (offset < samples.size) {
            currentCoroutineContext().ensureActive()
            val count = minOf(pcm.size, samples.size - offset)
            for (i in 0 until count) {
                val value = samples[offset + i].coerceIn(-1f, 1f)
                pcm[i] = (value * (if (value < 0f) 32768f else 32767f)).toInt().toShort()
            }
            val written = output.write(pcm, 0, count, AudioTrack.WRITE_BLOCKING)
            if (written < 0) throw IllegalStateException("پخش صدای فارسی ناموفق بود: $written")
            if (written == 0) delay(5) else offset += written
        }
        val targetFrame = (startFrame + samples.size.toLong()) and 0xffffffffL
        while (true) {
            currentCoroutineContext().ensureActive()
            val playedFrame = output.playbackHeadPosition.toLong() and 0xffffffffL
            val remaining = (targetFrame - playedFrame) and 0xffffffffL
            if (remaining == 0L || remaining > 0x7fffffffL) break
            delay(15)
        }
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
            runCatching { if (it.playState == AudioTrack.PLAYSTATE_PLAYING) it.pause() }
            runCatching { it.flush() }
            runCatching { it.release() }
        }
        track = null
        sampleRate = 0
    }

    @Synchronized
    fun release() = releaseTrack()
}
