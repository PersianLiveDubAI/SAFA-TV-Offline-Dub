package com.safatv.offlinedub

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** Gemini Live speech-to-speech session. Input is PCM16 mono/16 kHz; output is PCM16 mono/24 kHz. */
class GeminiLiveDubbing(
    private val apiKey: String,
    private val onStatus: (String) -> Unit,
    private val onTranscript: (String) -> Unit = {},
    private val voiceName: String = "Kore",
    initialOutputVolume: Float = 1f
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    private val ready = CompletableDeferred<Unit>()
    private val closed = AtomicBoolean(false)
    private val failureReported = AtomicBoolean(false)
    private val statusCallback = java.util.concurrent.atomic.AtomicReference(onStatus)
    private fun reportStatus(message: String) {
        // UI callbacks must never be allowed to crash OkHttp's dispatcher thread.
        runCatching { statusCallback.get().invoke(message) }
    }
    private val audioWriter = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(24),
        ThreadPoolExecutor.DiscardOldestPolicy()
    )
    // Bound queued audio so a slow/blocked network cannot grow memory until Android kills the app.
    private val audioSender = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(40),
        ThreadPoolExecutor.AbortPolicy()
    )
    @Volatile private var socket: WebSocket? = null
    @Volatile private var outputTrack: AudioTrack? = null
    @Volatile private var outputVolume: Float = initialOutputVolume.coerceIn(0f, 1f)

    fun setOutputVolume(value: Float) {
        outputVolume = value.coerceIn(0f, 1f)
        runCatching { outputTrack?.setVolume(outputVolume) }
    }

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
                reportStatus("ارتباط WebSocket برقرار شد؛ در حال آماده‌سازی موتور Gemini Live…")
                val setup = JSONObject().put("setup", JSONObject()
                    .put("model", "models/gemini-3.8-live")
                    // The Developer API wire schema nests response modalities and speech
                    // settings inside generationConfig. Putting them directly in setup
                    // can cause the server to reject the session before setupComplete.
                    .put("generationConfig", JSONObject()
                        .put("responseModalities", JSONArray().put("AUDIO"))
                        .put("speechConfig", JSONObject()
                            .put("languageCode", "fa-IR")
                            .put("voiceConfig", JSONObject()
                                .put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName)))))
                    .put("outputAudioTranscription", JSONObject())
                    .put("inputAudioTranscription", JSONObject())
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text",
                        "You are a professional live TV dubbing engine. Listen to the incoming television audio in any language. Translate all spoken dialogue into natural, concise Persian (Farsi) and speak ONLY the Persian translation. Do not answer the speakers, do not converse, do not summarize, do not add commentary, and do not repeat the original language. Preserve meaning, names and timing. Ignore non-speech sounds unless they are essential to understanding the dialogue.")))))
                val sent = runCatching { webSocket.send(setup.toString()) }.getOrDefault(false)
                if (!sent) {
                    val failure = IllegalStateException("ارسال تنظیمات اولیه Gemini انجام نشد؛ اتصال شبکه را بررسی کنید.")
                    if (!ready.isCompleted) ready.completeExceptionally(failure)
                    failureReported.set(true)
                    reportStatus("اتصال Gemini Live ناموفق: ${failure.message}")
                    webSocket.cancel()
                }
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
                        reportStatus(failure.message ?: "خطای Gemini")
                        webSocket.close(1000, "Gemini setup error")
                        return
                    }
                    if (root.has("setupComplete")) {
                        if (!ready.isCompleted) ready.complete(Unit)
                        reportStatus("Gemini Live متصل است؛ دوبله زنده آماده دریافت صدای شبکه است.")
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
                    root.optJSONObject("goAway")?.let { reportStatus("Gemini Live در حال بستن نشست است؛ اتصال را دوباره برقرار کنید.") }
                }.onFailure { reportStatus("پاسخ Gemini Live قابل پردازش نبود: ${it.message}") }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                // OkHttp supplies the HTTP handshake response for 4xx/5xx failures.
                // Preserve Google's error payload so a 403 can be diagnosed instead
                // of showing only the generic "Expected HTTP 101" message.
                val httpCode = response?.code
                val responseText = runCatching { response?.body?.string().orEmpty() }
                    .getOrDefault("")
                    .replace(apiKey, "[API_KEY_REDACTED]")
                    .replace(Regex("""(?i)(key["']*\s*[:=]\s*["']?)[^&"'\s}]+"""), "\$1[REDACTED]")
                    .let { raw ->
                        // Google may return an HTML robot/403 page instead of JSON.
                        val title = Regex("""(?is)<title[^>]*>(.*?)</title>""").find(raw)?.groupValues?.get(1)
                        val plain = raw.replace(Regex("""(?is)<(script|style)[^>]*>.*?</\1>"""), " ")
                            .replace(Regex("""<[^>]+>"""), " ")
                            .replace(Regex("""\s+"""), " ").trim()
                        (title?.let { "صفحه خطای HTML: ${it.trim()}" } ?: plain).take(260)
                    }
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
                    detail.contains("SocketTimeoutException", ignoreCase = true) || detail.contains("timeout", ignoreCase = true) ->
                        "مهلت اتصال به سرور Gemini تمام شد؛ شبکه یا DNS پاسخ‌گو نیست. برنامه باز می‌ماند. $detail"
                    else -> detail
                }
                val failure = IllegalStateException("اتصال Gemini Live ناموفق بود: $friendly")
                failureReported.set(true)
                if (!ready.isCompleted) ready.completeExceptionally(failure)
                reportStatus(failure.message ?: "اتصال Gemini Live ناموفق بود.")
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!ready.isCompleted) ready.completeExceptionally(IllegalStateException("Gemini Live اتصال را بست (کد $code): $reason"))
                if (!closed.get() && !failureReported.get()) {
                    reportStatus("اتصال Gemini Live بسته شد (کد $code): $reason")
                }
            }
        })
        try {
            withTimeout(25_000) { ready.await() }
        } catch (e: TimeoutCancellationException) {
            socket?.cancel()
            throw IOException("مهلت ۲۵ ثانیه‌ای آماده‌سازی Gemini تمام شد؛ اتصال شبکه یا پاسخ setupComplete دریافت نشد.", e)
        } catch (e: kotlinx.coroutines.CancellationException) {
            socket?.cancel()
            throw e
        } catch (e: Exception) {
            socket?.cancel()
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
                val activeSocket = socket ?: return@execute
                // OkHttp buffers outgoing WebSocket frames; cap that buffer to prevent
                // memory growth when the network/VPN becomes slow.
                if (activeSocket.queueSize() > 1_000_000L) {
                    reportStatus("سرعت شبکه برای دوبله زنده کافی نیست؛ برای جلوگیری از پرشدن حافظه، بخشی از صدای عقب‌افتاده حذف شد.")
                    return@execute
                }
                val accepted = activeSocket.send(
                    JSONObject().put("realtimeInput", JSONObject().put("audio", audio)).toString()
                )
                if (!accepted) reportStatus("ارسال صدای زنده به Gemini انجام نشد؛ وضعیت اتصال را بررسی کنید.")
            }
        }.onFailure {
            if (it is RejectedExecutionException) reportStatus("شبکه از پردازش صدای زنده عقب افتاده؛ برای جلوگیری از بسته‌شدن برنامه، صدای قدیمی صف حذف می‌شود.")
            else reportStatus("صف ارسال صدای Gemini در دسترس نیست: ${it.localizedMessage ?: "خطای داخلی"}")
        }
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
                .setTransferMode(AudioTrack.MODE_STREAM).build().also { it.setVolume(outputVolume); it.play(); outputTrack = it }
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
                }.onFailure { reportStatus("خطای پخش صدای برگشتی Gemini: ${it.localizedMessage ?: "AudioTrack"}") }
            }
        }.onFailure { reportStatus("صف صدای Gemini در دسترس نیست: ${it.localizedMessage ?: "خطای داخلی"}") }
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
