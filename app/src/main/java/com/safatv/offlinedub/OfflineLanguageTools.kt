package com.safatv.offlinedub

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.media.audiofx.AutomaticGainControl
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.tasks.await
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import android.util.Base64
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val OfflineGold = androidx.compose.ui.graphics.Color(0xFFFFD76A)
private val OfflineSoft = androidx.compose.ui.graphics.Color(0xFFFFF4D6)
private const val SAMPLE_RATE = 16000
private const val WHISPER_DIR = "safa-whisper-tiny-multilingual"
private const val PERSIAN_TTS_DIR = "vits-piper-fa_IR-gyro-medium"

private data class SpeechLanguage(val title: String, val translateCode: String, val whisperCode: String)

@Composable
fun OfflineLanguageTools(offlineDub: Boolean, onOfflineDubChange: (Boolean) -> Unit, onDubbingPlaybackChange: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val languages = remember {
        listOf(
            SpeechLanguage("فارسی", TranslateLanguage.PERSIAN, "fa"),
            SpeechLanguage("انگلیسی", TranslateLanguage.ENGLISH, "en"),
            SpeechLanguage("ترکی", TranslateLanguage.TURKISH, "tr"),
            SpeechLanguage("عربی", TranslateLanguage.ARABIC, "ar"),
            SpeechLanguage("فرانسوی", TranslateLanguage.FRENCH, "fr"),
            SpeechLanguage("آلمانی", TranslateLanguage.GERMAN, "de"),
            SpeechLanguage("اسپانیایی", TranslateLanguage.SPANISH, "es"),
            SpeechLanguage("روسی", TranslateLanguage.RUSSIAN, "ru"),
            SpeechLanguage("عبری", TranslateLanguage.HEBREW, "he")
        )
    }
    var selected by remember { mutableStateOf(languages[1]) }
    var recognizedText by remember { mutableStateOf("") }
    var translatedText by remember { mutableStateOf("") }
    var geminiKey by remember { mutableStateOf("") }
    var geminiKeyInput by remember { mutableStateOf("") }
    var geminiKeyStatus by remember { mutableStateOf("کلید Gemini تنظیم نشده؛ ترجمه آفلاین فعال می‌ماند.") }
    var useGemini by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf("ابتدا مدل تشخیص و صدای فارسی را دانلود کنید.") }
    var speechStatus by remember { mutableStateOf("مدل Whisper چندزبانه هنوز نصب نشده است.") }
    var voiceStatus by remember { mutableStateOf("صدای فارسی Piper هنوز نصب نشده است.") }
    var downloadingSpeech by remember { mutableStateOf(false) }
    var downloadingVoice by remember { mutableStateOf(false) }
    var speechProgress by remember { mutableFloatStateOf(0f) }
    var voiceProgress by remember { mutableFloatStateOf(0f) }
    val translationDownloaded = remember { mutableStateMapOf<String, Boolean>() }
    val translationDownloading = remember { mutableStateMapOf<String, Boolean>() }
    var modelReady by remember { mutableStateOf(false) }
    var voiceReady by remember { mutableStateOf(false) }
    var processing by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var recognizer by remember { mutableStateOf<OfflineRecognizer?>(null) }
    var tts by remember { mutableStateOf<OfflineTts?>(null) }
    var loopJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    fun whisperFilesDir(): File = File(context.filesDir, WHISPER_DIR)
    fun voiceFilesDir(): File = File(context.filesDir, PERSIAN_TTS_DIR)

    LaunchedEffect(Unit) {
        geminiKey = runCatching { loadGeminiApiKey(context) }.getOrDefault("")
        useGemini = geminiKey.isNotBlank()
        geminiKeyStatus = if (geminiKey.isNotBlank()) "کلید Gemini موجود است؛ ترجمه آنلاین هنگام اتصال دوبله به‌صورت خودکار انتخاب می‌شود." else "کلید Gemini تنظیم نشده؛ ترجمه آفلاین فعال می‌ماند."
        val w = whisperFilesDir()
        if (File(w, "tiny-encoder.int8.onnx").length() > 10_000_000 && File(w, "tiny-decoder.int8.onnx").length() > 80_000_000 && File(w, "tiny-tokens.txt").length() > 700_000) {
            modelReady = true
            speechStatus = "مدل چندزبانه Whisper نصب است؛ تشخیص محلی و بدون اینترنت انجام می‌شود."
        } else { w.deleteRecursively() }
        val v = voiceFilesDir()
        if (File(v, "fa_IR-gyro-medium.onnx").length() > 1_000_000 && File(v, "tokens.txt").length() > 100 && File(v, "espeak-ng-data").isDirectory && File(v, "espeak-ng-data").list()?.isNotEmpty() == true) {
            voiceReady = true
            voiceStatus = "صدای فارسی Gyro نصب و آماده است؛ به TTS سامسونگ وابسته نیست."
        } else { v.deleteRecursively() }
        languages.filter { it.translateCode != TranslateLanguage.PERSIAN }.forEach { language ->
            runCatching {
                val sourceModel = TranslateRemoteModel.Builder(language.translateCode).build()
                val persianModel = TranslateRemoteModel.Builder(TranslateLanguage.PERSIAN).build()
                translationDownloaded[language.translateCode] =
                    RemoteModelManager.getInstance().isModelDownloaded(sourceModel).await() &&
                    RemoteModelManager.getInstance().isModelDownloaded(persianModel).await()
            }.onFailure { translationDownloaded[language.translateCode] = false }
        }
    }

    fun stopEngines() {
        loopJob?.cancel()
        loopJob = null
        listening = false
        try { recognizer?.release() } catch (_: Exception) { }
        recognizer = null
        try { tts?.release() } catch (_: Exception) { }
        tts = null
    }

    DisposableEffect(context) {
        onDispose { stopEngines() }
    }

    suspend fun loadEngines(language: SpeechLanguage) = withContext(Dispatchers.Default) {
        val w = whisperFilesDir()
        val v = voiceFilesDir()
        require(File(w, "tiny-encoder.int8.onnx").isFile && File(w, "tiny-decoder.int8.onnx").isFile && File(w, "tiny-tokens.txt").isFile) {
            "فایل‌های Whisper ناقص هستند؛ ابتدا مدل تشخیص را دوباره نصب کنید."
        }
        require(File(v, "fa_IR-gyro-medium.onnx").isFile && File(v, "tokens.txt").isFile && File(v, "espeak-ng-data").isDirectory) {
            "فایل‌های صدای فارسی ناقص هستند؛ ابتدا صدای Gyro را دوباره نصب کنید."
        }
        val rec = OfflineRecognizer(
            config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = File(w, "tiny-encoder.int8.onnx").absolutePath,
                        decoder = File(w, "tiny-decoder.int8.onnx").absolutePath,
                        language = language.whisperCode,
                        task = "transcribe"
                    ),
                    tokens = File(w, "tiny-tokens.txt").absolutePath,
                    numThreads = 2,
                    provider = "cpu",
                    modelType = "whisper"
                )
            )
        )
        val voice = try { OfflineTts(
            config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = File(v, "fa_IR-gyro-medium.onnx").absolutePath,
                        tokens = File(v, "tokens.txt").absolutePath,
                        dataDir = File(v, "espeak-ng-data").absolutePath
                    ),
                    numThreads = 2,
                    debug = false,
                    provider = "cpu"
                ),
                maxNumSentences = 1
            )
        ) } catch (error: Exception) {
            try { rec.release() } catch (_: Exception) { }
            throw error
        }
        rec to voice
    }

    suspend fun speakPersian(text: String) = withContext(Dispatchers.Default) {
        val engine = tts ?: throw IllegalStateException("مدل صدای فارسی بارگذاری نشده است")
        val audio = engine.generateWithConfig(text, GenerationConfig(sid = 0, speed = 1.04f, silenceScale = 0.05f))
        // Trim only long trailing near-silence while preserving a short natural speech tail.
        val lastAudible = audio.samples.indexOfLast { kotlin.math.abs(it) > 0.004f }
        val trimmedEnd = if (lastAudible >= 0) minOf(audio.samples.size, lastAudible + audio.sampleRate / 10) else audio.samples.size
        val playbackSamples = if (trimmedEnd < audio.samples.size) audio.samples.copyOf(trimmedEnd) else audio.samples
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(audio.sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minBuffer = AudioTrack.getMinBufferSize(audio.sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuffer, audio.sampleRate / 4 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        try {
            track.play()
            var offset = 0
            while (offset < playbackSamples.size) {
                currentCoroutineContext().ensureActive()
                val written = track.write(playbackSamples, offset, playbackSamples.size - offset, AudioTrack.WRITE_BLOCKING)
                if (written < 0) throw IllegalStateException("پخش صدای فارسی ناموفق بود: $written")
                offset += written
            }
            while (track.playbackHeadPosition < playbackSamples.size) {
                currentCoroutineContext().ensureActive()
                kotlinx.coroutines.delay(80)
            }
        } finally {
            track.pause()
            track.flush()
            track.release()
        }
    }

    suspend fun translateWithGemini(sourceText: String, language: SpeechLanguage, apiKey: String): String = withContext(Dispatchers.IO) {
        val prompt = "Translate the following ${language.title} speech into natural, concise Persian (Farsi) for live dubbing. Return only the Persian translation, with no explanation, labels, or quotation marks. Preserve names and meaning.\n\n$sourceText"
        val body = org.json.JSONObject().put("contents", org.json.JSONArray().put(
            org.json.JSONObject().put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", prompt)))
        )).put("generationConfig", org.json.JSONObject().put("maxOutputTokens", 384))
        val connection = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"; connection.connectTimeout = 9000; connection.readTimeout = 15000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("x-goog-api-key", apiKey)
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val response = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val detail = runCatching { org.json.JSONObject(response).optJSONObject("error")?.optString("message") }.getOrNull().orEmpty()
                throw IllegalStateException("خطای Gemini ($code): ${detail.ifBlank { "کلید یا دسترسی API را بررسی کنید." }}")
            }
            val parts = org.json.JSONObject(response).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                ?: throw IllegalStateException("Gemini پاسخی برنگرداند.")
            val result = (0 until parts.length()).mapNotNull { parts.optJSONObject(it)?.optString("text") }.joinToString(" ").trim()
            result.ifBlank { throw IllegalStateException("متن ترجمه Gemini خالی است.") }
        } finally { connection.disconnect() }
    }

    suspend fun translateOffline(sourceText: String, language: SpeechLanguage): String {
        val translator = Translation.getClient(TranslatorOptions.Builder()
            .setSourceLanguage(language.translateCode)
            .setTargetLanguage(TranslateLanguage.PERSIAN).build())
        return try {
            val manager = RemoteModelManager.getInstance()
            val sourceModel = TranslateRemoteModel.Builder(language.translateCode).build()
            val persianModel = TranslateRemoteModel.Builder(TranslateLanguage.PERSIAN).build()
            val ready = manager.isModelDownloaded(sourceModel).await() &&
                manager.isModelDownloaded(persianModel).await()
            check(ready) { "مدل ترجمه آفلاین ${language.title} یا فارسی نصب نیست." }
            translator.translate(sourceText).await()
        } finally { translator.close() }
    }

    suspend fun translateAndSpeak(sourceText: String, language: SpeechLanguage) {
        if (sourceText.isBlank()) return
        recognizedText = sourceText
        val translated = when {
            language.translateCode == TranslateLanguage.PERSIAN -> sourceText
            useGemini && geminiKey.isNotBlank() -> {
                try {
                    val result = translateWithGemini(sourceText, language, geminiKey)
                    geminiKeyStatus = "Gemini آنلاین فعال است؛ ترجمه با کلید شخصی انجام شد."
                    result
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (onlineError: Exception) {
                    geminiKeyStatus = "Gemini در دسترس نبود؛ تلاش برای ترجمه آفلاین: ${onlineError.localizedMessage ?: "خطای شبکه/API"}"
                    try { translateOffline(sourceText, language) }
                    catch (offlineError: Exception) {
                        throw IllegalStateException("ترجمه Gemini ناموفق بود و مدل آفلاین هم آماده نیست. ${offlineError.localizedMessage ?: "مدل ترجمه را نصب کنید."}", onlineError)
                    }
                }
            }
            else -> translateOffline(sourceText, language)
        }
        translatedText = translated
        status = "ترجمه انجام شد؛ صدای فارسی در حال پخش است."
        onDubbingPlaybackChange(true)
        try { speakPersian(translated) } finally { onDubbingPlaybackChange(false) }
    }

    // High-pass rumble/DC removal plus restrained RMS normalization and a soft limiter.
    fun enhanceSpeechAudio(input: FloatArray): FloatArray {
        if (input.isEmpty()) return input
        val output = FloatArray(input.size)
        var previousInput = 0f
        var previousOutput = 0f
        var sumSquares = 0.0
        var peak = 0f
        for (i in input.indices) {
            val x = input[i]
            val y = (0.985f * (previousOutput + x - previousInput)).coerceIn(-1f, 1f)
            output[i] = y
            previousInput = x
            previousOutput = y
            sumSquares += y.toDouble() * y.toDouble()
            peak = maxOf(peak, kotlin.math.abs(y))
        }
        val rms = kotlin.math.sqrt(sumSquares / output.size).toFloat()
        if (rms > 0.0008f && peak > 0.001f) {
            val gain = (0.105f / rms).coerceIn(0.8f, 2.2f)
            for (i in output.indices) {
                val amplified = output[i] * gain
                // Smooth saturation avoids harsh clipping on sudden loud syllables.
                output[i] = (amplified / (1f + kotlin.math.abs(amplified) * 0.22f)).coerceIn(-0.92f, 0.92f)
            }
        }
        return output
    }


    suspend fun startOfflineLoop(language: SpeechLanguage) {
        val permission = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
        check(permission == PackageManager.PERMISSION_GRANTED) { "مجوز میکروفون لازم است." }
        val (newRecognizer, newTts) = loadEngines(language)
        recognizer = newRecognizer
        tts = newTts
        speechStatus = "Whisper آفلاین فعال است (${language.title})."
        voiceStatus = "Piper/Gyro فارسی فعال است."
        listening = true
        status = "شنود هوشمند فعال است؛ گفتار با مکث کوتاه پردازش می‌شود."

        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        check(minBytes > 0) { "گوشی نرخ نمونه‌برداری ۱۶ کیلوهرتز را پشتیبانی نمی‌کند." }
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBytes * 3, SAMPLE_RATE * 3)
        )
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { "راه‌اندازی میکروفون ناموفق بود." }

        // Use the platform's speech-processing effects when the device exposes them.
        val aec = runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true } else null }.getOrNull()
        val ns = runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true } else null }.getOrNull()
        val agc = runCatching { if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(recorder.audioSessionId)?.apply { enabled = true } else null }.getOrNull()

        val shortBuffer = ShortArray(1024) // 64 ms at 16 kHz for finer phrase boundaries.
        val phrase = ArrayList<Float>(SAMPLE_RATE * 6)
        val preRoll = FloatArray(SAMPLE_RATE * 24 / 100) // retain 240 ms before speech onset
        var preWrite = 0
        var preCount = 0
        var quietSamples = 0
        var speechSamples = 0
        var speechSeen = false
        var noiseFloor = 0.0022f
        val endSilenceSamples = (SAMPLE_RATE * 0.48f).toInt() // 480 ms target; VAD reads in 64 ms blocks.
        val maxPhraseSamples = SAMPLE_RATE * 6

        try {
            recorder.startRecording()
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = recorder.read(shortBuffer, 0, shortBuffer.size, AudioRecord.READ_BLOCKING)
                currentCoroutineContext().ensureActive()
                if (count <= 0) continue

                var energy = 0.0
                for (i in 0 until count) {
                    val sample = shortBuffer[i].toFloat() / 32768.0f
                    energy += sample * sample
                }
                val rms = kotlin.math.sqrt(energy / count).toFloat()
                val threshold = maxOf(0.0024f, noiseFloor * 2.15f)
                val voiced = rms > threshold

                if (!speechSeen) {
                    if (!voiced) {
                        // Slowly follow changing room noise, but never let the threshold run away.
                        noiseFloor = (noiseFloor * 0.94f + rms * 0.06f).coerceIn(0.0006f, 0.009f)
                        for (i in 0 until count) {
                            preRoll[preWrite] = shortBuffer[i].toFloat() / 32768.0f
                            preWrite = (preWrite + 1) % preRoll.size
                            if (preCount < preRoll.size) preCount++
                        }
                    } else {
                        speechSeen = true
                        quietSamples = 0
                        speechSamples = 0
                        phrase.clear()
                        // Copy the complete 240 ms pre-roll before appending the current speech block.
                        val startAt = if (preCount == preRoll.size) preWrite else 0
                        repeat(preCount) { n -> phrase.add(preRoll[(startAt + n) % preRoll.size]) }
                    }
                }

                if (speechSeen) {
                    for (i in 0 until count) phrase.add(shortBuffer[i].toFloat() / 32768.0f)
                    if (voiced) {
                        speechSamples += count
                        quietSamples = 0
                    } else {
                        quietSamples += count
                    }
                }

                val endBySilence = speechSeen && speechSamples >= SAMPLE_RATE / 3 && quietSamples >= endSilenceSamples
                val endByLength = speechSeen && phrase.size >= maxPhraseSamples
                if (endBySilence || endByLength) {
                    currentCoroutineContext().ensureActive()
                    // Trim the trailing silence that otherwise makes Whisper slower and less stable.
                    val trim = minOf(quietSamples, phrase.size)
                    val usable = (phrase.size - trim).coerceAtLeast(SAMPLE_RATE / 4)
                    val rawAudio = FloatArray(usable) { phrase[it] }
                    val audio = enhanceSpeechAudio(rawAudio)
                    phrase.clear()
                    speechSeen = false
                    quietSamples = 0
                    speechSamples = 0
                    preCount = 0
                    preWrite = 0

                    processing = true
                    listening = false
                    status = "در حال تشخیص و ترجمه گفتار…"
                    // Avoid feeding the generated Persian voice back into the microphone.
                    recorder.stop()
                    try {
                        val stream = newRecognizer.createStream()
                        try {
                            stream.acceptWaveform(audio, SAMPLE_RATE)
                            newRecognizer.decode(stream)
                            val text = newRecognizer.getResult(stream).text.trim()
                            if (text.isNotBlank()) {
                                translateAndSpeak(text, language)
                            } else {
                                status = "گفتار واضحی تشخیص داده نشد؛ دوباره صحبت کنید."
                            }
                        } finally { stream.release() }
                    } catch (e: Exception) {
                        status = "خطای پردازش گفتار: ${e.localizedMessage ?: "نامشخص"}"
                    } finally {
                        processing = false
                        currentCoroutineContext().ensureActive()
                        recorder.startRecording()
                        listening = true
                        if (!offlineDub) break
                        status = "آماده دریافت گفتار بعدی."
                    }
                }
            }
        } finally {
            try { recorder.stop() } catch (_: Exception) { }
            recorder.release()
            runCatching { aec?.release() }
            runCatching { ns?.release() }
            runCatching { agc?.release() }
        }
    }


    suspend fun downloadWhisper() = withContext(Dispatchers.IO) {
        val archive = File(context.cacheDir, "sherpa-onnx-whisper-tiny.tar.bz2")
        val staging = File(context.filesDir, "$WHISPER_DIR-staging")
        val destination = whisperFilesDir()
        staging.deleteRecursively(); staging.mkdirs()
        downloadFile(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.tar.bz2",
            archive
        ) { done, total -> speechProgress = if (total > 0) (0.82f * done.toFloat() / total).coerceIn(0f, 0.82f) else 0f }
        speechProgress = 0.86f
        speechStatus = "دانلود کامل شد؛ در حال استخراج فایل‌های Whisper…"
        extractTarBz2(archive, staging) { name, bytes -> speechStatus = "در حال استخراج Whisper: $name (${bytes / (1024 * 1024)} مگابایت)" }
        speechProgress = 0.92f
        val encoder = staging.walkTopDown().firstOrNull { it.name == "tiny-encoder.int8.onnx" }
            ?: error("فایل encoder در بسته Whisper پیدا نشد")
        val modelDir = encoder.parentFile ?: error("پوشه مدل Whisper نامعتبر است")
        require(File(modelDir, "tiny-encoder.int8.onnx").length() > 10_000_000 &&
            File(modelDir, "tiny-decoder.int8.onnx").length() > 80_000_000 &&
            File(modelDir, "tiny-tokens.txt").length() > 700_000) { "بسته Whisper ناقص است؛ دوباره دانلود کنید." }
        speechProgress = 0.96f
        speechStatus = "فایل‌های Whisper معتبرند؛ در حال نصب نهایی مدل…"
        val installStage = File(context.filesDir, "$WHISPER_DIR-installing")
        installStage.deleteRecursively(); installStage.mkdirs()
        listOf("tiny-encoder.int8.onnx", "tiny-decoder.int8.onnx", "tiny-tokens.txt").forEach { name ->
            File(modelDir, name).copyTo(File(installStage, name), overwrite = true)
        }
        installDirectoryAtomically(installStage, destination)
        archive.delete(); staging.deleteRecursively()
    }

    suspend fun downloadPersianVoice() = withContext(Dispatchers.IO) {
        val destination = voiceFilesDir()
        val archive = File(context.cacheDir, "$PERSIAN_TTS_DIR.tar.bz2")
        val staging = File(context.filesDir, "$PERSIAN_TTS_DIR-staging")
        staging.deleteRecursively(); staging.mkdirs()
        downloadFile("https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$PERSIAN_TTS_DIR.tar.bz2", archive) { done, total ->
            voiceProgress = if (total > 0) (0.82f * done.toFloat() / total).coerceIn(0f, 0.82f) else 0f
        }
        voiceProgress = 0.86f
        voiceStatus = "دانلود کامل شد؛ در حال استخراج صدای Gyro…"
        extractTarBz2(archive, staging) { name, bytes -> voiceStatus = "در حال استخراج Piper/Gyro: $name (${bytes / (1024 * 1024)} مگابایت)" }
        voiceProgress = 0.92f
        val model = staging.walkTopDown().firstOrNull { it.name == "fa_IR-gyro-medium.onnx" }
            ?: error("فایل صدای Gyro در بسته دانلودشده پیدا نشد")
        val source = model.parentFile ?: error("پوشه صدای فارسی نامعتبر است")
        require(File(source, "fa_IR-gyro-medium.onnx").length() > 1_000_000 &&
            File(source, "tokens.txt").length() > 100 &&
            File(source, "espeak-ng-data").isDirectory && File(source, "espeak-ng-data").list()?.isNotEmpty() == true) {
            "بسته صدای فارسی ناقص است؛ فایل مدل، tokens یا داده‌های eSpeak موجود نیست."
        }
        voiceProgress = 0.96f
        voiceStatus = "فایل‌های Piper معتبرند؛ در حال نصب نهایی صدا…"
        val installStage = File(context.filesDir, "$PERSIAN_TTS_DIR-installing")
        installStage.deleteRecursively()
        source.copyRecursively(installStage, overwrite = true)
        require(File(installStage, "fa_IR-gyro-medium.onnx").length() > 1_000_000 &&
            File(installStage, "tokens.txt").length() > 100 &&
            File(installStage, "espeak-ng-data").list()?.isNotEmpty() == true) { "اعتبارسنجی صدای فارسی ناموفق بود." }
        installDirectoryAtomically(installStage, destination)
        archive.delete(); staging.deleteRecursively()
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onOfflineDubChange(true) else status = "مجوز میکروفون داده نشد."
    }

    LaunchedEffect(offlineDub, selected, modelReady, voiceReady) {
        if (!offlineDub) {
            stopEngines()
            status = "دوبله آفلاین خاموش است."
            return@LaunchedEffect
        }
        if (!modelReady || !voiceReady) {
            status = "برای شروع، ابتدا مدل تشخیص و صدای فارسی را دانلود کنید."
            onOfflineDubChange(false)
            return@LaunchedEffect
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            onOfflineDubChange(false)
            return@LaunchedEffect
        }
        loopJob?.cancel()
        loopJob = scope.launch(Dispatchers.IO) {
            try { startOfflineLoop(selected) }
            catch (e: Exception) {
                status = "خطای موتور آفلاین: ${e.localizedMessage ?: "نامشخص"}"
                onOfflineDubChange(false)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("کلید شخصی Gemini (اختیاری)", color = OfflineGold, fontSize = 14.sp)
        OutlinedTextField(value = geminiKeyInput, onValueChange = { geminiKeyInput = it },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text(if (geminiKey.isBlank()) "کلید API خودتان را وارد کنید" else "کلید ذخیره شده؛ برای جایگزینی وارد کنید") },
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Button(onClick = {
                val candidate = geminiKeyInput.trim()
                if (candidate.isBlank()) geminiKeyStatus = "ابتدا کلید API را وارد کنید."
                else runCatching { saveGeminiApiKey(context, candidate); geminiKey = candidate; useGemini = true; geminiKeyInput = ""; geminiKeyStatus = "کلید رمزگذاری و ذخیره شد؛ Gemini برای ترجمه دوبله به‌صورت خودکار فعال است." }
                    .onFailure { geminiKeyStatus = "ذخیره کلید ناموفق بود: ${it.localizedMessage}" }
            }) { Text("ذخیره کلید") }
            OutlinedButton(onClick = {
                runCatching { clearGeminiApiKey(context); geminiKey = ""; geminiKeyInput = ""; useGemini = false; geminiKeyStatus = "کلید حذف شد؛ ترجمه آفلاین فعال است." }
                    .onFailure { geminiKeyStatus = "حذف کلید ناموفق بود." }
            }, enabled = geminiKey.isNotBlank()) { Text("حذف کلید") }
        }
        Text(geminiKeyStatus, color = OfflineSoft, fontSize = 12.sp)
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("ترجمه خودکار با Gemini (نیازمند اینترنت)", color = OfflineSoft, modifier = Modifier.weight(1f), fontSize = 13.sp)
            Switch(checked = useGemini, onCheckedChange = { useGemini = it }, enabled = geminiKey.isNotBlank())
        }
        Text("هر کاربر باید کلید API خودش را وارد کند؛ کلید داخل APK قرار ندارد و فقط روی همین دستگاه ذخیره می‌شود.", color = OfflineSoft, fontSize = 11.sp)
        Text("تشخیص گفتار و ترجمه/صداسازی آفلاین", color = OfflineGold, fontSize = 16.sp)
        Text("با ذخیره کلید شخصی، Gemini به‌صورت خودکار برای ترجمه هنگام اتصال دوبله استفاده می‌شود؛ اگر اینترنت یا Gemini قطع باشد، برنامه به ترجمه آفلاین نصب‌شده برمی‌گردد. تشخیص Whisper و صداسازی فارسی Piper/Gyro روی دستگاه انجام می‌شود. ورودی فعلی از میکروفون است، نه صدای داخلی پخش‌کننده.", color = OfflineSoft, fontSize = 14.sp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            items(languages) { item ->
                FilterChip(selected = selected == item, onClick = { selected = item }, label = { Text(item.title, fontSize = 14.sp) })
            }
        }
        Button(onClick = {
            if (offlineDub) onOfflineDubChange(false)
            else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) onOfflineDubChange(true)
            else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }, modifier = Modifier.fillMaxWidth()) {
            if (offlineDub) Icon(Icons.Default.Stop, null) else Icon(Icons.Default.Mic, null)
            Spacer(Modifier.width(7.dp)); Text(if (offlineDub) "قطع دوبله آفلاین" else "اتصال دوبله آفلاین")
        }
        Text(speechStatus, color = OfflineSoft, fontSize = 14.sp)
        Text(voiceStatus, color = OfflineSoft, fontSize = 14.sp)
        Text(status, color = OfflineGold, fontSize = 14.sp)
        if (recognizedText.isNotBlank()) Text("متن تشخیص‌داده‌شده: $recognizedText", color = OfflineSoft, fontSize = 14.sp)
        if (translatedText.isNotBlank()) {
            Text("خروجی فارسی: $translatedText", color = OfflineSoft, fontSize = 14.sp)
            OutlinedButton(onClick = { scope.launch { runCatching { onDubbingPlaybackChange(true); try { speakPersian(translatedText) } finally { onDubbingPlaybackChange(false) } }.onFailure { status = it.localizedMessage ?: "خطای پخش صدا" } } }) {
                Icon(Icons.Default.VolumeUp, null); Text("پخش دوباره صدای فارسی")
            }
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("۱) دانلود موتور تشخیص چندزبانه Whisper", color = OfflineGold, fontSize = 14.sp)
        Text("یک مدل چندزبانه برای فارسی، انگلیسی، ترکی، عربی، فرانسوی، آلمانی، اسپانیایی، روسی و عبری. حجم دانلود حدود ۱۰۴ مگابایت است.", color = OfflineSoft, fontSize = 14.sp)
        Button(enabled = !downloadingSpeech && !modelReady, onClick = {
            scope.launch {
                downloadingSpeech = true; speechProgress = 0f
                speechStatus = "در حال دریافت بسته رسمی Whisper؛ لطفاً برنامه را نبندید…"
                try { downloadWhisper(); modelReady = true; speechProgress = 1f; speechStatus = "✓ مدل Whisper نصب شد و آفلاین آماده است." }
                catch (e: Exception) { speechStatus = "دانلود Whisper ناموفق بود: ${e.localizedMessage ?: "خطا"}" }
                finally { downloadingSpeech = false }
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(if (modelReady) Icons.Default.CheckCircle else Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text(if (downloadingSpeech) "در حال دانلود Whisper…" else if (modelReady) "✓ مدل تشخیص نصب شده" else "دانلود مدل تشخیص گفتار")
        }
        if (downloadingSpeech) {
            if (speechProgress > 0f) LinearProgressIndicator(progress = { speechProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(if (speechProgress > 0f) if (speechProgress < 0.82f) "دریافت Whisper: ${(speechProgress / 0.82f * 100).toInt()}٪" else if (speechProgress < 0.96f) "استخراج و بررسی فایل‌های بزرگ Whisper؛ ممکن است چند دقیقه طول بکشد…" else "انتقال امن و نصب نهایی Whisper…" else "در حال دانلود Whisper…", color = OfflineGold, fontSize = 14.sp)
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("۲) دانلود صدای فارسی Piper", color = OfflineGold, fontSize = 14.sp)
        Text("صدای فارسی Gyro با موتور محلی Sherpa-ONNX؛ مستقل از موتور TTS گوشی. حجم بسته به نسخه مدل متغیر است.", color = OfflineSoft, fontSize = 14.sp)
        Button(enabled = !downloadingVoice && !voiceReady, onClick = {
            scope.launch {
                downloadingVoice = true; voiceProgress = 0f
                voiceStatus = "در حال دریافت بسته صدای Gyro…"
                try { downloadPersianVoice(); voiceReady = true; voiceProgress = 1f; voiceStatus = "✓ صدای فارسی Gyro نصب شد و آفلاین آماده است." }
                catch (e: Exception) { voiceStatus = "دانلود صدای فارسی ناموفق بود: ${e.localizedMessage ?: "خطا"}" }
                finally { downloadingVoice = false }
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(if (voiceReady) Icons.Default.CheckCircle else Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text(if (downloadingVoice) "در حال دانلود صدا…" else if (voiceReady) "✓ صدای فارسی نصب شده" else "دانلود صدای دوبله فارسی")
        }
        if (downloadingVoice) {
            if (voiceProgress > 0f) LinearProgressIndicator(progress = { voiceProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(if (voiceProgress > 0f) if (voiceProgress < 0.82f) "دریافت صدای Gyro: ${(voiceProgress / 0.82f * 100).toInt()}٪" else if (voiceProgress < 0.96f) "استخراج فایل‌های Piper/Gyro؛ ممکن است چند دقیقه طول بکشد…" else "انتقال امن و نصب نهایی صدای Gyro…" else "در حال دانلود صدای Gyro…", color = OfflineGold, fontSize = 14.sp)
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("دانلود زبان‌های ترجمه به فارسی", color = OfflineGold, fontSize = 14.sp)
        Text("این بخش همان Google ML Kit فعلی پروژه است؛ مدل ترجمه برای استفادهٔ بعدی آفلاین دانلود می‌شود.", color = OfflineSoft, fontSize = 14.sp)
        languages.filter { it.translateCode != TranslateLanguage.PERSIAN }.forEach { language ->
            val isDone = translationDownloaded[language.translateCode] == true
            val isBusy = translationDownloading[language.translateCode] == true
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("${language.title} ← فارسی", color = OfflineSoft, modifier = Modifier.weight(1f), fontSize = 14.sp)
                if (isDone) {
                    Icon(Icons.Default.CheckCircle, contentDescription = "دانلود شده", tint = androidx.compose.ui.graphics.Color(0xFF42D17A))
                    Text("دانلود شد", color = androidx.compose.ui.graphics.Color(0xFF42D17A), fontSize = 14.sp)
                } else {
                    TextButton(enabled = !isBusy, onClick = {
                        scope.launch {
                            translationDownloading[language.translateCode] = true
                            status = "در حال دانلود مدل ترجمه ${language.title}…"
                            val translator = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(language.translateCode).setTargetLanguage(TranslateLanguage.PERSIAN).build())
                            try {
                                translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
                                val sourceModel = TranslateRemoteModel.Builder(language.translateCode).build()
                                val persianModel = TranslateRemoteModel.Builder(TranslateLanguage.PERSIAN).build()
                                val manager = RemoteModelManager.getInstance()
                                val bothReady = manager.isModelDownloaded(sourceModel).await() && manager.isModelDownloaded(persianModel).await()
                                check(bothReady) { "مدل زبان مبدأ یا مدل فارسی هنوز نصب نشده است." }
                                translationDownloaded[language.translateCode] = true
                                status = "✓ مدل‌های ${language.title} و فارسی نصب شدند و ترجمه آفلاین آماده است."
                            } catch (e: Exception) {
                                status = "دانلود مدل ترجمه ${language.title} ناموفق بود: ${e.localizedMessage ?: "خطا"}"
                            } finally { translator.close(); translationDownloading[language.translateCode] = false }
                        }
                    }) { Icon(Icons.Default.Download, null); Text(if (isBusy) "در حال دانلود" else "دانلود", fontSize = 14.sp) }
                }
            }
            if (isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text("در حال دانلود مدل ${language.title}… (ML Kit درصد دقیق را ارائه نمی‌کند)", color = OfflineGold, fontSize = 14.sp)
            }
        }
    }
}

private fun extractTarBz2(archive: File, destination: File, onFileExtracted: (String, Long) -> Unit = { _, _ -> }) {
    require(archive.isFile && archive.length() > 1024L) { "فایل بسته دانلودشده خالی یا ناقص است." }
    val usable = destination.parentFile?.usableSpace ?: 0L
    require(usable == 0L || usable > maxOf(archive.length() * 2L, 128L * 1024L * 1024L)) {
        "فضای خالی حافظه برای استخراج کافی نیست؛ حداقل ${maxOf(archive.length() * 2L, 128L * 1024L * 1024L) / (1024 * 1024)} مگابایت فضای خالی لازم است."
    }
    FileInputStream(archive).use { input ->
        val magic = ByteArray(3)
        require(input.read(magic) == 3 && magic[0] == 'B'.code.toByte() && magic[1] == 'Z'.code.toByte() && magic[2] == 'h'.code.toByte()) {
            "فایل دریافتی آرشیو BZip2 معتبر نیست؛ دانلود را دوباره انجام دهید."
        }
    }
    val root = destination.canonicalFile
    root.mkdirs()
    var extractedFiles = 0
    TarArchiveInputStream(BZip2CompressorInputStream(FileInputStream(archive), true)).use { tar ->
        var entry = tar.nextTarEntry
        while (entry != null) {
            val out = File(root, entry.name).canonicalFile
            require(out.path.startsWith(root.path + File.separator) || out == root) { "مسیر نامعتبر در فایل فشرده" }
            require(tar.canReadEntryData(entry)) { "فایل ${entry.name} در آرشیو قابل خواندن نیست." }
            if (entry.isDirectory) {
                out.mkdirs()
            } else {
                // IMPORTANT: TarArchiveInputStream is a stream over the whole archive.
                // copyTo() drains every following TAR entry, so extraction appears to
                // reach 100% and then leaves missing/corrupt model files. Copy exactly
                // this entry's declared size before advancing to the next entry.
                require(entry.isFile && !entry.isSymbolicLink && !entry.isLink) { "نوع فایل پشتیبانی‌نشده در آرشیو: ${entry.name}" }
                require(entry.size >= 0L && entry.size <= 2L * 1024L * 1024L * 1024L) { "اندازه فایل ${entry.name} نامعتبر است." }
                out.parentFile?.mkdirs()
                var remaining = entry.size
                var written = 0L
                var lastReport = 0L
                FileOutputStream(out).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (remaining > 0L) {
                        val read = tar.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (read < 0) throw IllegalStateException("فایل ${entry.name} در آرشیو ناقص است.")
                        output.write(buffer, 0, read)
                        remaining -= read
                        written += read
                        if (written - lastReport >= 8L * 1024L * 1024L) {
                            onFileExtracted(entry.name, written)
                            lastReport = written
                        }
                    }
                    output.fd.sync()
                }
                extractedFiles++
                onFileExtracted(entry.name, entry.size)
            }
            entry = tar.nextTarEntry
        }
    }
    require(extractedFiles > 0 && destination.walkTopDown().any { it.isFile && it.length() > 0L }) {
        "استخراج آرشیو تمام شد اما هیچ فایل معتبری ایجاد نشد؛ بسته را دوباره دریافت کنید."
    }
}

private fun installDirectoryAtomically(source: File, destination: File) {
    val backup = File(destination.parentFile, destination.name + "-previous")
    backup.deleteRecursively()
    if (destination.exists()) {
        check(destination.renameTo(backup)) { "امکان نگهداری نسخه قبلی مدل وجود ندارد." }
    }
    try {
        check(source.renameTo(destination)) { "انتقال مدل نصب‌شده ناموفق بود." }
        backup.deleteRecursively()
    } catch (error: Exception) {
        if (!destination.exists() && backup.exists()) backup.renameTo(destination)
        throw error
    }
}

private fun downloadFile(url: String, destination: File, onProgress: (Long, Long) -> Unit = { _, _ -> }) {
    destination.parentFile?.mkdirs()
    val temporary = File(destination.parentFile, destination.name + ".part")
    var lastError: Exception? = null
    for (attempt in 0 until 4) {
        var connection: HttpURLConnection? = null
        try {
            val offset = if (temporary.exists()) temporary.length() else 0L
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 60000
                readTimeout = 180000
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) SAFA-TV/1.2")
                setRequestProperty("Accept", "application/octet-stream")
                setRequestProperty("Accept-Encoding", "identity")
                if (offset > 0) setRequestProperty("Range", "bytes=$offset-")
            }
            connection = conn
            conn.connect()
            val code = conn.responseCode
            if (code == 416 && offset > 0L) {
                temporary.delete()
                throw IllegalStateException("بخش قبلی دانلود با سرور هماهنگ نبود؛ دریافت از ابتدا تکرار می‌شود.")
            }
            if (code !in 200..299) {
                val detail = runCatching { conn.errorStream?.bufferedReader()?.use { it.readText().take(300) } }.getOrNull()
                throw IllegalStateException("خطای سرور $code${detail?.let { ": $it" } ?: ""}")
            }
            val append = offset > 0 && code == HttpURLConnection.HTTP_PARTIAL
            if (append && !conn.getHeaderField("Content-Range").orEmpty().startsWith("bytes $offset-")) {
                throw IllegalStateException("پاسخ ادامه دانلود معتبر نیست.")
            }
            if (offset > 0 && !append) temporary.delete()
            val initial = if (append) offset else 0L
            val responseLength = conn.contentLengthLong
            val total = if (responseLength > 0) initial + responseLength else -1L
            var done = initial
            conn.inputStream.use { input ->
                FileOutputStream(temporary, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        done += count
                        onProgress(done, total)
                    }
                    output.fd.sync()
                }
            }
            if (total > 0 && done != total) throw IllegalStateException("دانلود ناقص است؛ دریافت $done از $total بایت")
            if (temporary.length() == 0L) throw IllegalStateException("سرور فایل خالی فرستاد.")
            if (destination.exists()) destination.delete()
            check(temporary.renameTo(destination)) { "ذخیره فایل دانلودشده ناموفق بود." }
            onProgress(destination.length(), destination.length())
            return
        } catch (e: Exception) {
            lastError = e
            if (attempt == 3) break
            Thread.sleep(1000L * (attempt + 1))
        } finally {
            connection?.disconnect()
        }
    }
    throw IllegalStateException("دریافت پس از چند تلاش ناموفق بود: ${lastError?.localizedMessage ?: "خطای شبکه"}", lastError)
}


private const val GEMINI_KEY_ALIAS = "safa_gemini_api_key_v1"
private const val GEMINI_PREFS = "safa_gemini_secure"

private fun getGeminiEncryptionKey(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(GEMINI_KEY_ALIAS, null) as? SecretKey)?.let { return it }
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    generator.init(KeyGenParameterSpec.Builder(GEMINI_KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setRandomizedEncryptionRequired(true).build())
    return generator.generateKey()
}

private fun saveGeminiApiKey(context: Context, apiKey: String) {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, getGeminiEncryptionKey())
    val encrypted = Base64.encodeToString(cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
    context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE).edit().putString("ciphertext", encrypted).putString("iv", iv).apply()
}

private fun loadGeminiApiKey(context: Context): String {
    val prefs = context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE)
    val encrypted = prefs.getString("ciphertext", null) ?: return ""
    val iv = Base64.decode(prefs.getString("iv", ""), Base64.NO_WRAP)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, getGeminiEncryptionKey(), GCMParameterSpec(128, iv))
    return String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
}

private fun clearGeminiApiKey(context: Context) {
    context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(GEMINI_KEY_ALIAS) } }
}
