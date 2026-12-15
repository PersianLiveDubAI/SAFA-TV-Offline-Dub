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
import java.util.concurrent.Executors
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean

/** Gemini API Live Translate session. Input is PCM16 mono/16 kHz; output is PCM16 mono/24 kHz.
 * The Developer API key endpoint uses Gemini 3.5 Live Translate Preview.
 */
class GeminiLiveDubbing(
    private val apiKey: String,
    private val onStatus: (String) -> Unit,
    private val onTranscript: (String, String) -> Unit = { _, _ -> },
    initialOutputVolume: Float = 1f
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val ready = CompletableDeferred<Unit>()
    private val closed = AtomicBoolean(false)
    private val audioWriter = Executors.newSingleThreadExecutor()
    // OkHttp may close TLS sockets synchronously during pool eviction. Keep that work off the UI thread.
    private val cleanupExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "Safa-Gemini-Cleanup").apply { isDaemon = true }
    }
    // Never encode/base64 or serialize network messages on ExoPlayer's audio-render thread.
    private val audioSender = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        // The player callback must never block. A larger bounded queue absorbs
        // short scheduling/network stalls without immediately dropping audio.
        ArrayBlockingQueue<Runnable>(256),
        { task -> Thread(task, "Safa-Gemini-Audio-Sender").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy()
    )
    @Volatile private var socket: WebSocket? = null
    @Volatile private var outputTrack: AudioTrack? = null
    @Volatile private var outputStarted = false
    @Volatile private var outputVolume = initialOutputVolume.coerceIn(0f, 1f)
    private val inputFrame = ShortArray(1600) // 100 ms at 16 kHz
    private var inputFrameCount = 0
    private var outputBytesWritten = 0L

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
                // This app authenticates with a Gemini Developer API key on
                // generativelanguage.googleapis.com. Gemini 4 Live Translate is a
                // Vertex/Google Cloud OAuth model and cannot be called with this API-key
                // endpoint. Use the Gemini API Live Translate model instead.
                // Live Translate schema: transcription controls belong directly to
                // setup; only response modality and translationConfig belong to
                // generationConfig. Keeping them at the correct level is essential
                // for source/translated captions to be emitted.
                val setupPayload = JSONObject().put("setup", JSONObject()
                    .put("model", "models/gemini-3.5-live-translate-preview")
                    .put("inputAudioTranscription", JSONObject())
                    .put("outputAudioTranscription", JSONObject())
                    .put("generationConfig", JSONObject()
                        .put("responseModalities", JSONArray().put("AUDIO"))
                        .put("translationConfig", JSONObject()
                            .put("targetLanguageCode", "fa")
                            .put("echoTargetLanguage", true))))
                if (!webSocket.send(setupPayload.toString())) {
                    val failure = IOException("ارسال تنظیمات آغاز Gemini Live در صف WebSocket پذیرفته نشد.")
                    if (!ready.isCompleted) ready.completeExceptionally(failure)
                    onStatus(failure.message ?: "خطای ارسال تنظیمات Gemini")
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
                    val inputTranscript = server?.optJSONObject("inputTranscription")?.optString("text").orEmpty()
                    val outputTranscript = server?.optJSONObject("outputTranscription")?.optString("text")
                        ?: root.optJSONObject("outputTranscription")?.optString("text").orEmpty()
                    if (inputTranscript.isNotBlank() || outputTranscript.isNotBlank()) {
                        onTranscript(inputTranscript, outputTranscript)
                    }
                    if (server?.optBoolean("interrupted", false) == true) {
                        // Keep flush/pause ordered with PCM writes; doing this on the
                        // WebSocket callback thread races AudioTrack.write and chops audio.
                        runCatching {
                            audioWriter.execute {
                                runCatching {
                                    outputTrack?.pause()
                                    outputTrack?.flush()
                                    outputStarted = false
                                    outputBytesWritten = 0L
                                }
                            }
                        }
                    }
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
                // Consume but never render Google's HTML error page or any request URL.
                val responseText = runCatching { response?.body?.string().orEmpty() }.getOrDefault("")
                val serverHint = when {
                    responseText.contains("API_KEY_SERVICE_BLOCKED", true) -> "کلید برای Gemini API مجاز نیست."
                    responseText.contains("PERMISSION_DENIED", true) -> "پروژه اجازه استفاده از مدل را ندارد."
                    responseText.contains("RESOURCE_EXHAUSTED", true) -> "سهمیه یا محدودیت نرخ درخواست تمام شده است."
                    responseText.contains("SERVICE_DISABLED", true) -> "Gemini API در پروژه فعال نیست."
                    else -> "جزئیات پاسخ سرور در گزارش امن برنامه ثبت نشده است."
                }
                val detail = buildString {
                    append(t.localizedMessage ?: "خطای شبکه/API")
                    if (httpCode != null) append(" | HTTP $httpCode")
                    if (httpCode != null && httpCode >= 400) append(" | $serverHint")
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
                val failure = IllegalStateException("اتصال Gemini Live ناموفق بود: $friendly", t)
                if (!ready.isCompleted) ready.completeExceptionally(failure)
                if (!closed.get()) onStatus(failure.message ?: "اتصال Gemini Live ناموفق بود.")
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!ready.isCompleted) ready.completeExceptionally(IllegalStateException("Gemini Live اتصال را بست: $reason"))
                if (!closed.get()) onStatus("اتصال Gemini Live بسته شد.")
            }
        })
        try {
            // Allow slower mobile/VPN routes, but let the caller perform one clean
            // reconnect attempt after a true timeout.
            withTimeout(45_000) { ready.await() }
        } catch (e: TimeoutCancellationException) {
            socket?.close(1001, "Gemini setup timeout")
            throw IOException("مهلت آماده‌سازی Gemini Live تمام شد؛ شبکه یا سهمیه API را بررسی کنید.", e)
        } catch (e: Exception) {
            socket?.close(1001, "Gemini setup did not complete")
            throw e
        }
    }

    fun setOutputVolume(value: Float) {
        outputVolume = value.coerceIn(0f, 1f)
        runCatching { outputTrack?.setVolume(outputVolume) }
    }

    fun sendAudio(samples16k: ShortArray) {
        if (closed.get() || samples16k.isEmpty()) return
        // PlayerPcmTap publishes a fresh ShortArray for each callback; it is not
        // reused or mutated after publication, so queue it directly to avoid an
        // extra allocation/copy on ExoPlayer's real-time audio thread.
        runCatching {
            audioSender.execute {
                if (closed.get()) return@execute
                // ExoPlayer may deliver 5–20 ms processor blocks. Coalesce them into
                // regular 100 ms frames so the Live API receives a stable real-time cadence.
                var offset = 0
                while (offset < samples16k.size && !closed.get()) {
                    val take = minOf(inputFrame.size - inputFrameCount, samples16k.size - offset)
                    samples16k.copyInto(inputFrame, inputFrameCount, offset, offset + take)
                    inputFrameCount += take
                    offset += take
                    if (inputFrameCount == inputFrame.size) {
                        val bytes = ByteArray(inputFrame.size * 2)
                        for (i in inputFrame.indices) {
                            val value = inputFrame[i].toInt()
                            bytes[i * 2] = value.toByte()
                            bytes[i * 2 + 1] = (value shr 8).toByte()
                        }
                        val audio = JSONObject()
                            .put("mimeType", "audio/pcm;rate=16000")
                            .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
                        val accepted = socket?.send(
                            JSONObject().put("realtimeInput", JSONObject().put("audio", audio)).toString()
                        ) ?: false
                        if (!accepted) onStatus("ارسال صدای زنده به Gemini انجام نشد؛ وضعیت اتصال را بررسی کنید.")
                        inputFrameCount = 0
                    }
                }
            }
        }.onFailure { onStatus("صف ارسال صدای Gemini در دسترس نیست: ${it.localizedMessage ?: "خطای داخلی"}") }
    }

    @Synchronized private fun playPcm(bytes: ByteArray) {
        if (closed.get() || bytes.isEmpty()) return
        val track = outputTrack ?: run {
            val min = AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(min > 0) { "دستگاه خروجی PCM با نرخ ۲۴ کیلوهرتز را پشتیبانی نمی‌کند." }
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                // A 2-second device buffer absorbs short network jitter; playback starts after 250 ms.
                .setBufferSizeInBytes(maxOf(min * 4, 24000 * 2 * 2))
                .setTransferMode(AudioTrack.MODE_STREAM).build().also {
                    check(it.state == AudioTrack.STATE_INITIALIZED) { "ساخت AudioTrack ناموفق بود." }
                    it.setVolume(outputVolume)
                    outputTrack = it
                    outputStarted = false
                    outputBytesWritten = 0L
                }
        }
        // One FIFO writer serializes PCM chunks. Start playback only after 200 ms
        // is queued, avoiding an immediate underrun at the first network chunk.
        runCatching {
            audioWriter.execute {
                runCatching {
                    var offset = 0
                    while (!closed.get() && offset < bytes.size) {
                        val written = track.write(bytes, offset, bytes.size - offset, AudioTrack.WRITE_BLOCKING)
                        if (written <= 0) break
                        offset += written
                        outputBytesWritten += written
                        if (!outputStarted && outputBytesWritten >= 12000L) {
                            track.play()
                            outputStarted = true
                        }
                    }
                }.onFailure { if (!closed.get()) onStatus("خطای پخش صدای برگشتی Gemini: ${it.localizedMessage ?: "AudioTrack"}") }
            }
        }.onFailure { onStatus("صف صدای Gemini در دسترس نیست: ${it.localizedMessage ?: "خطای داخلی"}") }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        socket?.close(1000, "User disabled Gemini Live")
        audioSender.shutdownNow()
        audioWriter.shutdownNow()
        val trackToRelease = outputTrack
        outputTrack = null
        outputStarted = false
        inputFrameCount = 0
        // Lifecycle callbacks may run on the main thread. Release AudioTrack and
        // tear down OkHttp/TLS resources on the cleanup executor to avoid UI stalls
        // and NetworkOnMainThreadException during socket cleanup.
        runCatching {
            cleanupExecutor.execute {
                try {
                    runCatching { trackToRelease?.pause() }
                    runCatching { trackToRelease?.flush() }
                    runCatching { trackToRelease?.release() }
                    client.connectionPool.evictAll()
                } catch (_: Exception) {
                    // Cleanup must never crash the activity.
                } finally {
                    runCatching { client.dispatcher.executorService.shutdown() }
                    runCatching { cleanupExecutor.shutdown() }
                }
            }
        }.onFailure {
            // The session is already marked closed; cleanup failure is non-fatal.
        }
    }
}
