package com.safatv.offlinedub

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Gemini Live speech-to-speech session. Input is PCM16 mono/16 kHz; output is PCM16 mono/24 kHz.
 * The 3.1 Flash Live preview is selected for realtime audio streaming compatibility.
 */
class GeminiLiveDubbing(
    private val apiKey: String,
    private val onStatus: (String) -> Unit,
    private val onTranscript: (String) -> Unit = {}
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val ready = CompletableDeferred<Unit>()
    private val closed = AtomicBoolean(false)
    private val audioWriter = Executors.newSingleThreadExecutor()
    // Never encode/base64 or serialize network messages on ExoPlayer's audio-render thread.
    private val audioSender = Executors.newSingleThreadExecutor()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var outputTrack: AudioTrack? = null

    suspend fun connect() = withContext(Dispatchers.IO) {
        check(apiKey.isNotBlank()) { "کلید Gemini وارد نشده است." }
        // Gemini Developer API's documented raw-WebSocket handshake uses ?key=.
        // The x-goog-api-key header works for regular HTTP requests but is not the
        // documented authentication path for this BidiGenerateContent WebSocket.
        // Build the URL with HttpUrl so the key is correctly URL-encoded.
        val wsUrl = "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
            .toHttpUrl().newBuilder().addQueryParameter("key", apiKey).build()
        val request = Request.Builder().url(wsUrl).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onStatus("ارتباط WebSocket برقرار شد؛ در حال آماده‌سازی موتور Gemini Live…")
                val setup = JSONObject().put("setup", JSONObject()
                    .put("model", "models/gemini-3.1-flash-live-preview")
                    // The Developer API wire schema nests response modalities and speech
                    // settings inside generationConfig. Putting them directly in setup
                    // can cause the server to reject the session before setupComplete.
                    .put("generationConfig", JSONObject()
                        .put("responseModalities", JSONArray().put("AUDIO"))
                        .put("speechConfig", JSONObject().put("voiceConfig", JSONObject()
                            .put("prebuiltVoiceConfig", JSONObject().put("voiceName", "Kore")))))
                    .put("outputAudioTranscription", JSONObject())
                    .put("inputAudioTranscription", JSONObject())
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text",
                        "You are a professional live TV dubbing engine. Listen to the incoming television audio in any language. Translate all spoken dialogue into natural, concise Persian (Farsi) and speak ONLY the Persian translation. Do not answer the speakers, do not converse, do not summarize, do not add commentary, and do not repeat the original language. Preserve meaning, names and timing. Ignore non-speech sounds unless they are essential to understanding the dialogue.")))))
                webSocket.send(setup.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val root = JSONObject(text)
                    // Surface server-side setup/auth/model errors immediately instead of
                    // waiting for the 20-second setup timeout.
                    val error = root.optJSONObject("error") ?: root.optJSONObject("setupError")
                    if (error != null) {
                        val message = error.optString("message", "خطای تنظیم نشست Gemini")
                        val code = error.optInt("code", -1)
                        val failure = IllegalStateException("خطای Gemini${if (code >= 0) " ($code)" else ""}: $message")
                        if (!ready.isCompleted) ready.completeExceptionally(failure)
                        onStatus(failure.message ?: "خطای Gemini")
                        webSocket.close(1000, "Gemini setup error")
                        return
                    }
                    if (root.has("setupComplete")) {
                        if (!ready.isCompleted) ready.complete(Unit)
                        onStatus("Gemini Live متصل است؛ دوبله زنده آماده دریافت صدای شبکه است.")
                    }
                    val server = root.optJSONObject("serverContent")
                    // Live API revisions may expose transcription at the top level or
                    // inside serverContent. Prefer the translated model-output transcript.
                    val outputTranscript = root.optJSONObject("outputTranscription")?.optString("text")
                        ?: server?.optJSONObject("outputTranscription")?.optString("text")
                    if (!outputTranscript.isNullOrBlank()) onTranscript(outputTranscript)
                    val parts = server?.optJSONObject("modelTurn")?.optJSONArray("parts")
                    if (parts != null) for (i in 0 until parts.length()) {
                        val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                        val mime = inline.optString("mimeType")
                        val encoded = inline.optString("data")
                        if (encoded.isNotBlank() && mime.startsWith("audio/pcm")) playPcm(Base64.decode(encoded, Base64.DEFAULT))
                    }
                    root.optJSONObject("goAway")?.let { onStatus("Gemini Live در حال بستن نشست است؛ اتصال را دوباره برقرار کنید.") }
                }.onFailure { onStatus("پاسخ Gemini Live قابل پردازش نبود: ${it.message}") }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                // OkHttp supplies the HTTP handshake response for 4xx/5xx failures.
                // Preserve Google's error payload so a 403 can be diagnosed instead
                // of showing only the generic "Expected HTTP 101" message.
                val httpCode = response?.code
                val responseText = runCatching { response?.body?.string().orEmpty() }.getOrDefault("")
                    .take(900)
                val detail = buildString {
                    append(t.localizedMessage ?: "خطای شبکه/API")
                    if (httpCode != null) append(" | HTTP $httpCode")
                    if (responseText.isNotBlank()) append(" | پاسخ سرور: $responseText")
                }
                val friendly = when {
                    detail.contains("Unable to resolve host", ignoreCase = true) ||
                        detail.contains("UnknownHost", ignoreCase = true) ->
                        "DNS گوشی نتوانست سرور گوگل را پیدا کند؛ اینترنت، DNS خصوصی یا VPN را بررسی کنید."
                    httpCode == 403 ->
                        "گوگل درخواست را رد کرد (403). متن پاسخ سرور برای تشخیص مجوز API، محدودیت کلید یا دسترسی مدل درج شده است. کلید را در گزارش‌ها منتشر نکنید. $detail"
                    httpCode == 401 ->
                        "احراز هویت Gemini رد شد (401). کلید API یا نوع اعتبارنامه را بررسی کنید. $detail"
                    httpCode == 404 ->
                        "نشانی یا مدل Live پیدا نشد (404). نسخه API و نام مدل باید بررسی شود. $detail"
                    else -> detail
                }
                val failure = IllegalStateException("اتصال Gemini Live ناموفق بود: $friendly")
                if (!ready.isCompleted) ready.completeExceptionally(failure)
                onStatus(failure.message ?: "اتصال Gemini Live ناموفق بود.")
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!ready.isCompleted) ready.completeExceptionally(IllegalStateException("Gemini Live اتصال را بست: $reason"))
                onStatus("اتصال Gemini Live بسته شد.")
            }
        })
        try {
            withTimeout(25_000) { ready.await() }
        } catch (e: Exception) {
            socket?.close(1001, "Gemini setup did not complete")
            throw e
        }
    }

    fun sendAudio(samples16k: ShortArray) {
        if (closed.get() || samples16k.isEmpty()) return
        val copy = samples16k.copyOf()
        runCatching {
            audioSender.execute {
                if (closed.get()) return@execute
                val bytes = ByteArray(copy.size * 2)
                for (i in copy.indices) {
                    val value = copy[i].toInt()
                    bytes[i * 2] = value.toByte()
                    bytes[i * 2 + 1] = (value shr 8).toByte()
                }
                // Gemini Live BidiGenerateContent expects realtimeInput.audio.
                val audio = JSONObject()
                    .put("mimeType", "audio/pcm;rate=16000")
                    .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
                val accepted = socket?.send(
                    JSONObject().put("realtimeInput", JSONObject().put("audio", audio)).toString()
                ) ?: false
                if (!accepted) onStatus("ارسال صدای زنده به Gemini انجام نشد؛ وضعیت اتصال را بررسی کنید.")
            }
        }.onFailure { onStatus("صف ارسال صدای Gemini در دسترس نیست: ${it.localizedMessage ?: "خطای داخلی"}") }
    }

    @Synchronized private fun playPcm(bytes: ByteArray) {
        if (closed.get() || bytes.isEmpty()) return
        val track = outputTrack ?: run {
            val min = AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(min, 24000 * 2 / 2))
                .setTransferMode(AudioTrack.MODE_STREAM).build().also { it.play(); outputTrack = it }
        }
        // Keep network callbacks non-blocking while preserving every returned PCM byte in order.
        runCatching {
            audioWriter.execute {
                runCatching {
                    var offset = 0
                    while (!closed.get() && offset < bytes.size) {
                        val written = track.write(bytes, offset, bytes.size - offset, AudioTrack.WRITE_BLOCKING)
                        if (written <= 0) break
                        offset += written
                    }
                }.onFailure { onStatus("خطای پخش صدای برگشتی Gemini: ${it.localizedMessage ?: "AudioTrack"}") }
            }
        }.onFailure { onStatus("صف صدای Gemini در دسترس نیست: ${it.localizedMessage ?: "خطای داخلی"}") }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        socket?.close(1000, "User disabled Gemini Live")
        audioSender.shutdownNow()
        audioWriter.shutdownNow()
        runCatching { outputTrack?.pause(); outputTrack?.flush(); outputTrack?.release() }
        outputTrack = null
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }
}
