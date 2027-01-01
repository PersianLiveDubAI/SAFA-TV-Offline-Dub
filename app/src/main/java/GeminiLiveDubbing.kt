package com.safatv.offlinedub

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean


/** Convert Google/Cloudflare JSON or HTML error pages into a short actionable message. */
internal fun summarizeGeminiHttpError(statusCode: Int, responseBody: String): String {
    val body = responseBody.take(6000)
    val jsonMessage = runCatching {
        org.json.JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
    }.getOrDefault("")
    val htmlTitle = Regex("(?is)<title[^>]*>(.*?)</title>")
        .find(body)?.groupValues?.getOrNull(1)?.replace(Regex("<[^>]+>"), " ")?.trim().orEmpty()
    val plainText = body
        .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
        .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
        .replace(Regex("(?is)<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&")
        .replace(Regex("\\s+"), " ").trim()
    val isHtmlErrorPage = body.contains("<html", ignoreCase = true) ||
        body.contains("<!doctype html", ignoreCase = true)
    val detail = when {
        jsonMessage.isNotBlank() -> jsonMessage
        isHtmlErrorPage -> listOf(htmlTitle, plainText.take(220))
            .filter { it.isNotBlank() }.distinct().joinToString(" — ")
            .ifBlank { "صفحه HTML خطای سرور به‌جای پاسخ JSON دریافت شد" }
        else -> plainText.take(280).ifBlank { "پاسخ خطای خالی از سرور" }
    }
    val hint = when (statusCode) {
        400 -> "ساختار درخواست یا نام مدل را بررسی کنید."
        401 -> "کلید API معتبر نیست یا غیرفعال شده است؛ کلید AI Studio را بررسی کنید."
        403 -> if (isHtmlErrorPage) {
            "درخواست Gemini از سمت گوگل/مسیر شبکه رد شده است. در Google Cloud > APIs & Services > Credentials، محدودیت API کلید را روی Gemini API (generativelanguage.googleapis.com) بگذارید؛ کلیدهای unrestricted از ۱۹ ژوئن ۲۰۲۶ پذیرفته نمی‌شوند. برای TTS، تأیید حساب AI Studio را هم در aistudio.google.com/verify-account بررسی کنید. اگر همچنان 403 است، محدودیت پروژه/منطقه یا شبکه باید از سمت گوگل بررسی شود؛ تعویض چند کلید از یک پروژه راه‌حل نیست."
        } else {
            "دسترسی از سمت Google رد شده است؛ API restriction کلید را روی Gemini API (generativelanguage.googleapis.com) تنظیم کنید، فعال بودن API و وضعیت پروژه را بررسی کنید و برای TTS به aistudio.google.com/verify-account سر بزنید. این مورد با تغییر کد برنامه به‌تنهایی قابل دور زدن نیست."
        }
        404 -> "مدل یا مسیر API برای این پروژه در دسترس نیست؛ مدل‌های مجاز پروژه را بررسی کنید."
        429 -> "سهمیه یا محدودیت نرخ درخواست‌ها پر شده است."
        500, 502, 503, 504 -> "سرویس Google یا واسط موقتاً در دسترس نیست؛ اتصال مجدد انجام می‌شود."
        else -> "وضعیت دسترسی API و اتصال شبکه را بررسی کنید."
    }
    return "Gemini HTTP $statusCode: $detail. $hint"
}

/**
 * True streaming Persian live translation using Gemini Live API.
 * Input is 16 kHz mono PCM; output is streamed 24 kHz mono PCM.
 * This replaces the old two-request (ASR/translate + TTS) batch pipeline.
 */
class GeminiLiveDubbing(
    private val apiKey: String,
    private val onStatus: (String) -> Unit,
    private val onTranscript: (String, String) -> Unit = { _, _ -> },
    initialOutputVolume: Float = 1f,
    private val proxyUrl: String = BuildConfig.GEMINI_PROXY_URL,
    private val proxyToken: String = BuildConfig.GEMINI_PROXY_TOKEN
) {
    companion object {
        // Current Gemini Developer API Live model for the legacy BidiGenerateContent WebSocket.
        // Keep this aligned with Google's supported Gemini Developer API model list.
        private const val LIVE_MODEL = "models/gemini-4-live-translate"
        // Compatibility candidate; availability depends on the user's Google project.
        private const val FALLBACK_LIVE_MODEL = "models/gemini-3.5-live-translate-preview"
        private const val INPUT_RATE = 16_000
        private const val OUTPUT_RATE = 24_000
        private const val INPUT_CHUNK_SAMPLES = INPUT_RATE / 10 // 100 ms
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    private val closed = AtomicBoolean(false)
    private val reconnecting = AtomicBoolean(false)
    @Volatile private var hasConnected = false
    @Volatile private var outputVolume = initialOutputVolume.coerceIn(0f, 1f)
    @Volatile private var socket: WebSocket? = null
    @Volatile private var activeTrack: AudioTrack? = null
    // Give the network sender a little over three seconds of input headroom.
    // The old 8-block queue could discard speech during brief scheduler/network stalls.
    private val inputQueue = ArrayBlockingQueue<ShortArray>(32)
    // Gemini may deliver several small PCM chunks in a burst. A larger bounded
    // jitter buffer prevents routine bursts from deleting the beginning of a sentence.
    // At 24 kHz mono PCM, 32 typical 200 ms chunks represent about 6.4 seconds.
    private val outputQueue = ArrayBlockingQueue<ByteArray>(32)

    private val inputWorker = Thread({ sendInputLoop() }, "Safa-LiveTranslate-Input").apply {
        isDaemon = true
        start()
    }
    private val outputWorker = Thread({ playOutputLoop() }, "Safa-LiveTranslate-Output").apply {
        isDaemon = true
        start()
    }

    /**
     * Connect to the documented Gemini Live model. Do not mask authentication,
     * model-access, or project-permission failures by retrying another model.
     */
    suspend fun connect() = withContext(Dispatchers.IO) {
        check(apiKey.isNotBlank()) { "کلید Gemini وارد نشده است." }
        check(!closed.get()) { "نشست دوبله بسته شده است." }
        try {
            connectWith(LIVE_MODEL)
        } catch (e: IOException) {
            val message = e.message.orEmpty()
            val modelUnavailable = message.contains("Gemini HTTP 404", true) ||
                message.contains("not found", true) ||
                message.contains("not supported", true) ||
                message.contains("model is not", true)
            if (!modelUnavailable || closed.get()) throw e
            onStatus("مدل اصلی در دسترس نیست؛ آزمایش مدل جایگزین Gemini…")
            connectWith(FALLBACK_LIVE_MODEL)
        }
    }

    private suspend fun connectWith(model: String) = withContext(Dispatchers.IO) {
        onStatus("در حال اتصال به موتور ترجمه زنده Gemini…")
        val ready = CompletableDeferred<Unit>()
        // OkHttp's Request URL must use https; newWebSocket() performs the
        // HTTP -> WebSocket upgrade internally. Passing wss to HttpUrl causes
        // "unexpected scheme: wss" before any network request is made.
        val requestBuilder = Request.Builder()
        val url = if (proxyUrl.isNotBlank()) {
            check(proxyToken.isNotBlank()) {
                "توکن اتصال Cloudflare تنظیم نشده است؛ GEMINI_PROXY_TOKEN را هنگام ساخت APK وارد کنید."
            }
            val configuredUrl = proxyUrl.trim().trimEnd('/')
            val endpoint = if (configuredUrl.endsWith("/gemini-live")) {
                configuredUrl
            } else {
                "$configuredUrl/gemini-live"
            }
            val workerUrl = endpoint.toHttpUrl().newBuilder()
                .scheme("https")
                .build()
            requestBuilder
                .addHeader("X-Safa-Proxy-Token", proxyToken)
                .addHeader("X-Goog-Api-Key", apiKey)
            workerUrl
        } else {
            // Google's Live WebSocket quickstart authenticates the handshake with
            // the key query parameter. Keep this URL out of logs because it contains
            // the credential; REST requests continue to use x-goog-api-key headers.
            "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("key", apiKey)
                .build()
        }
        val request = requestBuilder.url(url).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                hasConnected = false
                onStatus("سوکت برقرار شد؛ در انتظار تأیید setupComplete از Gemini…")
                // Dedicated Live Translate is a continuous interpreter, not a turn-based chat model.
                // Keep instructions short and aligned with the explicit fa target language.
                val instructionText =
                    "You are a real-time professional English and multilingual-to-Persian interpreter. " +
                    "Translate every audible spoken phrase into clear, natural contemporary Iranian Persian. " +
                    "Speak only the Persian translation; never repeat the source language, add commentary, " +
                    "explain, summarize, or invent words. Preserve the complete meaning, names, numbers, " +
                    "dates, negation, tone, and speaker intent. Use the surrounding conversation to resolve " +
                    "pronouns and context. Keep the translation fluent and grammatically complete. " +
                    "If a short phrase is unclear, translate only what is confidently heard instead of guessing."
                val systemInstruction = JSONObject()
                    .put("parts", JSONArray().put(JSONObject().put("text", instructionText)))
                // Match the documented Live WebSocket setup shape.
                val generationConfig = JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put("translationConfig", JSONObject()
                        .put("targetLanguageCode", "fa")
                        .put("echoTargetLanguage", false))
                val setupConfig = JSONObject()
                    .put("model", model)
                    .put("generationConfig", generationConfig)
                    .put("systemInstruction", systemInstruction)
                    .put("inputAudioTranscription", JSONObject())
                    .put("outputAudioTranscription", JSONObject())
                val setup = JSONObject().put("setup", setupConfig)
                if (!webSocket.send(setup.toString())) {
                    ready.completeExceptionally(IOException("ارسال تنظیمات نشست Gemini ناموفق بود."))
                }
            }

            // Gemini Live sends most server messages (including setupComplete and
            // serverContent) as BINARY WebSocket frames. OkHttp routes binary frames
            // to this overload; without it they were silently dropped and connect()
            // always timed out waiting for setupComplete.
            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                handleServerMessage(webSocket, bytes.utf8())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerMessage(webSocket, text)
            }

            private fun handleServerMessage(webSocket: WebSocket, text: String) {
                try {
                    val message = JSONObject(text)
                    if (message.has("goAway")) {
                        onStatus("سرور Gemini برای نوسازی اتصال هشدار داد؛ در حال ادامه دوبله تا پایان نشست فعلی.")
                    }
                    if (message.has("setupComplete")) {
                        hasConnected = true
                        reconnecting.set(false)
                        ready.complete(Unit)
                        onStatus("موتور ترجمه زنده فارسی متصل شد؛ دریافت و دوبله پیوسته فعال است.")
                        return
                    }
                    val error = message.optJSONObject("error")
                    if (error != null) {
                        val detail = error.optString("message", "خطای نامشخص Gemini")
                        ready.completeExceptionally(IOException(detail))
                        onStatus("خطای موتور ترجمه زنده: $detail")
                        return
                    }
                    val content = message.optJSONObject("serverContent") ?: return
                    if (content.optBoolean("interrupted", false)) {
                        outputQueue.clear()
                        runCatching { activeTrack?.pause() }
                        runCatching { activeTrack?.flush() }
                    }
                    val source = content.optJSONObject("inputTranscription")?.optString("text").orEmpty()
                    val translated = content.optJSONObject("outputTranscription")?.optString("text").orEmpty()
                    if (source.isNotBlank() || translated.isNotBlank()) onTranscript(source, translated)
                    val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts") ?: return
                    for (i in 0 until parts.length()) {
                        val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                        val encoded = inline.optString("data")
                        if (encoded.isNotBlank()) {
                            val pcm = Base64.decode(encoded, Base64.DEFAULT)
                            if (pcm.isNotEmpty()) {
                                if (!outputQueue.offer(pcm)) {
                                    outputQueue.poll()
                                    outputQueue.offer(pcm)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    onStatus("خطا در دریافت صدای دوبله زنده: ${e.localizedMessage ?: "داده نامعتبر"}")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
                // Surface the actual HTTP rejection returned by Cloudflare/Google.
                // This prevents an upstream 401/403/404/429/502 from appearing only
                // as the generic 20-second setup timeout in the Android UI.
                val responseDetail = response?.let { http ->
                    val body = try { http.body?.string()?.take(1800).orEmpty() }
                    catch (_: Exception) { "" }
                    // The Cloudflare relay wraps Google's handshake rejection in a
                    // 502 JSON envelope. Unwrap it so the user sees Google's real
                    // status and diagnostic message, not just the proxy status.
                    val parsed = runCatching { JSONObject(body) }.getOrNull()
                    val upstream = parsed?.optInt("upstreamStatus", 0) ?: 0
                    val upstreamDetail = parsed?.optString("detail").orEmpty()
                    val likelyCause = parsed?.optString("likelyCause").orEmpty()
                    val upstreamStatusText = parsed?.optString("upstreamStatusText").orEmpty()
                    val diagnosticId = parsed?.optString("diagnosticId").orEmpty()
                    val effectiveStatus = if (upstream > 0) upstream else http.code
                    if (effectiveStatus in setOf(400, 401, 403, 404, 429, 500, 502, 503)) {
                        val hint = when (effectiveStatus) {
                            400 -> "درخواست یا تنظیمات نشست نامعتبر است؛ متن خطای Google را بررسی کنید."
                            401 -> "کلید API نامعتبر یا غیرفعال است؛ کلید AI Studio را بررسی کنید."
                            403 -> "گوگل دسترسی را رد کرده است؛ نوع احراز هویت، محدودیت کلید، فعال بودن API و دسترسی پروژه را بررسی کنید."
                            404 -> "مدل یا مسیر Live برای این API در دسترس نیست."
                            429 -> "سهمیه یا نرخ درخواست‌های Gemini تمام شده است."
                            500, 502, 503 -> "سرویس بالادستی یا واسط موقتاً خطا داده است."
                            else -> "پاسخ ردشده از سرویس بالادستی Google."
                        }
                        "Gemini HTTP $effectiveStatus: ${upstreamDetail.ifBlank { likelyCause.ifBlank { upstreamStatusText.ifBlank { parsed?.optString("message").orEmpty().ifBlank { http.message } } } }}. $hint" +
                            if (diagnosticId.isNotBlank()) " شناسه پیگیری: $diagnosticId" else ""
                    } else "HTTP ${http.code} ${http.message}" + if (body.isNotBlank()) ": $body" else ""
                }.orEmpty()
                val detail = if (responseDetail.isNotBlank()) responseDetail
                    else (t.localizedMessage ?: "اتصال شبکه قطع شد")
                ready.completeExceptionally(IOException(detail, t))
                if (socket === webSocket) socket = null
                if (!closed.get()) onStatus("اتصال دوبله زنده قطع شد: $detail")
                discardStaleAudio()
                if (hasConnected && !closed.get()) scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                // A server-side close during setup (e.g. 1007 invalid model or 1008
                // auth/quota) must fail connect() immediately instead of waiting out
                // the 30-second setupComplete timeout.
                if (!ready.isCompleted) {
                    ready.completeExceptionally(
                        IOException("نشست Gemini بسته شد ($code): ${reason.ifBlank { "بدون دلیل" }}")
                    )
                }
                if (socket === webSocket) socket = null
                if (!closed.get()) onStatus("نشست دوبله زنده بسته شد ($code): $reason")
                discardStaleAudio()
                if (hasConnected && !closed.get()) scheduleReconnect()
            }
        })
        try {
            withTimeout(30_000) { ready.await() }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            socket?.cancel()
            socket = null
            throw IOException(
                "پس از ۳۰ ثانیه تأیید setupComplete از Gemini دریافت نشد. آدرس Worker، توکن SAFA_PROXY_TOKEN و دسترسی کلید Gemini به مدل $model را بررسی کنید.",
                e
            )
        } catch (e: Exception) {
            socket?.cancel()
            socket = null
            throw e
        }
    }

    /** Re-establish a dropped Live API socket with bounded exponential backoff. */
    private fun scheduleReconnect() {
        if (closed.get() || !reconnecting.compareAndSet(false, true)) return
        Thread({
            var waitMs = 1_000L
            while (!closed.get() && reconnecting.get()) {
                try {
                    Thread.sleep(waitMs)
                    if (closed.get()) break
                    onStatus("ارتباط اینترنت قطع شد؛ تلاش مجدد برای اتصال دوبله زنده…")
                    runBlocking { connect() }
                    return@Thread
                } catch (_: InterruptedException) {
                    break
                } catch (e: Exception) {
                    onStatus("اتصال مجدد دوبله ناموفق بود؛ تلاش بعدی انجام می‌شود.")
                    waitMs = (waitMs * 2).coerceAtMost(15_000L)
                }
            }
            reconnecting.set(false)
        }, "Safa-LiveTranslate-Reconnect").apply { isDaemon = true; start() }
    }

    /** Drop delayed input/output after a socket interruption; live dubbing must not replay old speech. */
    private fun discardStaleAudio() {
        inputQueue.clear()
        outputQueue.clear()
        runCatching { activeTrack?.pause() }
        runCatching { activeTrack?.flush() }
    }

    /** Called from the PCM tap. Never waits for network or playback. */
    fun sendAudio(samples16k: ShortArray) {
        if (closed.get() || samples16k.isEmpty()) return
        val copy = samples16k.copyOf()
        if (!inputQueue.offer(copy)) {
            inputQueue.poll()
            inputQueue.offer(copy)
        }
    }

    fun setOutputVolume(value: Float) {
        outputVolume = value.coerceIn(0f, 1f)
        runCatching { activeTrack?.setVolume(outputVolume) }
    }

    private fun sendInputLoop() {
        val frame = ShortArray(INPUT_CHUNK_SAMPLES)
        var filled = 0
        while (!closed.get()) {
            val samples = try { inputQueue.poll(500, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { break } ?: continue
            var offset = 0
            while (offset < samples.size && !closed.get()) {
                val count = minOf(frame.size - filled, samples.size - offset)
                samples.copyInto(frame, filled, offset, offset + count)
                filled += count
                offset += count
                if (filled == frame.size) {
                    val bytes = ByteArray(frame.size * 2)
                    for (i in frame.indices) {
                        val value = frame[i].toInt()
                        bytes[i * 2] = (value and 0xff).toByte()
                        bytes[i * 2 + 1] = ((value shr 8) and 0xff).toByte()
                    }
                    val packet = JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject()
                        .put("mimeType", "audio/pcm;rate=16000")
                        .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))))
                    // The Live API requires setupComplete before any realtimeInput.
                    val current = socket
                    if (hasConnected && current != null && !current.send(packet.toString())) {
                        onStatus("ارسال صدای شبکه ناموفق شد؛ اتصال دوباره برقرار می‌شود.")
                        if (socket === current) {
                            socket = null
                            current.cancel()
                        }
                        discardStaleAudio()
                        if (!closed.get()) scheduleReconnect()
                    }
                    filled = 0
                }
            }
        }
    }

    private fun playOutputLoop() {
        while (!closed.get()) {
            val pcm = try { outputQueue.poll(500, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { break } ?: continue
            try {
                val track = getOrCreateTrack()
                track.setVolume(outputVolume)
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                var offset = 0
                while (!closed.get() && offset < pcm.size) {
                    val written = track.write(pcm, offset, pcm.size - offset, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) throw IOException("نوشتن صدای دوبله در خروجی ناموفق بود: $written")
                    offset += written
                }
            } catch (e: Exception) {
                if (!closed.get()) onStatus("خطای پخش صدای ترجمه‌شده: ${e.localizedMessage ?: "نامشخص"}")
            }
        }
    }

    @Synchronized private fun getOrCreateTrack(): AudioTrack {
        activeTrack?.let { if (it.state == AudioTrack.STATE_INITIALIZED) return it }
        val minBuffer = AudioTrack.getMinBufferSize(
            OUTPUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        check(minBuffer > 0) { "اندازه بافر خروجی صوتی پشتیبانی نمی‌شود." }
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(OUTPUT_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build())
            // A one-second PCM16 buffer absorbs short scheduling jitter between chunks.
            // PCM16 mono uses two bytes per sample; OUTPUT_RATE * 2 bytes = 1 second.
            .setBufferSizeInBytes(maxOf(minBuffer, OUTPUT_RATE * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        check(track.state == AudioTrack.STATE_INITIALIZED) { "ساخت خروجی صدای دوبله ناموفق بود." }
        track.setVolume(outputVolume)
        activeTrack = track
        return track
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        socket?.close(1000, "SAFA TV dubbing stopped")
        socket = null
        inputQueue.clear()
        outputQueue.clear()
        inputWorker.interrupt()
        outputWorker.interrupt()
        runCatching { activeTrack?.pause() }
        runCatching { activeTrack?.flush() }
        runCatching { activeTrack?.release() }
        activeTrack = null
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }
}
