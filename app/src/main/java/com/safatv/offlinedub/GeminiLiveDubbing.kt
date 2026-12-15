package com.safatv.offlinedub

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Staged Gemini dubbing pipeline using the user's Gemini Developer API key:
 * player PCM -> speech transcription -> Persian translation -> Persian TTS -> AudioTrack.
 * No WebSocket/Live API handshake is used, so an unavailable Live model cannot crash startup.
 */
class GeminiLiveDubbing(
    private val apiKey: String,
    private val onStatus: (String) -> Unit,
    private val onTranscript: (String, String) -> Unit = { _, _ -> },
    initialOutputVolume: Float = 1f
) {
    companion object {
        private const val API = "https://generativelanguage.googleapis.com/v1beta"
        private const val TEXT_MODEL = "gemini-3.5-flash-lite"
        private const val TTS_MODEL = "gemini-3.8-flash-lite-tts"
        private const val INPUT_RATE = 16000
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    private val closed = AtomicBoolean(false)
    @Volatile private var outputVolume = initialOutputVolume.coerceIn(0f, 1f)
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var activeRate = -1
    @Volatile private var activeChannels = -1
    private val collector = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(32), { r -> Thread(r, "Safa-Gemini-PCM").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy())
    private val jobs = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(3), { r -> Thread(r, "Safa-Gemini-Pipeline").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy())
    private val playback = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(8), { r -> Thread(r, "Safa-Gemini-TTS-Playback").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy())
    private val pending = ArrayList<Short>(INPUT_RATE * 4)
    private var quietSamples = 0
    private var speechSamples = 0
    private var wasSpeaking = false
    private var preRoll = ShortArray(INPUT_RATE / 4)
    private var preCount = 0
    private var preWrite = 0

    suspend fun connect() = withContext(Dispatchers.IO) {
        check(apiKey.isNotBlank()) { "کلید Gemini وارد نشده است." }
        onStatus("در حال بررسی کلید و دسترسی Gemini API…")
        val request = Request.Builder()
            .url("$API/models?pageSize=1")
            .header("x-goog-api-key", apiKey)
            .get().build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = runCatching { JSONObject(body).optJSONObject("error")?.optString("message") }.getOrNull()
                throw IOException("اتصال Gemini برقرار نشد (HTTP ${response.code}): ${message ?: "کلید یا دسترسی API را بررسی کنید."}")
            }
        }
        onStatus("کلید Gemini تأیید شد؛ موتور مرحله‌ای آماده دریافت صدای شبکه است.")
    }

    fun setOutputVolume(value: Float) { outputVolume = value.coerceIn(0f, 1f); runCatching { activeTrack?.setVolume(outputVolume) } }

    /** Called by the player's PCM tap. Work is copied and queued; this method never performs network I/O. */
    fun sendAudio(samples16k: ShortArray) {
        if (closed.get() || samples16k.isEmpty()) return
        val copy = samples16k.copyOf()
        runCatching { collector.execute { collect(copy) } }
    }

    @Synchronized private fun collect(samples: ShortArray) {
        if (closed.get()) return
        var energy = 0.0
        for (s in samples) { val v = s.toDouble() / 32768.0; energy += v * v }
        val rms = sqrt(energy / samples.size).toFloat()
        val voiced = rms > 0.0038f
        if (!wasSpeaking && !voiced) {
            for (s in samples) { preRoll[preWrite] = s; preWrite = (preWrite + 1) % preRoll.size; if (preCount < preRoll.size) preCount++ }
            return
        }
        if (!wasSpeaking && voiced) {
            wasSpeaking = true
            val start = if (preCount == preRoll.size) preWrite else 0
            repeat(preCount) { pending.add(preRoll[(start + it) % preRoll.size]) }
            preCount = 0
        }
        for (sample in samples) pending.add(sample)
        if (voiced) { speechSamples += samples.size; quietSamples = 0 } else quietSamples += samples.size
        val maxReached = pending.size >= INPUT_RATE * 7 / 2
        val silenceReached = speechSamples >= INPUT_RATE * 35 / 100 && quietSamples >= INPUT_RATE * 22 / 100
        if (maxReached || silenceReached) flushPhrase()
    }

    @Synchronized private fun flushPhrase() {
        if (pending.size < INPUT_RATE * 35 / 100 || speechSamples < INPUT_RATE / 5) {
            pending.clear(); speechSamples = 0; quietSamples = 0; wasSpeaking = false; return
        }
        val trim = if (quietSamples > 0) minOf(quietSamples, pending.size / 4) else 0
        val phrase = ShortArray(pending.size - trim) { pending[it] }
        pending.clear(); speechSamples = 0; quietSamples = 0; wasSpeaking = false
        runCatching { jobs.execute { processPhrase(phrase) } }
    }

    private fun processPhrase(samples: ShortArray) {
        if (closed.get()) return
        try {
            onStatus("۱/۲ تشخیص گفتار و ترجمه فارسی…")
            val (source, persian) = transcribeAndTranslate(samples)
            if (source.isBlank() || persian.isBlank()) return
            onTranscript(source, persian)
            onStatus("۲/۲ تولید صدای فارسی…")
            val wav = synthesize(persian)
            if (wav.isNotEmpty() && !closed.get()) {
                onStatus("دوبله فارسی در حال پخش است.")
                playback.execute { playWav(wav) }
            }
        } catch (e: Exception) {
            if (!closed.get()) onStatus("خطای دوبله زنده: ${e.localizedMessage ?: "درخواست Gemini ناموفق بود"}")
        }
    }

    private fun generate(model: String, parts: JSONArray, responseAudio: Boolean = false, jsonResponse: Boolean = false): JSONObject {
        val generation = JSONObject()
        if (responseAudio) {
            generation.put("responseModalities", JSONArray().put("AUDIO"))
            generation.put("speechConfig", JSONObject().put("voiceConfig", JSONObject()
                .put("prebuiltVoiceConfig", JSONObject().put("voiceName", "Kore"))))
        }
        if (jsonResponse) generation.put("responseMimeType", "application/json")
        val payload = JSONObject().put("contents", JSONArray().put(JSONObject()
            .put("role", "user").put("parts", parts)))
        if (responseAudio || jsonResponse) payload.put("generationConfig", generation)
        val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder().url("$API/models/$model:generateContent")
            .header("x-goog-api-key", apiKey).post(body).build()
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = runCatching { JSONObject(text).optJSONObject("error")?.optString("message") }.getOrNull()
                throw IOException("Gemini $model (HTTP ${response.code}): ${message ?: "خطای سرویس"}")
            }
            return JSONObject(text)
        }
    }

    private fun responseText(json: JSONObject): String {
        val candidates = json.optJSONArray("candidates") ?: return ""
        val parts = candidates.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
        return buildString { for (i in 0 until parts.length()) append(parts.optJSONObject(i)?.optString("text").orEmpty()) }.trim()
    }

    /**
     * One multimodal Gemini request performs verbatim recognition and Persian translation.
     * This removes one complete network round-trip from the live dubbing pipeline.
     */
    private fun transcribeAndTranslate(samples: ShortArray): Pair<String, String> {
        val audioPart = JSONObject().put("inlineData", JSONObject()
            .put("mimeType", "audio/wav")
            .put("data", Base64.encodeToString(toWav(samples, INPUT_RATE), Base64.NO_WRAP)))
        val prompt = JSONObject().put("text",
            "Listen carefully to this short speech segment. Transcribe the spoken words in the original language accurately, preserving names and meaning. Then translate the transcript into concise, fluent, natural spoken Persian (Farsi), not formal or word-for-word Persian. Do not summarize or omit meaning. Return only a JSON object with exactly two string fields: source_text and persian_translation.")
        val result = generate(TEXT_MODEL, JSONArray().put(prompt).put(audioPart), jsonResponse = true)
        val raw = responseText(result)
        val jsonText = raw.substringAfter("{", "").let { body ->
            if (body.isBlank()) "" else "{$body".substringBeforeLast("}") + "}"
        }
        val parsed = runCatching { JSONObject(jsonText) }.getOrElse {
            throw IOException("پاسخ تشخیص و ترجمه Gemini قالب JSON معتبر ندارد.")
        }
        return parsed.optString("source_text").trim() to parsed.optString("persian_translation").trim()
    }

    private fun synthesize(text: String): ByteArray {
        // Gemini 3.8 TTS is exposed through the Gemini Developer API Interactions endpoint.
        val payload = JSONObject()
            .put("model", TTS_MODEL)
            .put("input", JSONArray().put(JSONObject()
                .put("type", "user_input")
                .put("content", JSONArray().put(JSONObject()
                .put("type", "text")
                .put("text", text)
                .put("annotations", JSONArray().put(JSONObject()
                    .put("type", "speech_metadata")
                    .put("style", "natural conversational Persian, clear articulation, moderately brisk pace")))))))
            .put("store", false)
            .put("response_format", JSONObject().put("type", "audio"))
            .put("generation_config", JSONObject().put("speech_config", JSONArray()
                .put(JSONObject().put("voice", "Kore"))))
        val request = Request.Builder().url("$API/interactions")
            .header("x-goog-api-key", apiKey)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }.getOrNull()
                throw IOException("Gemini TTS (HTTP ${response.code}): ${message ?: "تولید صدای فارسی ناموفق بود."}")
            }
            val json = JSONObject(raw)
            val direct = json.optJSONObject("output_audio")?.optString("data").orEmpty()
            if (direct.isNotBlank()) return Base64.decode(direct, Base64.DEFAULT)
            val steps = json.optJSONArray("steps") ?: JSONArray()
            for (i in steps.length() - 1 downTo 0) {
                val content = steps.optJSONObject(i)?.optJSONArray("content") ?: continue
                for (j in 0 until content.length()) {
                    val item = content.optJSONObject(j) ?: continue
                    if (item.optString("type") == "audio") {
                        val data = item.optString("data")
                        if (data.isNotBlank()) return Base64.decode(data, Base64.DEFAULT)
                    }
                }
            }
            throw IOException("Gemini خروجی صوتی فارسی برنگرداند.")
        }
    }

    private fun toWav(samples: ShortArray, rate: Int): ByteArray {
        val pcmSize = samples.size * 2
        val out = ByteArrayOutputStream(pcmSize + 44)
        fun ascii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun le16(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
        fun le32(v: Int) { le16(v); le16(v shr 16) }
        ascii("RIFF"); le32(36 + pcmSize); ascii("WAVE"); ascii("fmt "); le32(16)
        le16(1); le16(1); le32(rate); le32(rate * 2); le16(2); le16(16)
        ascii("data"); le32(pcmSize)
        samples.forEach { le16(it.toInt()) }
        return out.toByteArray()
    }

    private fun playWav(wav: ByteArray) {
        if (closed.get() || wav.size < 44) return
        try {
            // Gemini TTS returns a WAV container. Locate the PCM data chunk instead of assuming a fixed 44-byte header.
            var pos = 12
            var rate = 24000
            var channels = 1
            var bits = 16
            var dataOffset = -1
            var dataLength = 0
            while (pos + 8 <= wav.size) {
                val id = String(wav, pos, 4, Charsets.US_ASCII)
                val size = readLe32(wav, pos + 4).coerceAtLeast(0)
                val start = pos + 8
                if (id == "fmt " && size >= 16 && start + 16 <= wav.size) {
                    channels = readLe16(wav, start + 2); rate = readLe32(wav, start + 4); bits = readLe16(wav, start + 14)
                } else if (id == "data") { dataOffset = start; dataLength = minOf(size, wav.size - start); break }
                pos = start + size + (size and 1)
            }
            if (dataOffset < 0 || bits != 16 || channels !in 1..2 || rate !in 8000..48000) throw IOException("قالب WAV خروجی Gemini پشتیبانی نمی‌شود.")
            val channelMask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            val track = synchronized(this) {
                val current = activeTrack
                if (current != null && current.state == AudioTrack.STATE_INITIALIZED && activeRate == rate && activeChannels == channels) {
                    current
                } else {
                    if (current != null) { runCatching { current.pause() }; runCatching { current.flush() }; runCatching { current.release() } }
                    val min = AudioTrack.getMinBufferSize(rate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
                    AudioTrack.Builder()
                        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(channelMask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                        .setBufferSizeInBytes(maxOf(min, rate * channels))
                        .setTransferMode(AudioTrack.MODE_STREAM).build().also {
                            activeTrack = it; activeRate = rate; activeChannels = channels
                        }
                }
            }
            try {
                track.setVolume(outputVolume)
                track.play()
                var offset = dataOffset
                val end = dataOffset + dataLength
                while (!closed.get() && offset < end) {
                    val n = track.write(wav, offset, end - offset, AudioTrack.WRITE_BLOCKING)
                    if (n <= 0) throw IOException("نوشتن صدای فارسی در AudioTrack ناموفق بود.")
                    offset += n
                }
                while (!closed.get() && track.playbackHeadPosition.toLong() * channels * 2 < dataLength) Thread.sleep(25)
            } finally {
                runCatching { track.pause() }
                runCatching { track.flush() }
            }
        } catch (e: Exception) { if (!closed.get()) onStatus("خطای پخش صدای فارسی: ${e.localizedMessage ?: "AudioTrack"}") }
    }

    private fun readLe16(b: ByteArray, p: Int) = (b[p].toInt() and 255) or ((b[p + 1].toInt() and 255) shl 8)
    private fun readLe32(b: ByteArray, p: Int) = readLe16(b, p) or (readLe16(b, p + 2) shl 16)

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        collector.shutdownNow(); jobs.shutdownNow(); playback.shutdownNow()
        synchronized(this) { activeTrack?.let { runCatching { it.pause() }; runCatching { it.flush() }; runCatching { it.release() } }; activeTrack = null; activeRate = -1; activeChannels = -1 }
        Thread { runCatching { client.dispatcher.cancelAll() }; runCatching { client.connectionPool.evictAll() }; runCatching { client.dispatcher.executorService.shutdown() } }
            .apply { name = "Safa-Gemini-Cleanup"; isDaemon = true; start() }
    }
}
