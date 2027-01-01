package com.safatv.offlinedub

import android.content.Context
import android.app.ActivityManager
import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.tasks.await
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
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
private const val WHISPER_DIR = "safa-whisper-base-multilingual"
private const val WHISPER_SMALL_ARCHIVE = "sherpa-onnx-whisper-small.tar.bz2"
private const val PERSIAN_TTS_DIR = "vits-piper-fa_IR-gyro-medium"
private val PERSIAN_VOICE_IDS = listOf("gyro", "ganji", "amir", "mana")
private const val MANA_MODEL_FILE = "fa_IR-mana-medium.onnx"
private const val MANA_CONFIG_FILE = "fa_IR-mana-medium.onnx.json"
private fun persianVoiceDir(context: Context, voiceId: String): File =
    if (voiceId == "gyro") File(context.filesDir, PERSIAN_TTS_DIR)
    else File(context.filesDir, "vits-piper-fa_IR-$voiceId-medium")
private fun persianVoiceModelName(voiceId: String) =
    if (voiceId == "mana") MANA_MODEL_FILE else "fa_IR-$voiceId-medium.onnx"

private fun createPersianTtsEngine(context: Context, voiceId: String): OfflineTts {
    val dir = persianVoiceDir(context, voiceId)
    return OfflineTts(
        config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = File(dir, persianVoiceModelName(voiceId)).absolutePath,
                    tokens = File(dir, "tokens.txt").absolutePath,
                    dataDir = File(dir, "espeak-ng-data").absolutePath
                ),
                numThreads = if (Runtime.getRuntime().availableProcessors() >= 6) 2 else 1,
                debug = false,
                provider = "cpu"
            ),
            maxNumSentences = 1
        )
    )
}


/**
 * Cleans repeated words caused by adjacent Whisper/VAD segments.
 * Only removes a multi-token overlap or a near-identical repeated segment;
 * a single repeated word is preserved because it may be legitimate dialogue.
 */
private fun removeAdjacentTranscriptRepeat(
    previous: String,
    current: String
): String {
    fun tokens(value: String): List<String> = value
        .replace('ي', 'ی')
        .replace('ك', 'ک')
        .replace(Regex("[\\u064B-\\u065F\\u0670]"), "")
        .lowercase()
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.isNotBlank() }

    val oldTokens = tokens(previous)
    val newTokens = tokens(current)
    if (newTokens.isEmpty()) return ""

    // Whisper can repeat the previous whole window with a few changed words.
    // Compare ordered token sequences (not sets: sets misclassify reordered speech).
    if (oldTokens.size >= 4 && newTokens.size >= 4) {
        val shorter = minOf(oldTokens.size, newTokens.size)
        val longer = maxOf(oldTokens.size, newTokens.size)
        var same = 0
        for (token in newTokens) if (token in oldTokens) same++
        val overlapRatio = same.toFloat() / newTokens.size.coerceAtLeast(1)
        val lengthRatio = shorter.toFloat() / longer.coerceAtLeast(1)
        if (overlapRatio >= 0.90f && lengthRatio >= 0.72f) return ""
    }

    // Remove only a meaningful suffix/prefix overlap (at least two words).
    val maxOverlap = minOf(oldTokens.size, newTokens.size, 12)
    var overlap = 0
    for (count in 2..maxOverlap) {
        if (oldTokens.takeLast(count) == newTokens.take(count)) overlap = count
    }
    if (overlap == 0) return current.trim()

    // Map the token overlap back to the original text without changing the rest.
    val words = current.trim().split(Regex("\\s+")).toMutableList()
    var removed = 0
    var index = 0
    while (index < words.size && removed < overlap) {
        val wordTokens = tokens(words[index])
        if (wordTokens.isNotEmpty()) removed += wordTokens.size
        index++
    }
    val cleaned = words.drop(index).joinToString(" ").trim()
    return cleaned.ifBlank { "" }
}

private data class SpeechLanguage(val title: String, val translateCode: String, val whisperCode: String)

@Composable
fun OfflineLanguageTools(
    offlineDub: Boolean,
    onOfflineDubChange: (Boolean) -> Unit,
    onDubbingPlaybackChange: (Boolean) -> Unit = {},
    geminiEnabled: Boolean = false,
    onGeminiToggle: (Boolean) -> Unit = {},
    onGeminiStateChange: (Boolean, Boolean, String) -> Unit = { _, _, _ -> },
    onGeminiTranscript: (String, String) -> Unit = { _, _ -> },
    onlineDubVolume: Float = 1f,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val offlineSpeechPlayer = remember { OfflineSpeechPlayer() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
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
            SpeechLanguage("عبری", TranslateLanguage.HEBREW, "he"),
            SpeechLanguage("چینی", TranslateLanguage.CHINESE, "zh"),
            SpeechLanguage("ژاپنی", TranslateLanguage.JAPANESE, "ja"),
            SpeechLanguage("کره‌ای", TranslateLanguage.KOREAN, "ko"),
            SpeechLanguage("هندی", TranslateLanguage.HINDI, "hi")
        )
    }
    var selected by remember { mutableStateOf(languages[1]) }
    var recognizedText by remember { mutableStateOf("") }
    var translatedText by remember { mutableStateOf("") }
    var geminiKey by remember { mutableStateOf("") }
    var geminiKeys by remember { mutableStateOf(listOf<String>()) }
    val geminiKeyInputs = remember { mutableStateListOf("", "", "", "", "", "", "", "", "", "") }
    val geminiKeyStates = remember { mutableStateListOf("idle", "idle", "idle", "idle", "idle", "idle", "idle", "idle", "idle", "idle") }
    var activeGeminiKeyIndex by remember { mutableIntStateOf(-1) }
    var geminiKeyStatus by remember { mutableStateOf("کلید Gemini تنظیم نشده؛ ترجمه آفلاین فعال می‌ماند.") }
    var useGemini by remember { mutableStateOf(false) }
    // Independent text-translation assist for the offline dubbing pipeline.
    // It never enables or changes the Gemini Live/online dubbing switch.
    var aiTranslationAssist by remember { mutableStateOf(true) }
    // Cloud neural TTS is an independent OFFLINE-dubbing assist; it never touches Gemini Live.
    var aiVoiceAssist by remember { mutableStateOf(false) }
    // Separate round-robin key cursor for offline text translation; never touches Gemini Live state.
    val offlineAiKeyCursor = remember { AtomicInteger(0) }
    val offlineAiVoiceKeyCursor = remember { AtomicInteger(0) }
    var testingOfflineAi by remember { mutableStateOf(false) }
    var offlineAiTestStatus by remember { mutableStateOf("آزمایش مستقل هوش مصنوعی دوبله آفلاین هنوز انجام نشده است.") }
    var liveSession by remember { mutableStateOf<GeminiLiveDubbing?>(null) }
    // ExoPlayer invokes PlayerAudioTap from its audio-render thread. Never read
    // Compose mutableState from that thread; use an atomic session reference.
    val liveSessionRef = remember { AtomicReference<GeminiLiveDubbing?>(null) }
    val liveAudioListener: (ShortArray) -> Unit = remember {
        { samples -> liveSessionRef.get()?.sendAudio(samples) }
    }
    var status by remember { mutableStateOf("ابتدا مدل تشخیص و صدای فارسی را دانلود کنید.") }
    var speechStatus by remember { mutableStateOf("مدل Whisper Base چندزبانه هنوز نصب نشده است.") }
    var voiceStatus by remember { mutableStateOf("صدای فارسی Piper هنوز نصب نشده است.") }
    var downloadingSpeech by remember { mutableStateOf(false) }
    var downloadingVoice by remember { mutableStateOf(false) }
    var speechProgress by remember { mutableFloatStateOf(0f) }
    var voiceProgress by remember { mutableFloatStateOf(0f) }
    var speakerModelReady by remember { mutableStateOf(false) }
    var downloadingSpeakerModel by remember { mutableStateOf(false) }
    var speakerModelProgress by remember { mutableFloatStateOf(0f) }
    var speakerModelStatus by remember { mutableStateOf("موتور تشخیص هویت گوینده هنوز نصب نشده است.") }
    val translationDownloaded = remember { mutableStateMapOf<String, Boolean>() }
    // Reuse ML Kit translators between phrases; creating/closing one per phrase adds avoidable latency.
    val translatorCache = remember { mutableMapOf<String, Translator>() }
    val verifiedTranslationLanguages = remember { ConcurrentHashMap.newKeySet<String>() }
    val translationDownloading = remember { mutableStateMapOf<String, Boolean>() }
    var modelReady by remember { mutableStateOf(false) }
    var smallModelReady by remember { mutableStateOf(false) }
    var voiceReady by remember { mutableStateOf(false) }
    var localAssetsChecked by remember { mutableStateOf(false) }
    var selectedVoiceId by remember { mutableStateOf("gyro") }
    var voiceMenuExpanded by remember { mutableStateOf(false) }
    var speechSpeed by remember { mutableFloatStateOf(0.90f) }
    var speechPauseMs by remember { mutableIntStateOf(300) }
    var processing by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var recognizer by remember { mutableStateOf<OfflineRecognizer?>(null) }
    var tts by remember { mutableStateOf<OfflineTts?>(null) }
    var loopJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var recording by remember { mutableStateOf(false) }
    var recordingStatus by remember { mutableStateOf("ضبط میکس خاموش است.") }
    var originalRecordVolume by remember { mutableFloatStateOf(0.35f) }
    var dubRecordVolume by remember { mutableFloatStateOf(1.0f) }
    val originalRecordGain = remember { AtomicReference(0.35f) }
    val dubRecordGain = remember { AtomicReference(1.0f) }
    val mixRecorder = remember { AtomicReference<OfflineMixRecorder?>(null) }
    val recordListener: (ShortArray) -> Unit = remember {
        { samples -> mixRecorder.get()?.write(samples, SAMPLE_RATE, false, originalRecordGain.get()) }
    }

    fun whisperFilesDir(): File = File(context.filesDir, WHISPER_DIR)
    val speakerDiarizer = remember { SpeakerDiarizationEngine(context) }
    fun voiceFilesDir(): File = persianVoiceDir(context, selectedVoiceId)
    fun isPersianVoiceInstalled(voiceId: String): Boolean {
        val dir = persianVoiceDir(context, voiceId)
        return File(dir, persianVoiceModelName(voiceId)).length() > 1_000_000 &&
            File(dir, "tokens.txt").length() > 100 &&
            File(dir, "espeak-ng-data").isDirectory &&
            File(dir, "espeak-ng-data").list()?.isNotEmpty() == true
    }

    LaunchedEffect(Unit) {
        val prefs = context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE)
        aiTranslationAssist = prefs.getBoolean("offline_ai_translation_assist", true)
        aiVoiceAssist = prefs.getBoolean("offline_ai_voice_assist", false)
        speechSpeed = prefs.getFloat("offline_speech_speed", 0.90f).coerceIn(0.80f, 1.15f)
        speechPauseMs = prefs.getInt("offline_speech_pause_ms", 300).coerceIn(0, 700)
        selectedVoiceId = prefs.getString("offline_persian_voice", "gyro")?.takeIf { it in PERSIAN_VOICE_IDS } ?: "gyro"
        speakerModelReady = speakerDiarizer.isInstalled()
        if (speakerModelReady) speakerModelStatus = "✓ موتور تشخیص گوینده از قبل روی دستگاه نصب است."
    }

    LaunchedEffect(geminiEnabled, geminiKeys) {
        if (geminiKeys.isNotEmpty()) {
            useGemini = geminiEnabled
            context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean("enabled", geminiEnabled).commit()
        } else {
            useGemini = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            PlayerAudioTap.removeListener(recordListener)
            mixRecorder.getAndSet(null)?.finish()
            PlayerAudioTap.removeListener(liveAudioListener)
            liveSessionRef.getAndSet(null)?.close()
            liveSession = null
        }
    }

    LaunchedEffect(geminiEnabled, geminiKeys) {
        PlayerAudioTap.removeListener(liveAudioListener)
        liveSessionRef.getAndSet(null)?.close()
        liveSession = null
        if (!geminiEnabled || geminiKeys.isEmpty()) {
            if (geminiKeys.isNotEmpty()) {
                geminiKeyStatus = "کلید ذخیره است؛ Gemini Live خاموش است."
                onGeminiStateChange(true, false, geminiKeyStatus)
            }
            return@LaunchedEffect
        }
        val statusCallback: (String) -> Unit = { message ->
            mainHandler.post {
                // Status callbacks never change the requested switch.
                geminiKeyStatus = message
                status = message
            }
        }
        val transcriptCallback: (String, String) -> Unit = { sourceTranscript, translatedTranscript ->
            mainHandler.post {
                if (sourceTranscript.isNotBlank()) recognizedText = sourceTranscript
                if (translatedTranscript.isNotBlank()) translatedText = translatedTranscript
                onGeminiTranscript(sourceTranscript, translatedTranscript)
            }
        }
        var connectedSession: GeminiLiveDubbing? = null
        var lastFailure: Exception? = null
        val keyFailureDetails = mutableListOf<String>()
        activeGeminiKeyIndex = -1
        var attempt = 0
        var retryNetwork = true
        while (connectedSession == null && attempt < 5 && retryNetwork) {
            var onlyCredentialOrQuotaFailures = true
            geminiKeyStates.indices.forEach { geminiKeyStates[it] = if (it < geminiKeys.size) "idle" else "empty" }
            for ((keyIndex, candidateKey) in geminiKeys.withIndex()) {
                geminiKeyStates[keyIndex] = "testing"
                val candidateSession = GeminiLiveDubbing(
                    apiKey = candidateKey,
                    onStatus = statusCallback,
                    onTranscript = transcriptCallback,
                    initialOutputVolume = onlineDubVolume
                )
                try {
                    geminiKeyStatus = if (attempt == 0)
                        "در حال آزمایش کلید AI شماره ${keyIndex + 1} از ${geminiKeys.size}…"
                    else "تلاش مجدد شبکه ${attempt + 1} از 5؛ کلید ${keyIndex + 1}…"
                    status = geminiKeyStatus
                    candidateSession.connect()
                    connectedSession = candidateSession
                    activeGeminiKeyIndex = keyIndex
                    geminiKeyStates[keyIndex] = "connected"
                    geminiKeyStatus = "اتصال با کلید شماره ${keyIndex + 1} موفق شد؛ دوبله زنده فعال است."
                    break
                } catch (cancelled: CancellationException) {
                    candidateSession.close()
                    throw cancelled
                } catch (e: Exception) {
                    candidateSession.close()
                    lastFailure = e
                    val detail = e.localizedMessage ?: "خطای نامشخص"
                    keyFailureDetails += "کلید ${keyIndex + 1}: $detail"
                    geminiKeyStates[keyIndex] = "failed"
                    // A rejected/limited key must not stop the remaining saved keys.
                    // Structural request/model errors are shared by every key and should stop immediately.
                    // Only 401 means this particular key is invalid and justifies
                    // trying another saved key. A 403 is usually project/API access
                    // policy; 429 is quota/rate limiting. Cycling ten keys for either
                    // shared condition only flashes the indicators and cannot repair it.
                    val invalidKey = detail.contains("Gemini HTTP 401", true) ||
                        detail.contains("API_KEY_INVALID", true)
                    val sharedOrTemporaryFailure =
                        detail.contains("Gemini HTTP 400", true) ||
                        detail.contains("Gemini HTTP 403", true) ||
                        detail.contains("Gemini HTTP 404", true) ||
                        detail.contains("Gemini HTTP 429", true) ||
                        detail.contains("PERMISSION_DENIED", true) ||
                        detail.contains("RESOURCE_EXHAUSTED", true)
                    if (sharedOrTemporaryFailure || !invalidKey) {
                        retryNetwork = false
                        onlyCredentialOrQuotaFailures = false
                    }
                }
                if (connectedSession != null) break
            }
            // If every saved key was rejected or rate-limited, do not cycle through
            // the same ten keys five times. Leave the switch enabled for a later manual retry.
            if (connectedSession == null && onlyCredentialOrQuotaFailures) retryNetwork = false
            if (connectedSession == null && retryNetwork && attempt < 4) {
                attempt++
                val waitMs = when (attempt) { 1 -> 1_000L; 2 -> 2_000L; 3 -> 4_000L; else -> 8_000L }
                geminiKeyStatus = "اتصال شبکه برقرار نشد؛ تلاش مجدد خودکار تا ${attempt + 1} از 5…"
                status = geminiKeyStatus
                delay(waitMs)
            }
        }
        val session = connectedSession
        if (session != null) {
            liveSessionRef.set(session)
            liveSession = session
            PlayerAudioTap.addListener(liveAudioListener)
            onGeminiStateChange(true, true, geminiKeyStatus)
        } else {
            val e = lastFailure ?: IllegalStateException("هیچ کلید AI ذخیره نشده است.")
            val detail = e.localizedMessage ?: "خطای شبکه یا API"
            geminiKeyStatus = if (detail.contains("Unable to resolve host", ignoreCase = true) || detail.contains("UnknownHost", ignoreCase = true))
                "DNS گوشی سرور Gemini را پیدا نکرد؛ اینترنت، DNS خصوصی یا VPN را بررسی کنید. همه کلیدهای ذخیره‌شده محفوظ هستند."
            else "اتصال با همه کلیدهای ذخیره‌شده ناموفق بود. آخرین خطا: $detail" +
                if (keyFailureDetails.isNotEmpty()) "\n" + keyFailureDetails.takeLast(4).joinToString("\n") else ""
            // Keep the user's requested Live switch enabled. A later toggle or
            // network retry can reconnect without silently changing preferences.
            onGeminiStateChange(geminiKeys.isNotEmpty(), false, geminiKeyStatus)
        }
    }

    LaunchedEffect(onlineDubVolume) { liveSession?.setOutputVolume(onlineDubVolume) }

    LaunchedEffect(Unit) {
        try {
            geminiKeys = loadGeminiApiKeys(context).take(10)
            geminiKey = geminiKeys.firstOrNull().orEmpty()
            aiTranslationAssist = context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE)
                .getBoolean("offline_ai_translation_assist", true)
            geminiKeyInputs.indices.forEach { index -> geminiKeyInputs[index] = "" }
            useGemini = geminiKeys.isNotEmpty() &&
                context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE).getBoolean("enabled", false)
            onGeminiToggle(useGemini)
            geminiKeyStatus = if (geminiKeys.isNotEmpty() && useGemini) "کلید بازیابی شد؛ اتصال Gemini Live خودکار آغاز می‌شود…" else if (geminiKeys.isNotEmpty()) "کلیدهای AI بازیابی شدند؛ Gemini Live خاموش است." else "کلید Gemini تنظیم نشده؛ حالت آفلاین در دسترس است."
            onGeminiStateChange(geminiKeys.isNotEmpty(), useGemini, geminiKeyStatus)
        } catch (e: Exception) {
            geminiKey = ""
            geminiKeys = emptyList()
            useGemini = false
            onGeminiToggle(false)
            geminiKeyStatus = "کلید رمزگذاری‌شده بازیابی نشد؛ داده قبلی پاک نشده است. کلید را دوباره ذخیره کنید."
            onGeminiStateChange(true, false, geminiKeyStatus)
        }
        val w = whisperFilesDir()
        val baseInstalled = File(w, "base-encoder.int8.onnx").length() > 10_000_000 &&
            File(w, "base-decoder.int8.onnx").length() > 80_000_000 &&
            File(w, "base-tokens.txt").length() > 700_000
        smallModelReady = File(w, "small-encoder.int8.onnx").length() > 90_000_000 &&
            File(w, "small-decoder.int8.onnx").length() > 200_000_000 &&
            File(w, "small-tokens.txt").length() > 700_000
        modelReady = baseInstalled || smallModelReady
        if (modelReady) {
            speechStatus = if (smallModelReady) "Whisper Small چندزبانه نصب است؛ روی گوشی‌های دارای حافظه کافی با دقت بالاتر فعال می‌شود."
                else "Whisper Base چندزبانه نصب است؛ تشخیص محلی و بدون اینترنت آماده است."
        } else { w.deleteRecursively() }
        voiceReady = isPersianVoiceInstalled(selectedVoiceId)
        voiceStatus = if (voiceReady) "صدای فارسی ${selectedVoiceId.uppercase()} نصب است و کاملاً محلی اجرا می‌شود."
            else "صدای ${selectedVoiceId.uppercase()} هنوز نصب نشده است؛ برای دریافت آن از گزینه دانلود استفاده کنید."
        // Do not let a quick tap race the asynchronous disk scan and switch offlineDub back off.
        localAssetsChecked = true
        languages.filter { it.translateCode != TranslateLanguage.PERSIAN }.forEach { language ->
            runCatching {
                val sourceModel = TranslateRemoteModel.Builder(language.translateCode).build()
                translationDownloaded[language.translateCode] =
                    RemoteModelManager.getInstance().isModelDownloaded(sourceModel).await()
            }.onFailure { translationDownloaded[language.translateCode] = false }
        }
    }

    fun stopEngines() {
        // The loop owns and releases its native Sherpa handles in its finally block.
        // Keep the Job reference until completion so disposal can wait before releasing
        // AudioTrack; clearing it here used to create a release-vs-write race.
        val running = loopJob
        running?.cancel()
        if (running != null) {
            running.invokeOnCompletion {
                if (loopJob === running) loopJob = null
            }
        }
        listening = false
    }

    DisposableEffect(context) {
        onDispose {
            val runningLoop = loopJob
            runningLoop?.cancel()
            if (runningLoop != null) {
                // AudioTrack must not be released while the IO worker is inside write().
                runningLoop.invokeOnCompletion { offlineSpeechPlayer.release() }
            } else {
                offlineSpeechPlayer.release()
            }
            PlayerAudioTap.removeListener(liveAudioListener)
            liveSessionRef.getAndSet(null)?.close()
            translatorCache.values.forEach { runCatching { it.close() } }
            translatorCache.clear()
            verifiedTranslationLanguages.clear()
        }
    }

    suspend fun loadEngines(language: SpeechLanguage) = withContext(Dispatchers.Default) {
        val w = whisperFilesDir()
        val v = voiceFilesDir()
        val baseFilesValid = File(w, "base-encoder.int8.onnx").length() > 10_000_000 &&
            File(w, "base-decoder.int8.onnx").length() > 80_000_000 &&
            File(w, "base-tokens.txt").length() > 700_000
        val smallFilesValid = File(w, "small-encoder.int8.onnx").length() > 90_000_000 &&
            File(w, "small-decoder.int8.onnx").length() > 200_000_000 &&
            File(w, "small-tokens.txt").length() > 700_000
        val memoryInfo = android.app.ActivityManager.MemoryInfo().also { info ->
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
        }
        // Prefer Base on low-memory phones. If only Small exists, report the real
        // memory limitation rather than silently selecting a missing Base file.
        val useSmall = smallFilesValid && memoryInfo.totalMem >= 5_500L * 1024L * 1024L &&
            memoryInfo.availMem >= 1_100L * 1024L * 1024L
        val modelPrefix = when {
            useSmall -> "small"
            baseFilesValid -> "base"
            smallFilesValid -> {
                check(memoryInfo.totalMem >= 5_500L * 1024L * 1024L &&
                    memoryInfo.availMem >= 1_600L * 1024L * 1024L) {
                    "این گوشی برای اجرای پایدار Whisper Small حافظه کافی ندارد؛ لطفاً Whisper Base را هم دانلود کنید تا موتور سبک‌تر انتخاب شود."
                }
                "small"
            }
            else -> error("فایل‌های Whisper Base/Small ناقص هستند؛ مدل تشخیص را دوباره دانلود کنید.")
        }
        val encoderFile = File(w, "$modelPrefix-encoder.int8.onnx")
        val decoderFile = File(w, "$modelPrefix-decoder.int8.onnx")
        val tokensFile = File(w, "$modelPrefix-tokens.txt")
        require(encoderFile.length() > 10_000_000 && decoderFile.length() > 80_000_000 && tokensFile.length() > 700_000) {
            "فایل‌های Whisper ناقص هستند؛ ابتدا مدل تشخیص را دوباره نصب کنید."
        }
        require(File(v, persianVoiceModelName(selectedVoiceId)).isFile && File(v, "tokens.txt").isFile && File(v, "espeak-ng-data").isDirectory) {
            "فایل‌های صدای ${selectedVoiceId.uppercase()} ناقص هستند؛ مدل انتخاب‌شده را دوباره نصب کنید."
        }
        val rec = OfflineRecognizer(
            config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = encoderFile.absolutePath,
                        decoder = decoderFile.absolutePath,
                        language = language.whisperCode,
                        task = "transcribe"
                    ),
                    tokens = tokensFile.absolutePath,
                    // Limit CPU contention with ExoPlayer and TTS while still using
                    // multiple cores for ASR. The larger Small model is kept to 2 threads.
                    numThreads = if (useSmall) 2 else when {
                        Runtime.getRuntime().availableProcessors() >= 8 -> 3
                        Runtime.getRuntime().availableProcessors() >= 4 -> 2
                        else -> 1
                    },
                    provider = "cpu",
                    modelType = "whisper"
                )
            )
        )
        val voice = try { OfflineTts(
            config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = File(v, persianVoiceModelName(selectedVoiceId)).absolutePath,
                        tokens = File(v, "tokens.txt").absolutePath,
                        dataDir = File(v, "espeak-ng-data").absolutePath
                    ),
                    numThreads = if (Runtime.getRuntime().availableProcessors() >= 6) 2 else 1,
                    debug = false,
                    provider = "cpu"
                ),
                // One sentence per synthesis call gives Piper/Gyro cleaner prosody
                // and avoids odd pauses when translated text contains multiple clauses.
                maxNumSentences = 1
            )
        ) } catch (error: Throwable) {
            // Release the already-created native recognizer even if TTS allocation
            // fails with OutOfMemoryError; otherwise repeated attempts leak native RAM.
            try { rec.release() } catch (_: Throwable) { }
            throw error
        }
        rec to voice
    }

    fun normalizePersianSpeechText(input: String): String {
        return input
            .replace('ي', 'ی')
            .replace('ى', 'ی')
            .replace('ك', 'ک')
            // Keep U+200C (Persian half-space): replacing it with a normal
            // space changes compound words and can alter Piper pronunciation.
            .replace(Regex("[\\u0640\\u064B-\\u065F\\u0670\\u06D6-\\u06ED]"), "")
            .replace(Regex("[\\u200B\\u200D\\uFEFF]"), "")
            .replace(Regex("[\\t\\r\n]+"), " ")
            .replace(Regex("\\s+([،؛؟.!])"), "$1")
            .replace(Regex("([،؛؟.!]){2,}"), "$1")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
    }

    /**
     * Light Persian post-processing for machine translation output.
     * This intentionally changes typography only, never vocabulary or meaning.
     */
    fun polishPersianTranslation(input: String): String {
        return normalizePersianSpeechText(input)
            .replace(Regex("([،؛؟.!])(?:[،؛؟.!])+"), "$1")
            .replace(Regex("\\s*([،؛؟.!])\\s*"), "$1 ")
            .replace(Regex("(^|\\s)(می|نمی)\\s+"), "$1$2‌")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    suspend fun generatePersianAudio(
        text: String,
        engine: OfflineTts? = tts
    ): Pair<FloatArray, Int> = withContext(Dispatchers.Default) {
        // The engine is passed explicitly by the running loop. Reading the Compose
        // state `tts` from a background thread raced with the loop's finally block
        // (which sets tts = null) and surfaced as "مدل صدای فارسی بارگذاری نشده است".
        val cleanText = normalizePersianSpeechText(text)
        if (cleanText.isBlank()) return@withContext FloatArray(0) to SAMPLE_RATE

        // Hybrid neural TTS for OFFLINE dubbing only. It uses the user's already
        // encrypted Gemini API keys, but does not read or modify the Gemini Live switch/session.
        if (aiVoiceAssist && geminiKeys.isNotEmpty() && hasValidatedInternet(context)) {
            val keyIndex = Math.floorMod(offlineAiVoiceKeyCursor.getAndIncrement(), geminiKeys.size)
            val key = geminiKeys[keyIndex]
            try {
                val neural = withContext(Dispatchers.IO) {
                    try {
                        // Preserve the higher-fidelity Gemini 3.8 Flash TTS as primary.
                        synthesizePersianWithGeminiTts(key, cleanText, "gemini-3.8-flash-tts")
                    } catch (primaryError: Exception) {
                        val detail = primaryError.localizedMessage.orEmpty()
                        val mayUseLite = detail.contains("HTTP 404", true) ||
                            detail.contains("HTTP 429", true) ||
                            detail.contains("HTTP 503", true) ||
                            detail.contains("not found", true) ||
                            detail.contains("not available", true)
                        if (!mayUseLite) throw primaryError
                        // Official lower-latency model is a compatibility fallback;
                        // the higher-fidelity model remains the first choice.
                        synthesizePersianWithGeminiTts(key, cleanText, "gemini-3.8-flash-lite-tts")
                    }
                }
                if (neural.first.isNotEmpty()) {
                    voiceStatus = "صدای عصبی Gemini برای دوبله آفلاین فعال است."
                    return@withContext neural
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                voiceStatus = "Gemini TTS در دسترس نیست؛ صدای محلی استفاده شد: ${e.localizedMessage ?: "خطای نامشخص"}"
            }
        }

        val activeEngine = engine ?: throw IllegalStateException("مدل صدای فارسی محلی بارگذاری نشده است")
        val generated = activeEngine.generateWithConfig(
            cleanText,
            GenerationConfig(sid = 0, speed = speechSpeed.coerceIn(0.80f, 1.25f), silenceScale = 0.18f)
        )
        // Configurable inter-utterance pause; silence is appended after the local
        // model has synthesized the phrase, without changing the original TV audio.
        // Gentle loudness normalization and peak protection improve intelligibility
        // without changing pitch or using aggressive compression.
        val lastAudible = generated.samples.indexOfLast { kotlin.math.abs(it) > 0.0035f }
        val trimmedEnd = if (lastAudible >= 0) minOf(generated.samples.size, lastAudible + generated.sampleRate / 10) else generated.samples.size
        val clean = if (trimmedEnd < generated.samples.size) generated.samples.copyOf(trimmedEnd) else generated.samples
        var sumSquares = 0.0
        for (sample in clean) sumSquares += sample.toDouble() * sample.toDouble()
        val rms = kotlin.math.sqrt(sumSquares / clean.size.coerceAtLeast(1)).toFloat()
        val gain = if (rms > 0.0005f) (0.105f / rms).coerceIn(0.85f, 1.65f) else 1f
        for (i in clean.indices) {
            val boosted = clean[i] * gain
            clean[i] = (boosted / (1f + kotlin.math.abs(boosted) * 0.12f)).coerceIn(-0.96f, 0.96f)
        }
        val pauseSamples = (generated.sampleRate * speechPauseMs / 1000).coerceIn(0, generated.sampleRate)
        (if (pauseSamples > 0) clean + FloatArray(pauseSamples) else clean) to generated.sampleRate
    }

    suspend fun speakPersian(text: String) {
        // When the offline loop is stopped there is no loaded voice; load it on
        // demand instead of failing with "مدل صدای فارسی بارگذاری نشده است".
        var engine = tts
        if (engine == null) {
            engine = loadEngines(selected).also { (rec, voice) ->
                runCatching { rec.release() }
                tts = voice
            }.second
        }
        val (samples, rate) = generatePersianAudio(text, engine)
        offlineSpeechPlayer.play(samples, rate)
    }

    suspend fun translateOffline(sourceText: String, language: SpeechLanguage): String {
        val code = language.translateCode
        if (code !in verifiedTranslationLanguages) {
            val manager = RemoteModelManager.getInstance()
            val sourceModel = TranslateRemoteModel.Builder(code).build()
            // ML Kit downloads the source-language model for source -> target translation.
            // Persian is the target here; requiring a separate Persian source model wrongly
            // blocked otherwise-ready offline translation pairs.
            check(manager.isModelDownloaded(sourceModel).await()) {
                "مدل ترجمه آفلاین ${language.title} نصب نیست."
            }
            verifiedTranslationLanguages.add(code)
        }
        val translator = translatorCache.getOrPut(code) {
            Translation.getClient(TranslatorOptions.Builder()
                .setSourceLanguage(code)
                .setTargetLanguage(TranslateLanguage.PERSIAN).build())
        }
        val translated = translator.translate(sourceText).await()
        return polishPersianTranslation(translated)
    }

    suspend fun translateOfflineSmart(sourceText: String, language: SpeechLanguage): String {
        if (language.translateCode == TranslateLanguage.PERSIAN) {
            return polishPersianTranslation(sourceText)
        }
        val hasNetwork = runCatching {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = manager.activeNetwork
            val capabilities = network?.let { manager.getNetworkCapabilities(it) }
            capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.getOrDefault(false)
        // This is an independent HYBRID path for offline dubbing only. It reads the
        // user's existing encrypted Gemini keys but does not read or modify the Live switch.
        val keysForOfflineAssist = geminiKeys.filter { it.isNotBlank() }
        if (aiTranslationAssist && hasNetwork && keysForOfflineAssist.isNotEmpty()) {
            var cloudFailure: Exception? = null
            val firstKey = Math.floorMod(offlineAiKeyCursor.getAndIncrement(), keysForOfflineAssist.size)
            // Retry a small number of saved keys for transient quota/network failures;
            // never turn a single slow cloud request into a long dubbing backlog.
            // One bounded attempt only: repeated key rotation adds seconds of delay per phrase.
            val attempts = 1
            for (attempt in 0 until attempts) {
                val key = keysForOfflineAssist[(firstKey + attempt) % keysForOfflineAssist.size]
                try {
                    val aiText = withContext(Dispatchers.IO) {
                        translateWithGeminiText(key, sourceText, language.title)
                    }
                    if (aiText.isNotBlank()) return polishPersianTranslation(aiText)
                } catch (_: CancellationException) {
                    throw CancellationException()
                } catch (e: Exception) {
                    cloudFailure = e
                    val detail = e.localizedMessage.orEmpty()
                    // Authentication, permission, invalid model and malformed request
                    // errors are project/configuration failures; another key won't fix them.
                    if (listOf("HTTP 400", "HTTP 401", "HTTP 403", "HTTP 404").any { detail.contains(it, true) }) break
                }
            }
            // Keep the fully local path available, but expose the actual cloud reason.
            status = "ترجمه ابری در دسترس نیست؛ بازگشت به ML Kit محلی: ${cloudFailure?.localizedMessage ?: "خطای نامشخص"}"
        }
        return translateOffline(sourceText, language)
    }

    suspend fun translateAndSpeak(sourceText: String, language: SpeechLanguage) {
        if (sourceText.isBlank()) return
        recognizedText = sourceText
        val translated = translateOfflineSmart(sourceText, language)
        translatedText = translated
        onGeminiTranscript(sourceText, translated)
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
            val gain = (0.085f / rms).coerceIn(0.85f, 1.8f)
            for (i in output.indices) {
                val amplified = output[i] * gain
                // Smooth saturation avoids harsh clipping on sudden loud syllables.
                output[i] = (amplified / (1f + kotlin.math.abs(amplified) * 0.16f)).coerceIn(-0.95f, 0.95f)
            }
        }
        return output
    }


    suspend fun startOfflineLoop(language: SpeechLanguage) = coroutineScope {
        // Confirm the exact source-language model before starting the native audio workers.
        // This gives a clear message instead of a silent first-phrase failure.
        if (language.translateCode != TranslateLanguage.PERSIAN) {
            val sourceModel = TranslateRemoteModel.Builder(language.translateCode).build()
            check(RemoteModelManager.getInstance().isModelDownloaded(sourceModel).await()) {
                "مدل ترجمه آفلاین ${language.title} نصب نیست؛ از بخش زبان‌ها آن را دانلود کنید."
            }
        }
        val (newRecognizer, newTts) = loadEngines(language)
        val alternateVoiceId = if (selectedVoiceId == "mana") "gyro" else "mana"
        val memoryInfo = android.app.ActivityManager.MemoryInfo().also { info ->
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
        }
        val dualVoiceMemoryOk = memoryInfo.totalMem >= 6_000L * 1024L * 1024L &&
            memoryInfo.availMem >= 1_300L * 1024L * 1024L && speakerDiarizer.isInstalled()
        var alternateTts: OfflineTts? = null
        var alternateVoiceNote = when {
            !isPersianVoiceInstalled(alternateVoiceId) -> "صدای دوم ($alternateVoiceId) نصب نیست؛ دوبله با صدای انتخاب‌شده شروع می‌شود."
            !speakerDiarizer.isInstalled() -> "موتور تشخیص گوینده نصب نیست؛ برای دوبله دوصدایی آن را دانلود کنید. فعلاً صدای انتخاب‌شده اجرا می‌شود."
            !dualVoiceMemoryOk -> "حافظه آزاد گوشی برای بارگذاری هم‌زمان دو صدا و تشخیص گوینده کافی نیست؛ دوبله با صدای انتخاب‌شده شروع می‌شود."
            else -> ""
        }
        if (dualVoiceMemoryOk && isPersianVoiceInstalled(alternateVoiceId)) {
            try {
                alternateTts = createPersianTtsEngine(context, alternateVoiceId)
            } catch (oom: OutOfMemoryError) {
                runCatching { System.gc() }
                alternateVoiceNote = "حافظه برای موتور دوم کافی نبود؛ دوبله با صدای انتخاب‌شده ادامه می‌یابد."
            } catch (error: Exception) {
                alternateVoiceNote = "موتور دوم بارگذاری نشد؛ صدای انتخاب‌شده فعال می‌ماند: ${error.localizedMessage ?: "خطای مدل"}"
            }
        }
        recognizer = newRecognizer
        tts = newTts
        // Pyannote/ERes2Net are loaded once per session, not reconstructed for every phrase.
        val diarizationMemory = android.app.ActivityManager.MemoryInfo().also { info ->
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
        }
        // Speaker diarization is independent from the optional second TTS voice.
        // Requiring alternateTts here disabled speaker recognition on phones that
        // had only one voice installed, even when the diarization model was ready.
        // Keep a free-memory guard to avoid loading the native model under pressure.
        // The diarization models are small enough to run serially alongside the
        // Base recognizer on 4-GB devices. Keep the second TTS model behind the
        // stricter 6-GB dualVoiceMemoryOk gate above, but do not disable speaker
        // recognition solely because the phone has less than 6 GB of RAM.
        val diarizationActive = memoryInfo.totalMem >= 3_000L * 1024L * 1024L &&
            speakerDiarizer.isInstalled() &&
            diarizationMemory.availMem >= 1_100L * 1024L * 1024L &&
            runCatching { speakerDiarizer.open(); true }.getOrElse {
                speakerModelStatus = "مدل تشخیص گوینده بارگذاری نشد؛ صدای انتخاب‌شده استفاده می‌شود."
                alternateVoiceNote = "موتور تشخیص گوینده بارگذاری نشد؛ دوبله با صدای انتخاب‌شده ادامه می‌یابد."
                false
            }
        if (!diarizationActive && alternateTts != null) {
            runCatching { alternateTts?.release() }
            alternateTts = null
            if (speakerDiarizer.isInstalled()) {
                speakerModelStatus = "برای حفظ پایداری حافظه، تشخیص گوینده در این نشست اجرا نشد."
            }
        }
        speechStatus = "Whisper ${if (smallModelReady && runCatching { val m = android.app.ActivityManager.MemoryInfo(); (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(m); m.totalMem >= 5_500L * 1024L * 1024L }.getOrDefault(false)) "Small" else "Base"} آفلاین فعال است (${language.title})؛ ورودی از صدای خود پخش‌کننده است."
        voiceStatus = if (alternateTts != null) {
            "دو موتور صدای فارسی هم‌زمان فعال‌اند: $selectedVoiceId و $alternateVoiceId؛ انتخاب صدا با تشخیص گوینده انجام می‌شود."
        } else {
            "موتور صدای فارسی $selectedVoiceId فعال است. $alternateVoiceNote"
        }
        listening = true
        status = "شنود صدای داخلی شبکه فعال شد؛ منتظر گفتار قابل‌تشخیص از پخش‌کننده هستم…"

        val audioChunks = Channel<ShortArray>(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        // Keep only a short backlog. A long FIFO made the dub play tens of seconds late
        // on slower phones; dropping the oldest stale phrase keeps output near live playback.
        val phraseQueue = Channel<FloatArray>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val tapListener: (ShortArray) -> Unit = { samples ->
            // Never block ExoPlayer's audio thread. If the CPU falls behind, drop this chunk.
            audioChunks.trySend(samples)
        }
        val captureCountAtStart = PlayerAudioTap.capturedChunkCount()
        PlayerAudioTap.addListener(tapListener)
        // Detect a broken/missing player tap instead of reporting that dubbing is
        // active while Whisper is actually receiving silence/no PCM at all.
        val captureMonitor = launch(Dispatchers.Default) {
            delay(6_000)
            if (PlayerAudioTap.capturedChunkCount() <= captureCountAtStart) {
                withContext(Dispatchers.Main) {
                    status = "صدای PCM از پخش‌کننده دریافت نشد؛ شبکه را دوباره پخش کنید و مطمئن شوید صدای خود برنامه فعال است."
                }
            }
        }

        // Bounded low-latency stages: ASR, translation/TTS generation, and playback
        // run independently so the next sentence can be prepared while the current one plays.
        // A small queue prevents old translated sentences from being dubbed after the live scene has moved on.
        data class RecognizedSpeech(val text: String, val voiceClass: SpeakerDiarizationEngine.VoiceClass)
        val recognizedQueue = Channel<RecognizedSpeech>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        data class SpeechSegment(val samples: FloatArray, val sampleRate: Int)
        // Keep at most one waiting dub segment; stale speech is worse than a dropped segment on live TV.
        val speechQueue = Channel<SpeechSegment>(capacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val recognitionWorker = launch(Dispatchers.Default) {
            var lastAcceptedText = ""
            var lastRawText = ""
            var lastAcceptedAt = 0L
            // Whisper is given short VAD phrases; a whole sentence is often split
            // over two phrases. Buffer fragments and translate only when a sentence
            // is actually complete, otherwise the dub outputs chopped half-sentences.
            val pending = StringBuilder()
            var pendingSince = 0L
            var pendingVoiceClass = SpeakerDiarizationEngine.VoiceClass.UNKNOWN
            var lastDiarizedVoiceClass = SpeakerDiarizationEngine.VoiceClass.UNKNOWN
            var lastDiarizedAt = 0L
            fun flushPending() {
                val text = pending.toString().trim()
                pending.clear()
                pendingSince = 0L
                if (text.isNotBlank()) recognizedQueue.trySend(RecognizedSpeech(text, pendingVoiceClass))
                pendingVoiceClass = SpeakerDiarizationEngine.VoiceClass.UNKNOWN
            }
            for (audio in phraseQueue) {
                processing = true
                try {
                    var phraseVoiceClass = SpeakerDiarizationEngine.VoiceClass.UNKNOWN
                    if (diarizationActive) {
                        runCatching {
                            val diarizationWindow = if (audio.size > SAMPLE_RATE * 8) audio.copyOf(SAMPLE_RATE * 8) else audio
                            val turns = speakerDiarizer.process(diarizationWindow)
                            val dominant = turns.maxByOrNull { it.endSeconds - it.startSeconds }
                            phraseVoiceClass = dominant?.voiceClass ?: SpeakerDiarizationEngine.VoiceClass.UNKNOWN
                            if (dominant != null) {
                                speakerModelStatus = "گوینده ${dominant.speakerId + 1} · ${when (dominant.voiceClass) { SpeakerDiarizationEngine.VoiceClass.MALE -> "مردانه"; SpeakerDiarizationEngine.VoiceClass.FEMALE -> "زنانه"; else -> "نامشخص" }} · اطمینان ${(dominant.confidence * 100).toInt()}٪"
                                if (dominant.voiceClass != SpeakerDiarizationEngine.VoiceClass.UNKNOWN) {
                                    lastDiarizedVoiceClass = dominant.voiceClass
                                    lastDiarizedAt = SystemClock.elapsedRealtime()
                                }
                            } else if (lastDiarizedVoiceClass != SpeakerDiarizationEngine.VoiceClass.UNKNOWN &&
                                SystemClock.elapsedRealtime() - lastDiarizedAt <= 3_000L) {
                                // Very short VAD phrases are below sherpa's 2-second
                                // minimum. Reuse the most recent reliable voice label
                                // briefly instead of reverting every fragment to default.
                                phraseVoiceClass = lastDiarizedVoiceClass
                            }
                        }.onFailure { speakerModelStatus = "تشخیص گوینده موقتاً ناموفق بود؛ صدای پیش‌فرض استفاده می‌شود." }
                    }
                    // Keep fragments together while Whisper is still decoding adjacent
                    // VAD windows. Flushing here used to split ordinary sentences
                    // whenever ASR took longer than 1.2 seconds on a phone.
                    val stream = newRecognizer.createStream()
                    try {
                        stream.acceptWaveform(audio, SAMPLE_RATE)
                        newRecognizer.decode(stream)
                        val rawText = newRecognizer.getResult(stream).text.trim()
                        val now = SystemClock.elapsedRealtime()
                        // Avoid sending near-silent Whisper hallucinations into translation/TTS.
                        var energySum = 0.0
                        for (sample in audio) {
                            val value = sample.toDouble()
                            energySum += value * value
                        }
                        val rms = kotlin.math.sqrt(energySum / audio.size.coerceAtLeast(1)).toFloat()
                        val cleaned = if (rawText.isNotBlank()) {
                            // Compare with the previous phrase only, not the whole
                            // buffered sentence: the sentence buffer must keep fragments.
                            removeAdjacentTranscriptRepeat(lastRawText, rawText)
                        } else ""
                        if (rawText.isNotBlank()) lastRawText = rawText
                        val normalized = cleaned
                            .replace(Regex("[\\s\\p{Punct}،؛؟.!]+"), " ").trim()
                        val tokenCount = normalized.split(Regex("\\s+")).count { it.isNotBlank() }
                        val previousNormalized = lastAcceptedText
                            .replace(Regex("[\\s\\p{Punct}،؛؟.!]+"), " ").trim().lowercase()
                        val exactRepeat = normalized.isNotBlank() && normalized == previousNormalized
                        val currentTokens = normalized.split(Regex("\\s+")).filter { it.isNotBlank() }
                        val previousTokens = previousNormalized.split(Regex("\\s+")).filter { it.isNotBlank() }
                        val shared = currentTokens.count { it in previousTokens }
                        val nearRepeat = currentTokens.size >= 3 && previousTokens.size >= 3 &&
                            shared.toFloat() / currentTokens.size >= 0.90f &&
                            minOf(currentTokens.size, previousTokens.size).toFloat() /
                                maxOf(currentTokens.size, previousTokens.size).coerceAtLeast(1) >= 0.72f
                        val tooSoonDuplicate = (exactRepeat || nearRepeat) && now - lastAcceptedAt < 4_500L
                        // Reject obvious ASR fragments/noise: one-character tokens and
                        // very short low-energy segments often become meaningless TTS.
                        val meaningfulTokens = currentTokens.filter { token ->
                            token.codePointCount(0, token.length) >= 2 || token.any { it.isDigit() }
                        }
                        val hasLetters = cleaned.any { it.isLetter() }
                        val qualityOk = hasLetters && meaningfulTokens.isNotEmpty() &&
                            (tokenCount >= 2 || (tokenCount == 1 && rms >= 0.0018f))

                        if (cleaned.isNotBlank() && qualityOk && rms >= 0.0010f && !tooSoonDuplicate) {
                            lastAcceptedText = normalized
                            lastRawText = cleaned
                            lastAcceptedAt = now
                            if (pending.isNotEmpty() && phraseVoiceClass != SpeakerDiarizationEngine.VoiceClass.UNKNOWN &&
                                pendingVoiceClass != SpeakerDiarizationEngine.VoiceClass.UNKNOWN &&
                                phraseVoiceClass != pendingVoiceClass) flushPending()
                            if (pending.isEmpty()) {
                                pendingSince = now
                                pendingVoiceClass = phraseVoiceClass
                            } else if (pendingVoiceClass == SpeakerDiarizationEngine.VoiceClass.UNKNOWN) {
                                pendingVoiceClass = phraseVoiceClass
                            }
                            if (pending.isNotEmpty()) pending.append(' ')
                            pending.append(cleaned.trim())
                            val buffered = pending.toString()
                            val lastChar: Char? = cleaned.trimEnd().lastOrNull()
                            val endsSentence = lastChar == '.' || lastChar == '!' ||
                                lastChar == '?' || lastChar == '؟' || lastChar == '…' ||
                                cleaned.trimEnd().endsWith("。")
                            // Prefer complete thoughts over short ASR fragments.
                            // Whisper often omits punctuation, so use a conservative
                            // word limit as a secondary flush condition.
                            val longEnough = buffered.split(Regex("\\s+")).size >= 10
                            if (endsSentence || longEnough) flushPending()
                        } else if (pending.isNotEmpty() && pendingSince > 0 && now - pendingSince >= 1_100L) {
                            // Give the speaker a natural pause to finish the thought;
                            // then release a genuine trailing fragment without waiting forever.
                            flushPending()
                        }
                    } finally { stream.release() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    status = "خطای تشخیص آفلاین: ${e.localizedMessage ?: "نامشخص"}"
                } finally { processing = false }
                // Nothing else may arrive (scene ended or the VAD misjudged silence),
                // so do not hold a complete-but-unpunctuated sentence forever.
                if (pending.isNotEmpty() && pendingSince > 0L &&
                    SystemClock.elapsedRealtime() - pendingSince >= 1_100L) {
                    flushPending()
                }
            }
        }
        val dubbingWorker = launch(Dispatchers.Default) {
            for (recognized in recognizedQueue) {
                try {
                    val text = recognized.text
                    recognizedText = text
                    val translated = translateOfflineSmart(text, language)
                    translatedText = translated
                    onGeminiTranscript(text, translated)
                    val secondEngine = alternateTts ?: newTts
                    val selectedSpeakerEngine = when (recognized.voiceClass) {
                        SpeakerDiarizationEngine.VoiceClass.FEMALE -> if (selectedVoiceId == "mana") newTts else secondEngine
                        SpeakerDiarizationEngine.VoiceClass.MALE -> if (selectedVoiceId == "mana") secondEngine else newTts
                        SpeakerDiarizationEngine.VoiceClass.UNKNOWN -> newTts
                    }
                    val (samples, rate) = generatePersianAudio(translated, selectedSpeakerEngine)
                    if (samples.isNotEmpty()) speechQueue.trySend(SpeechSegment(samples, rate))
                    status = "ترجمه آماده شد؛ صداسازی و پخش در صف کم‌تأخیر انجام می‌شود."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    status = "خطای ترجمه یا دوبله آفلاین: ${e.localizedMessage ?: "نامشخص"}"
                }
            }
        }
        val speechWorker = launch(Dispatchers.IO) {
            for (segment in speechQueue) {
                try {
                    onDubbingPlaybackChange(true)
                    mixRecorder.get()?.write(segment.samples, segment.sampleRate, true, dubRecordGain.get())
                    offlineSpeechPlayer.play(segment.samples, segment.sampleRate)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    status = "خطای پخش دوبله آفلاین: ${e.localizedMessage ?: "نامشخص"}"
                } finally {
                    onDubbingPlaybackChange(false)
                }
            }
        }

        val phrase = ArrayList<Float>(SAMPLE_RATE * 5)
        // 0.45s pre-roll keeps the first syllable of a phrase but does not prepend
        // 1.4s of previous audio to every Whisper call (that made decode slow and
        // produced duplicated/hallucinated words). The sentence buffer merges phrases.
        val preRoll = FloatArray(SAMPLE_RATE * 45 / 100)
        var preWrite = 0
        var preCount = 0
        var quietSamples = 0
        var speechSamples = 0
        var speechSeen = false
        var noiseFloor = 0.0012f
        // Ordering/sentence pause is handled by the sentence buffer, so the VAD can
        // A slightly longer endpoint avoids cutting final syllables and clauses.
        // Keep windows bounded so Whisper Base remains practical on mid-range phones.
        val endSilenceSamples = (SAMPLE_RATE * 0.42f).toInt()
        val maxPhraseSamples = (SAMPLE_RATE * 7.5f).toInt()

        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val chunk = audioChunks.receive()
                if (chunk.isEmpty()) continue
                var energy = 0.0
                for (sample in chunk) {
                    val value = sample.toFloat() / 32768.0f
                    energy += value * value
                }
                val rms = kotlin.math.sqrt(energy / chunk.size).toFloat()
                // Live TV streams often arrive at a much lower level than microphone input.
                // The old fixed 0.0013 floor rejected quiet dialogue indefinitely, so
                // use a lower adaptive threshold while retaining a noise-floor margin.
                val threshold = maxOf(0.00065f, noiseFloor * 1.30f)
                val voiced = rms > threshold

                if (!speechSeen) {
                    if (!voiced) {
                        noiseFloor = (noiseFloor * 0.94f + rms * 0.06f).coerceIn(0.00035f, 0.006f)
                        for (sample in chunk) {
                            preRoll[preWrite] = sample.toFloat() / 32768.0f
                            preWrite = (preWrite + 1) % preRoll.size
                            if (preCount < preRoll.size) preCount++
                        }
                    } else {
                        speechSeen = true
                        quietSamples = 0
                        speechSamples = 0
                        phrase.clear()
                        val startAt = if (preCount == preRoll.size) preWrite else 0
                        repeat(preCount) { n -> phrase.add(preRoll[(startAt + n) % preRoll.size]) }
                    }
                }

                if (speechSeen) {
                    for (sample in chunk) phrase.add(sample.toFloat() / 32768.0f)
                    if (voiced) { speechSamples += chunk.size; quietSamples = 0 }
                    else quietSamples += chunk.size
                }

                val endBySilence = speechSeen && speechSamples >= SAMPLE_RATE / 4 && quietSamples >= endSilenceSamples
                val endByLength = speechSeen && phrase.size >= maxPhraseSamples
                if (endBySilence || endByLength) {
                    val trim = if (endBySilence) minOf(quietSamples, phrase.size) else 0
                    val usable = (phrase.size - trim).coerceAtLeast(SAMPLE_RATE / 4)
                    val raw = FloatArray(usable) { phrase[it] }
                    val enhanced = enhanceSpeechAudio(raw)
                    phraseQueue.trySend(enhanced)
                    status = "گفتار دریافت شد؛ پردازش با صف کوتاه برای کاهش تأخیر ادامه دارد."
                    phrase.clear()
                    speechSeen = false
                    quietSamples = 0
                    speechSamples = 0
                    preCount = 0
                    preWrite = 0
                    status = "گفتار دریافت شد؛ تشخیص، ترجمه و صداسازی در پس‌زمینه ادامه دارد."
                }
            }
        } finally {
            captureMonitor.cancel()
            PlayerAudioTap.removeListener(tapListener)
            audioChunks.close()
            phraseQueue.close()
            recognitionWorker.cancel()
            recognizedQueue.close()
            dubbingWorker.cancel()
            speechQueue.close()
            speechWorker.cancel()
            withContext(NonCancellable) {
                recognitionWorker.join()
                dubbingWorker.join()
                speechWorker.join()
            }
            offlineSpeechPlayer.reset()
            if (diarizationActive) speakerDiarizer.close()
            listening = false
            processing = false
            try { newRecognizer.release() } catch (_: Exception) { }
            try { newTts.release() } catch (_: Exception) { }
            try { alternateTts?.release() } catch (_: Exception) { }
            if (recognizer === newRecognizer) recognizer = null
            if (tts === newTts) tts = null
        }
    }


    suspend fun downloadWhisper() = withContext(Dispatchers.IO) {
        val archive = File(context.cacheDir, "sherpa-onnx-whisper-base.tar.bz2")
        val staging = File(context.filesDir, "$WHISPER_DIR-staging")
        val destination = whisperFilesDir()
        staging.deleteRecursively(); staging.mkdirs()
        downloadFile(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.tar.bz2",
            archive
        ) { done, total -> speechProgress = if (total > 0) (0.82f * done.toFloat() / total).coerceIn(0f, 0.82f) else 0f }
        speechProgress = 0.86f
        speechStatus = "دانلود کامل شد؛ در حال استخراج فایل‌های Whisper Base…"
        extractTarBz2(archive, staging) { name, bytes -> speechStatus = "در حال استخراج Whisper Base: $name (${bytes / (1024 * 1024)} مگابایت)" }
        speechProgress = 0.92f
        val encoder = staging.walkTopDown().firstOrNull { it.name == "base-encoder.int8.onnx" }
            ?: error("فایل encoder در بسته Whisper پیدا نشد")
        val modelDir = encoder.parentFile ?: error("پوشه مدل Whisper نامعتبر است")
        require(File(modelDir, "base-encoder.int8.onnx").length() > 10_000_000 &&
            File(modelDir, "base-decoder.int8.onnx").length() > 80_000_000 &&
            File(modelDir, "base-tokens.txt").length() > 700_000) { "بسته Whisper ناقص است؛ دوباره دانلود کنید." }
        speechProgress = 0.96f
        speechStatus = "فایل‌های Whisper Base معتبرند؛ در حال نصب نهایی مدل…"
        val installStage = File(context.filesDir, "$WHISPER_DIR-installing")
        installStage.deleteRecursively(); installStage.mkdirs()
        listOf("base-encoder.int8.onnx", "base-decoder.int8.onnx", "base-tokens.txt").forEach { name ->
            File(modelDir, name).copyTo(File(installStage, name), overwrite = true)
        }
        installDirectoryAtomically(installStage, destination)
        archive.delete(); staging.deleteRecursively()
    }

    suspend fun downloadWhisperSmall() = withContext(Dispatchers.IO) {
        val archive = File(context.cacheDir, WHISPER_SMALL_ARCHIVE)
        val staging = File(context.filesDir, "$WHISPER_DIR-small-staging")
        val destination = whisperFilesDir()
        staging.deleteRecursively(); staging.mkdirs()
        downloadFile(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-small.tar.bz2",
            archive
        ) { done, total -> speechProgress = if (total > 0) (0.82f * done.toFloat() / total).coerceIn(0f, 0.82f) else 0f }
        speechProgress = 0.86f
        speechStatus = "دانلود کامل شد؛ در حال استخراج Whisper Small…"
        extractTarBz2(archive, staging) { name, bytes -> speechStatus = "استخراج Whisper Small: $name (${bytes / (1024 * 1024)} مگابایت)" }
        val encoder = staging.walkTopDown().firstOrNull { it.name == "small-encoder.int8.onnx" }
            ?: error("فایل encoder مدل Whisper Small پیدا نشد")
        val modelDir = encoder.parentFile ?: error("پوشه مدل Whisper Small نامعتبر است")
        require(File(modelDir, "small-encoder.int8.onnx").length() > 90_000_000 &&
            File(modelDir, "small-decoder.int8.onnx").length() > 200_000_000 &&
            File(modelDir, "small-tokens.txt").length() > 700_000) {
            "بسته Whisper Small ناقص است؛ دوباره دانلود کنید."
        }
        val installStage = File(context.filesDir, "$WHISPER_DIR-small-installing")
        installStage.deleteRecursively(); installStage.mkdirs()
        listOf("small-encoder.int8.onnx", "small-decoder.int8.onnx", "small-tokens.txt").forEach { name ->
            File(modelDir, name).copyTo(File(installStage, name), overwrite = true)
        }
        destination.mkdirs()
        listOf("small-encoder.int8.onnx", "small-decoder.int8.onnx", "small-tokens.txt").forEach { name ->
            File(installStage, name).copyTo(File(destination, name), overwrite = true)
        }
        installStage.deleteRecursively(); archive.delete(); staging.deleteRecursively()
    }

    suspend fun downloadSpeakerModels() = withContext(Dispatchers.IO) {
        val root = File(context.filesDir, SpeakerDiarizationEngine.MODEL_DIR)
        val staging = File(context.filesDir, "${SpeakerDiarizationEngine.MODEL_DIR}-staging")
        staging.deleteRecursively(); staging.mkdirs()
        val archive = File(context.cacheDir, "sherpa-pyannote-segmentation.tar.bz2")
        val archiveStage = File(context.filesDir, "safa-speaker-segmentation-unpack")
        archiveStage.deleteRecursively(); archiveStage.mkdirs()
        downloadFile(SpeakerDiarizationEngine.SEGMENTATION_URL, archive) { done, total ->
            speakerModelProgress = if (total > 0) (0.45f * done.toFloat() / total).coerceIn(0f, 0.45f) else 0f
        }
        speakerModelStatus = "در حال استخراج مدل تفکیک گفتار…"
        extractTarBz2(archive, archiveStage) { name, bytes ->
            speakerModelStatus = "استخراج مدل گوینده: $name (${bytes / (1024 * 1024)} مگابایت)"
        }
        val segmentationModel = archiveStage.walkTopDown().firstOrNull { it.name == "model.onnx" }
            ?: error("مدل segmentation در بسته دانلودشده پیدا نشد.")
        val segDir = File(staging, "segmentation"); segDir.mkdirs()
        segmentationModel.copyTo(File(segDir, "model.onnx"), overwrite = true)
        require(File(segDir, "model.onnx").length() > 1_000_000) { "مدل تفکیک گفتار ناقص است." }
        speakerModelProgress = 0.48f
        val embedding = File(staging, "speaker-embedding.onnx")
        downloadFile(SpeakerDiarizationEngine.EMBEDDING_URL, embedding) { done, total ->
            speakerModelProgress = 0.48f + if (total > 0) (0.48f * done.toFloat() / total).coerceIn(0f, 0.48f) else 0f
        }
        require(embedding.length() > 10_000_000) { "مدل هویت‌سنج گوینده ناقص دانلود شده است." }
        val install = File(context.filesDir, "${SpeakerDiarizationEngine.MODEL_DIR}-installing")
        install.deleteRecursively(); staging.copyRecursively(install, overwrite = true)
        require(File(install, "segmentation/model.onnx").length() > 1_000_000 &&
            File(install, "speaker-embedding.onnx").length() > 10_000_000) { "اعتبارسنجی مدل تشخیص گوینده ناموفق بود." }
        installDirectoryAtomically(install, root)
        archive.delete(); archiveStage.deleteRecursively(); staging.deleteRecursively()
    }

    suspend fun downloadPersianVoice(voiceId: String = selectedVoiceId) = withContext(Dispatchers.IO) {
        require(voiceId in PERSIAN_VOICE_IDS) { "مدل صدای فارسی پشتیبانی نمی‌شود." }
        val modelDirName = if (voiceId == "gyro") PERSIAN_TTS_DIR else "vits-piper-fa_IR-$voiceId-medium"
        val modelFileName = persianVoiceModelName(voiceId)
        val destination = persianVoiceDir(context, voiceId)
        val installStage = File(context.filesDir, "$modelDirName-installing")
        installStage.deleteRecursively()
        installStage.mkdirs()
        if (voiceId == "mana") {
            // Mana is a Persian Piper ONNX voice published under MIT; unlike the
            // official Piper bundle it is distributed as model + JSON metadata.
            val model = File(installStage, MANA_MODEL_FILE)
            val config = File(installStage, MANA_CONFIG_FILE)
            downloadFile("https://huggingface.co/MahtaFetrat/Mana-Persian-Piper/resolve/d7ec7b55362a11c2b79907188bd6e71acc19d9b0/fa_IR-mana-medium.onnx", model) { done, total ->
                voiceProgress = if (total > 0) (0.72f * done.toFloat() / total).coerceIn(0f, 0.72f) else 0f
            }
            downloadFile("https://huggingface.co/MahtaFetrat/Mana-Persian-Piper/resolve/cafdcbdb455e4a9ab2ef18dccb3e21dce6a25ee9/fa_IR-mana-medium.onnx.json", config) { done, total ->
                voiceProgress = 0.72f + if (total > 0) (0.08f * done.toFloat() / total).coerceIn(0f, 0.08f) else 0f
            }
            require(model.length() > 50_000_000 && config.length() > 2_000) {
                "دانلود مدل صدای Mana ناقص است."
            }
            // Piper metadata defines the exact phoneme-id table expected by the ONNX graph.
            val metadata = org.json.JSONObject(config.readText())
            val ids = metadata.getJSONObject("phoneme_id_map")
            val tokenById = sortedMapOf<Int, String>()
            val keys = ids.keys()
            while (keys.hasNext()) {
                val token = keys.next()
                val values = ids.optJSONArray(token) ?: continue
                for (i in 0 until values.length()) {
                    val id = values.optInt(i, -1)
                    if (id >= 0) tokenById.putIfAbsent(id, token)
                }
            }
            require(tokenById.isNotEmpty() && tokenById.keys.first() == 0) {
                "جدول واج‌های مدل Mana معتبر نیست."
            }
            File(installStage, "tokens.txt").bufferedWriter().use { out ->
                for ((id, token) in tokenById) out.append(token).append(' ').append(id.toString()).append('\n')
            }
            // Reuse the app's local Persian eSpeak data; no network dependency at synthesis time.
            val gyroData = File(persianVoiceDir(context, "gyro"), "espeak-ng-data")
            require(gyroData.isDirectory && gyroData.list()?.isNotEmpty() == true) {
                "برای نصب صدای Mana ابتدا صدای Gyro را یک‌بار نصب کنید تا داده‌های فارسی eSpeak آماده شود."
            }
            gyroData.copyRecursively(File(installStage, "espeak-ng-data"), overwrite = true)
        } else {
            val archive = File(context.cacheDir, "$modelDirName.tar.bz2")
            val staging = File(context.filesDir, "$modelDirName-staging")
            staging.deleteRecursively(); staging.mkdirs()
            downloadFile("https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$modelDirName.tar.bz2", archive) { done, total ->
                voiceProgress = if (total > 0) (0.82f * done.toFloat() / total).coerceIn(0f, 0.82f) else 0f
            }
            voiceProgress = 0.86f
            voiceStatus = "دانلود کامل شد؛ در حال استخراج صدای ${voiceId.uppercase()}…"
            extractTarBz2(archive, staging) { name, bytes -> voiceStatus = "در حال استخراج Piper/${voiceId.uppercase()}: $name (${bytes / (1024 * 1024)} مگابایت)" }
            val model = staging.walkTopDown().firstOrNull { it.name == modelFileName }
                ?: error("فایل صدای ${voiceId.uppercase()} در بسته دانلودشده پیدا نشد")
            val source = model.parentFile ?: error("پوشه صدای فارسی نامعتبر است")
            require(File(source, modelFileName).length() > 1_000_000 &&
                File(source, "tokens.txt").length() > 100 &&
                File(source, "espeak-ng-data").isDirectory && File(source, "espeak-ng-data").list()?.isNotEmpty() == true) {
                "بسته صدای فارسی ناقص است؛ فایل مدل، tokens یا داده‌های eSpeak موجود نیست."
            }
            source.copyRecursively(installStage, overwrite = true)
            archive.delete(); staging.deleteRecursively()
        }
        voiceProgress = 0.96f
        require(File(installStage, modelFileName).length() > 1_000_000 &&
            File(installStage, "tokens.txt").length() > 100 &&
            File(installStage, "espeak-ng-data").list()?.isNotEmpty() == true) {
            "اعتبارسنجی صدای فارسی ناموفق بود."
        }
        installDirectoryAtomically(installStage, destination)
    }

    LaunchedEffect(offlineDub, selected, selectedVoiceId, modelReady, voiceReady, localAssetsChecked) {
        if (!offlineDub) {
            stopEngines()
            loopJob?.cancelAndJoin()
            status = "دوبله آفلاین خاموش است."
            return@LaunchedEffect
        }
        if (!localAssetsChecked) {
            status = "در حال بررسی مدل‌ها و زبان‌های نصب‌شده؛ دوبله پس از پایان بررسی شروع می‌شود…"
            return@LaunchedEffect
        }
        if (!modelReady || !voiceReady) {
            status = "برای شروع، ابتدا مدل تشخیص و صدای فارسی را دانلود کنید."
            onOfflineDubChange(false)
            return@LaunchedEffect
        }
        // Wait for the previous native Sherpa session to release its handles
        // before opening another one (for example after quickly changing language).
        loopJob?.cancelAndJoin()
        val currentLoop = launch(Dispatchers.IO) {
            try {
                startOfflineLoop(selected)
                withContext(Dispatchers.Main) {
                    if (offlineDub) status = "پردازش دوبله آفلاین متوقف شد؛ برای شروع دوباره دکمه دوبله را بزنید."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (oom: OutOfMemoryError) {
                // Surface a recoverable message instead of letting an allocation
                // failure escape the Compose effect and terminate the process.
                runCatching { System.gc() }
                withContext(Dispatchers.Main) {
                    status = "حافظه گوشی برای این مدل دوبله کافی نبود؛ برنامه دوبله را ایمن متوقف کرد. مدل Whisper Base را انتخاب کنید و برنامه‌های دیگر را ببندید."
                    onOfflineDubChange(false)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    status = "خطای موتور آفلاین: ${e.localizedMessage ?: "نامشخص"}"
                    onOfflineDubChange(false)
                }
            }
        }
        loopJob = currentLoop
        try {
            currentLoop.join()
        } finally {
            withContext(NonCancellable) { currentLoop.cancelAndJoin() }
            if (loopJob === currentLoop) loopJob = null
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("کلیدهای شخصی Gemini (حداکثر ۱۰ کلید)", color = OfflineGold, fontSize = 14.sp)
        Text("چراغ سبز: متصل و فعال  •  زرد: در حال آزمایش  •  قرمز: ناموفق  •  خاکستری: ذخیره‌شده/آماده", color = OfflineSoft, fontSize = 10.sp)
        Text(
            "کلید ذخیره‌شده قابل ویرایش نیست؛ برای تغییر، ابتدا همان کلید را حذف و سپس کلید جدید را وارد کنید.",
            color = OfflineSoft, fontSize = 11.sp
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            (0 until 10).forEach { index ->
                if (index < geminiKeys.size) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val lampColor = when (geminiKeyStates[index]) {
                            "connected", "tested" -> Color(0xFF27D17F)
                            "failed" -> Color(0xFFFF5252)
                            "testing" -> Color(0xFFFFC247)
                            "idle" -> Color(0xFF9E9E9E)
                            else -> Color(0xFF555555)
                        }
                        Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                            Box(Modifier.size(13.dp).clip(androidx.compose.foundation.shape.CircleShape).background(lampColor))
                            Text(if (activeGeminiKeyIndex == index) "فعال" else when (geminiKeyStates[index]) { "testing" -> "آزمایش"; "failed" -> "قطع"; "connected" -> "وصل"; "tested" -> "سالم"; else -> "آماده" }, color = OfflineSoft, fontSize = 9.sp)
                        }
                        OutlinedTextField(
                            value = "••••••••••••••••",
                            onValueChange = {},
                            readOnly = true,
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            label = { Text("کلید AI شماره ${index + 1} — ذخیره‌شده") },
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation()
                        )
                        OutlinedButton(onClick = {
                            runCatching {
                                val updated = geminiKeys.filterIndexed { keyIndex, _ -> keyIndex != index }
                                if (updated.isEmpty()) clearGeminiApiKey(context)
                                else saveGeminiApiKeys(context, updated)
                                geminiKeys = updated
                                activeGeminiKeyIndex = -1
                                geminiKeyStates.indices.forEach { geminiKeyStates[it] = if (it < updated.size) "idle" else "empty" }
                                geminiKey = updated.firstOrNull().orEmpty()
                                geminiKeyInputs.indices.forEach { geminiKeyInputs[it] = "" }
                                useGemini = false
                                context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE)
                                    .edit().putBoolean("enabled", false).commit()
                                onGeminiToggle(false)
                                geminiKeyStatus = "کلید شماره ${index + 1} حذف شد."
                                onGeminiStateChange(updated.isNotEmpty(), false, geminiKeyStatus)
                            }.onFailure {
                                geminiKeyStatus = "حذف کلید ناموفق بود: ${it.localizedMessage}"
                            }
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "حذف کلید ${index + 1}")
                            Text("حذف")
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = geminiKeyInputs[index],
                        onValueChange = { geminiKeyInputs[index] = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("کلید AI شماره ${index + 1}") },
                        placeholder = { Text("کلید API جدید (اختیاری)") },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Button(onClick = {
                val additions = geminiKeyInputs.map { it.trim() }.filter { it.isNotBlank() }
                val candidates = (geminiKeys + additions).distinct().take(10)
                if (candidates.size == geminiKeys.size) {
                    geminiKeyStatus = if (geminiKeys.size >= 10) "ظرفیت ۱۰ کلید تکمیل است." else "یک کلید جدید وارد کنید."
                } else runCatching {
                    saveGeminiApiKeys(context, candidates)
                    context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", false).commit()
                    geminiKeys = candidates
                    activeGeminiKeyIndex = -1
                    geminiKeyStates.indices.forEach { geminiKeyStates[it] = if (it < candidates.size) "idle" else "empty" }
                    geminiKey = candidates.first()
                    geminiKeyInputs.indices.forEach { index -> geminiKeyInputs[index] = "" }
                    useGemini = false
                    onGeminiToggle(false)
                    geminiKeyStatus = "${candidates.size} کلید AI به‌صورت رمزگذاری‌شده ذخیره شد. برای تغییر هر کلید، ابتدا آن را حذف کنید."
                    onGeminiStateChange(true, false, geminiKeyStatus)
                }.onFailure {
                    geminiKeyStatus = "ذخیره کلیدها ناموفق بود: ${it.localizedMessage}"
                    onGeminiStateChange(geminiKeys.isNotEmpty(), useGemini, geminiKeyStatus)
                }
            }, enabled = geminiKeys.size < 10) { Text("ذخیره کلیدهای جدید") }
            OutlinedButton(onClick = {
                runCatching {
                    clearGeminiApiKey(context)
                    geminiKey = ""
                    geminiKeys = emptyList()
                    activeGeminiKeyIndex = -1
                    geminiKeyStates.indices.forEach { geminiKeyStates[it] = "empty" }
                    geminiKeyInputs.indices.forEach { index -> geminiKeyInputs[index] = "" }
                    useGemini = false
                    onGeminiToggle(false)
                    geminiKeyStatus = "همه کلیدها حذف شدند؛ حالت آفلاین در دسترس است."
                    onGeminiStateChange(false, false, geminiKeyStatus)
                }.onFailure {
                    geminiKeyStatus = "حذف کلیدها ناموفق بود."
                    onGeminiStateChange(geminiKeys.isNotEmpty(), useGemini, geminiKeyStatus)
                }
            }, enabled = geminiKeys.isNotEmpty()) { Text("حذف همه") }
        }
        OutlinedButton(
            onClick = {
                if (geminiKeys.isEmpty()) {
                    offlineAiTestStatus = "ابتدا کلید API را ذخیره کنید."
                } else {
                    scope.launch {
                        testingOfflineAi = true
                        offlineAiTestStatus = "در حال بررسی کلید، ترجمه متنی و صدای Gemini؛ این آزمون اینترنت می‌خواهد…"
                        var successIndex = -1
                        var lastError: Exception? = null
                        var failedStage = "بررسی دسترسی کلید"
                        val probeSource = "Hello. This is a test of the offline AI dubbing engine."
                        val probeSpeech = "سلام، این آزمایش صدای دوبله فارسی است."
                        for ((index, candidate) in geminiKeys.withIndex()) {
                            geminiKeyStates[index] = "testing"
                            try {
                                // Separate gateway access, text translation and TTS so a 403
                                // identifies the failing service instead of looking like one generic error.
                                // Test the actual GenerateContent permission used by dubbing.
                                // Listing /v1beta/models is blocked for some otherwise-valid API keys
                                // and proxies, and caused the screenshot's misleading 403.
                                failedStage = "آزمایش درخواست واقعی ترجمه Gemini"
                                
                                val translatedProbe = withContext(Dispatchers.IO) {
                                    translateWithGeminiText(candidate, probeSource, "انگلیسی")
                                }
                                check(translatedProbe.isNotBlank()) { "پاسخ ترجمه خالی بود." }
                                failedStage = "تولید صدای فارسی Gemini TTS"
                                val audioProbe = withContext(Dispatchers.IO) {
                                    synthesizePersianWithGeminiTts(candidate, probeSpeech)
                                }
                                check(audioProbe.first.size > audioProbe.second / 5) {
                                    "صدای آزمایشی خالی یا بیش از حد کوتاه بود."
                                }
                                successIndex = index
                                geminiKeyStates[index] = "tested"
                                break
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                geminiKeyStates[index] = "failed"
                                lastError = IllegalStateException("مرحله «$failedStage» ناموفق بود: ${e.localizedMessage ?: "خطای نامشخص"}", e)
                            }
                        }
                        if (successIndex >= 0) {
                            offlineAiTestStatus = "کلید شماره ${successIndex + 1} برای ترجمه و صدای Gemini معتبر است. این آزمایش اتصال Gemini Live را جداگانه بررسی نمی‌کند؛ برای آن کلید، سوئیچ دوبله زنده را روشن کنید."
                        } else {
                            val detail = lastError?.localizedMessage ?: "خطای نامشخص"
                            offlineAiTestStatus = "آزمایش کمک ابری دوبله محلی ناموفق بود: $detail"
                        }
                        testingOfflineAi = false
                    }
                }
            },
            enabled = geminiKeys.isNotEmpty() && !testingOfflineAi
        ) { Text(if (testingOfflineAi) "در حال آزمایش کمک ابری…" else "آزمایش کمک ابری در حالت دوبله محلی (نیازمند اینترنت)") }
        Text(offlineAiTestStatus, color = OfflineSoft, fontSize = 12.sp)
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("اتصال دوبله زنده Gemini Live (نیازمند اینترنت)", color = OfflineSoft, modifier = Modifier.weight(1f), fontSize = 13.sp)
            Switch(checked = useGemini, onCheckedChange = {
                useGemini = it
                context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", it).commit()
                onGeminiToggle(it)
                geminiKeyStatus = if (it) "Gemini Live انتخاب شد؛ در حال اتصال به موتور گفتار زنده…" else "Gemini Live خاموش است؛ موتور آفلاین مستقل است."
                onGeminiStateChange(geminiKeys.isNotEmpty(), useGemini, geminiKeyStatus)
            }, enabled = geminiKeys.isNotEmpty())
        }
        Text("هر کاربر باید کلید API خودش را وارد کند؛ کلید داخل APK قرار ندارد و فقط روی همین دستگاه ذخیره می‌شود.", color = OfflineSoft, fontSize = 11.sp)
        Text("موتورهای دوبله زنده و آفلاین", color = OfflineGold, fontSize = 16.sp)
        Text("هسته دوبله محلی: Whisper، ترجمه ML Kit و صدای Piper روی گوشی اجرا می‌شوند. Gemini فقط کمک ابریِ اختیاری است و به اینترنت و مجوز API نیاز دارد؛ با قطع اینترنت یا خطای دسترسی، برنامه به موتورهای محلی برمی‌گردد. Gemini خودش موتور آفلاین نیست.", color = OfflineSoft, fontSize = 14.sp)
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("کمک هوش مصنوعی به ترجمه دوبله آفلاین", color = OfflineGold, fontSize = 13.sp)
                Text(if (geminiKeys.isNotEmpty()) "با اینترنت: ترجمه Gemini؛ بدون اینترنت: ترجمه محلی ML Kit" else "برای کمک Gemini باید کلید API ذخیره شده باشد؛ ترجمه محلی همیشه در دسترس می‌ماند.", color = OfflineSoft, fontSize = 11.sp)
            }
            Switch(checked = aiTranslationAssist, onCheckedChange = {
                aiTranslationAssist = it
                // Dedicated preference: does not modify the online dubbing enabled flag.
                context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean("offline_ai_translation_assist", it).apply()
            })
        }
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("صدای عصبی طبیعی Gemini برای دوبله آفلاین", color = OfflineGold, fontSize = 13.sp)
                Text(if (geminiKeys.isNotEmpty()) "با اینترنت: صدای عصبی فارسی؛ بدون اینترنت: بازگشت خودکار به Gyro محلی" else "برای صدای عصبی، کلید Gemini لازم است؛ Gyro محلی همیشه پشتیبان می‌ماند.", color = OfflineSoft, fontSize = 11.sp)
            }
            Switch(checked = aiVoiceAssist, onCheckedChange = {
                aiVoiceAssist = it
                context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean("offline_ai_voice_assist", it).apply()
            })
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            items(languages) { item ->
                FilterChip(selected = selected == item, onClick = { selected = item }, label = { Text(item.title, fontSize = 14.sp) })
            }
        }
        Button(
            onClick = { onOfflineDubChange(!offlineDub) },
            enabled = offlineDub || (localAssetsChecked && !downloadingSpeech && !downloadingVoice),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (offlineDub) Icon(Icons.Default.Stop, null) else Icon(Icons.Default.VolumeUp, null)
            Spacer(Modifier.width(7.dp))
            Text(when {
                offlineDub -> "قطع دوبله آفلاین"
                !localAssetsChecked -> "در حال بررسی موتورهای نصب‌شده…"
                downloadingSpeech || downloadingVoice -> "ابتدا دانلود موتور را کامل کنید…"
                else -> "شروع دوبله آفلاین از صدای شبکه"
            })
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .35f))
        Text("ضبط میکس صدای شبکه و دوبله", color = OfflineGold, fontSize = 15.sp)
        Text("صدای اصلی و دوبله فارسی در یک فایل WAV با هم ترکیب می‌شوند؛ میزان هرکدام را جداگانه تنظیم کنید.", color = OfflineSoft, fontSize = 12.sp)
        Text("صدای اصلی: ${(originalRecordVolume * 100).toInt()}٪", color = OfflineSoft, fontSize = 12.sp)
        Slider(value = originalRecordVolume, onValueChange = { originalRecordVolume = it; originalRecordGain.set(it) }, valueRange = 0f..1f)
        Text("صدای دوبله: ${(dubRecordVolume * 100).toInt()}٪", color = OfflineSoft, fontSize = 12.sp)
        Slider(value = dubRecordVolume, onValueChange = { dubRecordVolume = it; dubRecordGain.set(it) }, valueRange = 0f..1f)
        OutlinedButton(
            enabled = recording || offlineDub || liveSession != null,
            onClick = {
                if (!recording) {
                    runCatching {
                        val outputDir = File(context.getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC) ?: context.filesDir, "SAFA-TV")
                        outputDir.mkdirs()
                        val file = File(outputDir, "SAFA-Mix-${System.currentTimeMillis()}.wav")
                        val recorder = OfflineMixRecorder(file)
                        mixRecorder.set(recorder)
                        PlayerAudioTap.addListener(recordListener)
                        recording = true
                        recordingStatus = "در حال ضبط میکس؛ فایل در پوشه Android/data/.../files/Music/SAFA-TV ذخیره می‌شود."
                    }.onFailure { recordingStatus = "شروع ضبط ناموفق بود: ${it.localizedMessage}" }
                } else {
                    PlayerAudioTap.removeListener(recordListener)
                    val saved = mixRecorder.getAndSet(null)?.finish()
                    recording = false
                    recordingStatus = saved?.let { "ضبط ذخیره شد: ${it.absolutePath}" } ?: "ضبط متوقف شد."
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(if (recording) Icons.Default.Stop else Icons.Default.FiberManualRecord, null)
            Spacer(Modifier.width(6.dp))
            Text(if (recording) "توقف و ذخیره ضبط" else "شروع ضبط میکس")
        }
        Text(recordingStatus, color = OfflineSoft, fontSize = 11.sp)
        Text(speechStatus, color = OfflineSoft, fontSize = 14.sp)
        Text(voiceStatus, color = OfflineSoft, fontSize = 14.sp)
        Text(status, color = OfflineGold, fontSize = 14.sp)
        if (recognizedText.isNotBlank()) Text("متن تشخیص‌داده‌شده از صدای شبکه: $recognizedText", color = OfflineSoft, fontSize = 14.sp)
        if (translatedText.isNotBlank()) {
            Text("زیرنویس فارسی و متن دوبله: $translatedText", color = OfflineSoft, fontSize = 14.sp)
            OutlinedButton(onClick = {
                scope.launch {
                    runCatching {
                        onDubbingPlaybackChange(true)
                        try {
                            // "Play again" may be used while the offline loop is stopped;
                            // then no TTS engine is loaded yet and speakPersian used to
                            // fail with "مدل صدای فارسی بارگذاری نشده است".
                            val engine = tts ?: loadEngines(selected).let { (rec, voice) ->
                                // Only the voice is needed here; free the recognizer.
                                runCatching { rec.release() }
                                tts = voice
                                voice
                            }
                            val (samples, rate) = generatePersianAudio(translatedText, engine)
                            offlineSpeechPlayer.play(samples, rate)
                        } finally { onDubbingPlaybackChange(false) }
                    }.onFailure { status = it.localizedMessage ?: "خطای پخش صدا" }
                }
            }) {
                Icon(Icons.Default.VolumeUp, null); Text("پخش دوباره صدای فارسی")
            }
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("۱) موتور تشخیص چندزبانه Whisper Base", color = OfflineGold, fontSize = 14.sp)
        Text("مدل پایه چندزبانه برای تشخیص گفتار فارسی و زبان‌های دیگر؛ با ارتقای Small می‌توان دقت تشخیص را بالاتر برد.", color = OfflineSoft, fontSize = 14.sp)
        Button(enabled = !downloadingSpeech && !listening, onClick = {
            scope.launch {
                downloadingSpeech = true; speechProgress = 0f
                speechStatus = "در حال دریافت بسته رسمی Whisper Base؛ لطفاً برنامه را نبندید…"
                try { downloadWhisper(); modelReady = true; speechProgress = 1f; speechStatus = "✓ مدل Whisper Base نصب شد و آفلاین آماده است." }
                catch (e: Exception) { speechStatus = "دانلود Whisper ناموفق بود: ${e.localizedMessage ?: "خطا"}" }
                finally { downloadingSpeech = false }
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(if (modelReady) Icons.Default.CheckCircle else Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text(if (downloadingSpeech) "در حال دریافت Whisper…" else if (modelReady) "به‌روزرسانی موتور تشخیص گفتار" else "دانلود مدل تشخیص گفتار")
        }
        OutlinedButton(enabled = !downloadingSpeech && !listening, onClick = {
            scope.launch {
                downloadingSpeech = true; speechProgress = 0f
                speechStatus = "در حال دریافت مدل دقیق‌تر Whisper Small؛ چندصد مگابایت…"
                try {
                    downloadWhisperSmall()
                    smallModelReady = true
                    modelReady = true
                    speechProgress = 1f
                    speechStatus = "✓ Whisper Small نصب شد؛ روی گوشی‌های دارای حداقل حدود ۶ گیگابایت RAM به‌صورت خودکار فعال می‌شود؛ روی گوشی‌های کم‌حافظه Whisper Base حفظ می‌شود."
                } catch (e: Exception) {
                    speechStatus = "ارتقای Whisper Small ناموفق بود: ${e.localizedMessage ?: "خطا"}"
                } finally { downloadingSpeech = false }
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(if (smallModelReady) Icons.Default.CheckCircle else Icons.Default.Download, null)
            Spacer(Modifier.width(6.dp))
            Text(if (downloadingSpeech) "در حال ارتقای Whisper…" else if (smallModelReady) "به‌روزرسانی Whisper Small" else "ارتقای دقت تشخیص به Whisper Small")
        }
        Text("Whisper Small چندزبانه دقت تشخیص بالاتری از Base دارد، اما حجم و مصرف RAM بیشتری دارد. برنامه روی گوشی‌های کم‌حافظه برای جلوگیری از کندی و قطع صدا، Base را نگه می‌دارد.", color = OfflineSoft, fontSize = 12.sp)
        if (downloadingSpeech) {
            if (speechProgress > 0f) LinearProgressIndicator(progress = { speechProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(if (speechProgress > 0f) if (speechProgress < 0.82f) "دریافت Whisper: ${(speechProgress / 0.82f * 100).toInt()}٪" else if (speechProgress < 0.96f) "استخراج و بررسی فایل‌های بزرگ Whisper؛ ممکن است چند دقیقه طول بکشد…" else "انتقال امن و نصب نهایی Whisper…" else "در حال دانلود Whisper…", color = OfflineGold, fontSize = 14.sp)
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("۲) انتخاب صدای دوبله فارسی (کاملاً محلی)", color = OfflineGold, fontSize = 14.sp)
        Text("Gyro، Ganji و Amir صداهای مردانه‌اند. Mana یک صدای زن فارسی Piper است و جداگانه دریافت می‌شود؛ پس از نصب، تولید گفتار آن کاملاً روی دستگاه و بدون اینترنت انجام می‌شود.", color = OfflineSoft, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            listOf("gyro" to "Gyro ♂", "ganji" to "Ganji ♂", "amir" to "Amir ♂", "mana" to "Mana ♀").forEach { (id, title) ->
                FilterChip(
                    selected = selectedVoiceId == id,
                    onClick = {
                        if (!listening && !downloadingVoice) {
                            selectedVoiceId = id
                            context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE)
                                .edit().putString("offline_persian_voice", id).apply()
                            voiceReady = isPersianVoiceInstalled(id)
                            voiceStatus = if (voiceReady) "صدای $title نصب است؛ آماده استفاده آفلاین." else "صدای $title نصب نیست؛ برای دانلود اقدام کنید."
                        }
                    },
                    label = { Text(title, fontSize = 12.sp) },
                    enabled = !downloadingVoice && !listening
                )
            }
        }
        Text("سرعت گفتار: ${"%.2f".format(java.util.Locale.US, speechSpeed)}×", color = OfflineSoft, fontSize = 12.sp)
        Slider(value = speechSpeed, onValueChange = {
            speechSpeed = it
            context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE).edit().putFloat("offline_speech_speed", it).apply()
        }, valueRange = 0.80f..1.15f, enabled = !listening)
        Text("مکث بین جمله‌ها: ${speechPauseMs} میلی‌ثانیه", color = OfflineSoft, fontSize = 12.sp)
        Slider(value = speechPauseMs.toFloat(), onValueChange = {
            speechPauseMs = it.toInt()
            context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE).edit().putInt("offline_speech_pause_ms", speechPauseMs).apply()
        }, valueRange = 0f..700f, enabled = !listening)
        Text("مدل انتخاب‌شده: ${selectedVoiceId.uppercase()} — نصب ${if (voiceReady) "شده" else "نشده"}", color = OfflineGold, fontSize = 12.sp)
        Text("دانلود یا به‌روزرسانی صدای انتخاب‌شده", color = OfflineSoft, fontSize = 12.sp)
        Button(enabled = !downloadingVoice && !listening, onClick = {
            scope.launch {
                downloadingVoice = true; voiceProgress = 0f
                val voiceToInstall = selectedVoiceId
                voiceStatus = "در حال دریافت بسته صدای ${voiceToInstall.uppercase()}…"
                try { downloadPersianVoice(voiceToInstall); voiceReady = true; voiceProgress = 1f; voiceStatus = "✓ صدای ${voiceToInstall.uppercase()} نصب شد و آفلاین آماده است." }
                catch (e: Exception) { voiceStatus = "دانلود صدای ${voiceToInstall.uppercase()} ناموفق بود: ${e.localizedMessage ?: "خطا"}" }
                finally { downloadingVoice = false }
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(if (voiceReady) Icons.Default.CheckCircle else Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text(if (downloadingVoice) "در حال دریافت صدا…" else if (voiceReady) "به‌روزرسانی صدای ${selectedVoiceId.uppercase()}" else "دانلود صدای ${selectedVoiceId.uppercase()}")
        }
        OutlinedButton(enabled = !downloadingVoice && !listening, onClick = {
            scope.launch {
                downloadingVoice = true; voiceProgress = 0f
                voiceStatus = "در حال تعمیر مستقل و نصب مجدد موتور اصلی Gyro؛ صدای انتخاب‌شده تغییر نمی‌کند…"
                try {
                    downloadPersianVoice("gyro")
                    voiceStatus = if (selectedVoiceId == "gyro") { voiceReady = true; "✓ موتور اصلی Gyro تعمیر و دوباره نصب شد." }
                        else "✓ Gyro تعمیر شد؛ صدای انتخاب‌شده ${selectedVoiceId.uppercase()} بدون تغییر باقی ماند."
                    voiceProgress = 1f
                } catch (e: Exception) {
                    voiceStatus = "تعمیر Gyro ناموفق بود: ${e.localizedMessage ?: "خطا"}"
                } finally { downloadingVoice = false }
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("تعمیر و ارتقای مستقل موتور اصلی Gyro") }
        if (downloadingVoice) {
            if (voiceProgress > 0f) LinearProgressIndicator(progress = { voiceProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(if (voiceProgress > 0f) if (voiceProgress < 0.82f) "دریافت صدای ${selectedVoiceId.uppercase()}: ${(voiceProgress / 0.82f * 100).toInt()}٪" else if (voiceProgress < 0.96f) "استخراج فایل‌های Piper؛ ممکن است چند دقیقه طول بکشد…" else "انتقال امن و نصب نهایی صدای انتخاب‌شده…" else "در حال دانلود صدای انتخاب‌شده…", color = OfflineGold, fontSize = 14.sp)
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("۳) موتور هوشمند تشخیص هویت گوینده و تفکیک صدا", color = OfflineGold, fontSize = 14.sp)
        Text("مدل محلی Pyannote + ERes2Net روی دستگاه اجرا می‌شود. با گزینه نصب/ارتقا، مدل‌های تشخیص گوینده دوباره دریافت و جایگزین می‌شوند. تشخیص زیر و بمی صدا برای انتخاب صدای زن/مرد تخمینی است؛ صداهای مبهم با حالت خودکار/پیش‌فرض پردازش می‌شوند.", color = OfflineSoft, fontSize = 11.sp)
        Text(speakerModelStatus, color = OfflineSoft, fontSize = 11.sp)
        Button(enabled = !downloadingSpeakerModel && !listening, onClick = {
            scope.launch {
                downloadingSpeakerModel = true; speakerModelProgress = 0f
                speakerModelStatus = "در حال دریافت مدل‌های تشخیص هویت گوینده…"
                try {
                    downloadSpeakerModels()
                    speakerModelReady = speakerDiarizer.isInstalled()
                    speakerModelProgress = 1f
                    speakerModelStatus = if (speakerModelReady) "✓ موتور تشخیص گوینده روی دستگاه نصب شد." else "نصب مدل کامل نشد."
                } catch (e: Exception) {
                    speakerModelStatus = "دانلود موتور گوینده ناموفق بود: ${e.localizedMessage ?: "خطا"}"
                } finally { downloadingSpeakerModel = false }
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(if (speakerModelReady) Icons.Default.CheckCircle else Icons.Default.Download, null)
            Spacer(Modifier.width(6.dp))
            Text(if (downloadingSpeakerModel) "در حال دریافت مدل تشخیص گوینده…" else if (speakerModelReady) "به‌روزرسانی موتور تشخیص گوینده" else "نصب و ارتقای موتور تشخیص هویت گوینده")
        }
        if (downloadingSpeakerModel) LinearProgressIndicator(progress = { speakerModelProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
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
                }
                TextButton(enabled = !isBusy && !listening, onClick = {
                        scope.launch {
                            translationDownloading[language.translateCode] = true
                            status = "در حال دانلود مدل ترجمه ${language.title}…"
                            val translator = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(language.translateCode).setTargetLanguage(TranslateLanguage.PERSIAN).build())
                            try {
                                // ML Kit manages model versions. Removing and downloading again
                                // forces a fresh model when the user explicitly requests update.
                                if (isDone) {
                                    translator.close()
                                    val manager = RemoteModelManager.getInstance()
                                    manager.deleteDownloadedModel(TranslateRemoteModel.Builder(language.translateCode).build()).await()
                                    verifiedTranslationLanguages.remove(language.translateCode)
                                }
                                val freshTranslator = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(language.translateCode).setTargetLanguage(TranslateLanguage.PERSIAN).build())
                                freshTranslator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
                                freshTranslator.close()
                                val sourceModel = TranslateRemoteModel.Builder(language.translateCode).build()
                                val manager = RemoteModelManager.getInstance()
                                val sourceReady = manager.isModelDownloaded(sourceModel).await()
                                check(sourceReady) { "مدل زبان مبدأ هنوز نصب نشده است." }
                                translationDownloaded[language.translateCode] = true
                                verifiedTranslationLanguages.add(language.translateCode)
                                status = "✓ مدل ترجمه ${language.title} نصب شد و ترجمه آفلاین آماده است."
                            } catch (e: Exception) {
                                status = "دانلود مدل ترجمه ${language.title} ناموفق بود: ${e.localizedMessage ?: "خطا"}"
                            } finally { translator.close(); translationDownloading[language.translateCode] = false }
                        }
                }) { Icon(Icons.Default.Download, null); Text(if (isBusy) "در حال دریافت" else if (isDone) "به‌روزرسانی" else "دانلود", fontSize = 14.sp) }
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



/**
 * Timeline-based PCM mixer. The original player audio and generated Persian dub
 * are written at their elapsed-time offsets, so they overlap instead of being
 * concatenated. Output is mono 16 kHz PCM WAV.
 */
private class OfflineMixRecorder(private val file: File) {
    private val lock = Any()
    private val random = java.io.RandomAccessFile(file, "rw")
    private val startedAtNs = SystemClock.elapsedRealtimeNanos()
    private var maxFrames = 0L
    private var closed = false
    private val outputRate = 16000
    init {
        file.parentFile?.mkdirs()
        random.setLength(0)
        random.write(ByteArray(44))
    }

    fun write(input: FloatArray, sampleRate: Int, isDub: Boolean, gain: Float) {
        if (input.isEmpty()) return
        val pcm = ShortArray(input.size) { i ->
            (input[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        write(pcm, sampleRate, isDub, gain)
    }

    fun write(input: ShortArray, sampleRate: Int, isDub: Boolean, gain: Float) {
        if (input.isEmpty() || sampleRate !in 8000..96000 || gain <= 0f) return
        val nowFrame = ((SystemClock.elapsedRealtimeNanos() - startedAtNs) * outputRate / 1_000_000_000.0).toLong()
        val outCount = (input.size.toDouble() * outputRate / sampleRate).toInt().coerceAtLeast(1)
        val converted = ShortArray(outCount)
        for (i in 0 until outCount) {
            val position = i.toDouble() * sampleRate / outputRate
            val a = position.toInt().coerceIn(0, input.lastIndex)
            val b = (a + 1).coerceAtMost(input.lastIndex)
            val f = (position - a).toFloat()
            converted[i] = (input[a] + (input[b] - input[a]) * f).toInt().toShort()
        }
        synchronized(lock) {
            if (closed) return
            val offset = 44L + nowFrame * 2L
            random.seek(offset)
            for (sample in converted) {
                val old = if (random.filePointer + 2 <= random.length()) {
                    val lo = random.read()
                    val hi = random.read()
                    ((hi shl 8) or lo).toShort().toInt()
                } else 0
                val added = (sample.toFloat() * gain).toInt()
                val mixed = (old + added).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                random.write(mixed and 0xff)
                random.write((mixed ushr 8) and 0xff)
            }
            maxFrames = maxOf(maxFrames, nowFrame + converted.size)
        }
    }

    fun finish(): File? = synchronized(lock) {
        if (closed) return@synchronized file.takeIf { it.exists() && it.length() > 44 }
        closed = true
        val dataBytes = (maxFrames * 2L).coerceAtMost(0x7ffff000L)
        random.seek(0)
        random.writeBytes("RIFF")
        writeLeInt(random, (36L + dataBytes).toInt())
        random.writeBytes("WAVE")
        random.writeBytes("fmt ")
        writeLeInt(random, 16)
        writeLeShort(random, 1)
        writeLeShort(random, 1)
        writeLeInt(random, outputRate)
        writeLeInt(random, outputRate * 2)
        writeLeShort(random, 2)
        writeLeShort(random, 16)
        random.writeBytes("data")
        writeLeInt(random, dataBytes.toInt())
        random.setLength(44L + dataBytes)
        random.fd.sync()
        random.close()
        file.takeIf { it.exists() && it.length() > 44 }
    }

    private fun writeLeInt(out: java.io.RandomAccessFile, value: Int) {
        out.write(value and 0xff); out.write((value ushr 8) and 0xff)
        out.write((value ushr 16) and 0xff); out.write((value ushr 24) and 0xff)
    }
    private fun writeLeShort(out: java.io.RandomAccessFile, value: Int) {
        out.write(value and 0xff); out.write((value ushr 8) and 0xff)
    }
}

/**
 * Text-only AI translation helper for OFFLINE dubbing. The cloud is used only
 * for sentence translation when explicitly enabled and a validated network is
 * available; audio recognition, TTS generation, subtitle display and playback
 * remain on-device. Failure falls back to the installed ML Kit offline model.
 */
private val offlineTtsHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
}

private fun hasValidatedInternet(context: Context): Boolean = runCatching {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val network = manager.activeNetwork
    val capabilities = network?.let { manager.getNetworkCapabilities(it) }
    capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}.getOrDefault(false)

/**
 * Gemini neural speech synthesis for the HYBRID OFFLINE dubbing path only.
 * Returns mono PCM16 converted to FloatArray at the model's 24 kHz sample rate.
 * No online/live dubbing classes, state, or preferences are referenced here.
 */
private suspend fun synthesizePersianWithGeminiTts(
    apiKey: String,
    text: String,
    model: String = "gemini-3.8-flash-tts"
): Pair<FloatArray, Int> {
    require(apiKey.isNotBlank() && text.isNotBlank())
    // Keep dialogue verbatim. Delivery instructions belong in systemInstruction;
    // speechMetadata is not a supported GenerateContent part field.
    val body = org.json.JSONObject()
        .put("systemInstruction", org.json.JSONObject().put(
            "parts", org.json.JSONArray().put(org.json.JSONObject().put(
                "text", "Speak in natural contemporary Iranian Persian. Use a calm, clear, measured pace, precise articulation, connected phrasing and short natural clause pauses. Preserve the supplied dialogue verbatim; do not add, omit, translate or explain words."
            ))
        ))
        .put("contents", org.json.JSONArray().put(
            org.json.JSONObject().put("role", "user").put("parts", org.json.JSONArray().put(
                org.json.JSONObject().put("text", text)
            ))
        ))
        .put("generationConfig", org.json.JSONObject()
            .put("responseModalities", org.json.JSONArray().put("AUDIO"))
            .put("speechConfig", org.json.JSONObject()
                .put("languageCode", "fa-IR")
                .put("voiceConfig", org.json.JSONObject()
                    .put("prebuiltVoiceConfig", org.json.JSONObject().put("voiceName", "Kore"))
                )
            )
        )
    val request = Request.Builder()
        .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        .header("x-goog-api-key", apiKey)
        .header("Content-Type", "application/json; charset=utf-8")
        .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()
    offlineTtsHttpClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) {
            val errorBody = response.body?.string().orEmpty()
            throw java.io.IOException(
                "Gemini TTS: ${summarizeGeminiHttpError(response.code, errorBody)}"
            )
        }
        val root = org.json.JSONObject(response.body?.string().orEmpty())
        val parts = root.optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")
            ?: throw java.io.IOException("Gemini TTS response has no audio parts")
        var audioBytes: ByteArray? = null
        var mimeType = ""
        for (i in 0 until parts.length()) {
            val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
            val encoded = inline.optString("data")
            if (encoded.isNotBlank()) {
                audioBytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                mimeType = inline.optString("mimeType")
                break
            }
        }
        val bytes = audioBytes ?: throw java.io.IOException("Gemini TTS returned no audio data")
        return decodeGeminiPcm(bytes, mimeType)
    }
}

private fun decodeGeminiPcm(bytes: ByteArray, mimeType: String): Pair<FloatArray, Int> {
    if (bytes.size < 4) throw java.io.IOException("Gemini TTS audio is too short")
    // Gemini may return a complete RIFF/WAVE PCM file or raw audio/L16 PCM.
    if (bytes.size >= 44 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") {
        var offset = 12
        var sampleRate = 24000
        var bitsPerSample = 16
        var channels = 1
        var dataOffset = -1
        var dataSize = 0
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = (bytes[offset + 4].toInt() and 0xff) or
                ((bytes[offset + 5].toInt() and 0xff) shl 8) or
                ((bytes[offset + 6].toInt() and 0xff) shl 16) or
                ((bytes[offset + 7].toInt() and 0xff) shl 24)
            val chunkStart = offset + 8
            if (id == "fmt " && size >= 16 && chunkStart + 16 <= bytes.size) {
                channels = (bytes[chunkStart + 2].toInt() and 0xff) or ((bytes[chunkStart + 3].toInt() and 0xff) shl 8)
                sampleRate = (bytes[chunkStart + 4].toInt() and 0xff) or
                    ((bytes[chunkStart + 5].toInt() and 0xff) shl 8) or
                    ((bytes[chunkStart + 6].toInt() and 0xff) shl 16) or
                    ((bytes[chunkStart + 7].toInt() and 0xff) shl 24)
                bitsPerSample = (bytes[chunkStart + 14].toInt() and 0xff) or ((bytes[chunkStart + 15].toInt() and 0xff) shl 8)
            } else if (id == "data") {
                dataOffset = chunkStart
                dataSize = minOf(size.coerceAtLeast(0), bytes.size - chunkStart)
                break
            }
            offset = chunkStart + size + (size and 1)
        }
        if (dataOffset < 0 || bitsPerSample != 16 || channels !in 1..2 || sampleRate !in 8000..96000)
            throw java.io.IOException("Unsupported Gemini WAV format")
        val frames = dataSize / (2 * channels)
        val output = FloatArray(frames)
        var cursor = dataOffset
        for (i in 0 until frames) {
            var sum = 0f
            repeat(channels) {
                val value = (bytes[cursor].toInt() and 0xff) or (bytes[cursor + 1].toInt() shl 8)
                sum += value.toShort().toInt() / 32768f
                cursor += 2
            }
            output[i] = (sum / channels).coerceIn(-1f, 1f)
        }
        return output to sampleRate
    }
    if (!mimeType.startsWith("audio/L16", ignoreCase = true) &&
        !mimeType.startsWith("audio/pcm", ignoreCase = true)) {
        throw java.io.IOException("Unsupported Gemini TTS audio type: $mimeType")
    }
    val sampleCount = bytes.size / 2
    val samples = FloatArray(sampleCount)
    for (i in 0 until sampleCount) {
        val value = (bytes[i * 2].toInt() and 0xff) or (bytes[i * 2 + 1].toInt() shl 8)
        samples[i] = (value.toShort().toInt() / 32768f).coerceIn(-1f, 1f)
    }
    val rateMatch = Regex("rate=(\\d+)", RegexOption.IGNORE_CASE).find(mimeType)
    val rate = rateMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 24000
    return samples to rate
}

private suspend fun translateWithGeminiText(apiKey: String, sourceText: String, sourceLanguage: String): String {
    require(apiKey.isNotBlank() && sourceText.isNotBlank())
    val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .callTimeout(9, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()
    val instruction = """You are a senior professional audiovisual dialogue adapter and dubbing translator.
Translate this $sourceLanguage dialogue into natural contemporary Iranian Persian for a professional voice actor.

STRICT REQUIREMENTS:
- Preserve every plot-relevant fact, clause, name, number, relationship, question, negation and intention.
- Never summarize, skip, merge away, censor, soften, invent or explain dialogue.
- Do not translate word-for-word. Rebuild the sentence in fluent spoken Persian with natural Iranian word order.
- Keep the wording clear, concise and easy to speak aloud; avoid stiff, literary or machine-translated phrasing.
- Preserve the speaker's emotional force (anger, humor, hesitation, urgency) without adding emotion not present.
- Keep names and numbers accurate. Do not add speaker labels, quotation marks, notes or markdown.
- If the source is a fragment, translate only that fragment; do not guess missing context.
Return ONLY the Persian dub line.

SOURCE DIALOGUE:
$sourceText""".trimIndent()
    val body = org.json.JSONObject()
        .put("contents", org.json.JSONArray().put(
            org.json.JSONObject().put("role", "user").put("parts", org.json.JSONArray().put(
                org.json.JSONObject().put("text", instruction)
            ))
        ))
        .put("generationConfig", org.json.JSONObject()
            .put("thinkingConfig", org.json.JSONObject().put("thinkingLevel", "LOW"))
            .put("maxOutputTokens", 512))
    val request = Request.Builder()
        .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent")
        .header("x-goog-api-key", apiKey)
        .header("Content-Type", "application/json; charset=utf-8")
        .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()
    client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) {
            val errorBody = response.body?.string().orEmpty()
            throw java.io.IOException(
                summarizeGeminiHttpError(response.code, errorBody)
            )
        }
        val payload = response.body?.string().orEmpty()
        val root = org.json.JSONObject(payload)
        val candidates = root.optJSONArray("candidates") ?: throw java.io.IOException("Gemini response has no candidates")
        val parts = candidates.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?: throw java.io.IOException("Gemini response has no text parts")
        val result = buildString {
            for (i in 0 until parts.length()) {
                val text = parts.optJSONObject(i)?.optString("text").orEmpty()
                if (text.isNotBlank()) append(text).append(' ')
            }
        }.trim()
        if (result.isBlank()) throw java.io.IOException("Gemini returned empty translation")
        return result
    }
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

private fun saveGeminiApiKeys(context: Context, apiKeys: List<String>) {
    require(apiKeys.isNotEmpty() && apiKeys.size <= 10) { "تعداد کلیدها باید بین ۱ تا ۱۰ باشد." }
    val payload = org.json.JSONArray(apiKeys).toString()
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, getGeminiEncryptionKey())
    val encrypted = Base64.encodeToString(cipher.doFinal(payload.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
    val saved = context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE).edit()
        .putString("keys_ciphertext", encrypted).putString("keys_iv", iv)
        .remove("ciphertext").remove("iv").commit()
    check(saved) { "ذخیره‌سازی کلیدها انجام نشد." }
    check(loadGeminiApiKeys(context) == apiKeys) { "تأیید کلیدهای ذخیره‌شده ناموفق بود." }
}

private fun loadGeminiApiKeys(context: Context): List<String> {
    val prefs = context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE)
    val encrypted = prefs.getString("keys_ciphertext", null)
    if (encrypted != null) {
        val ivText = prefs.getString("keys_iv", null) ?: error("اطلاعات رمزگذاری کلیدها ناقص است.")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getGeminiEncryptionKey(), GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP)))
        val payload = String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
        val array = org.json.JSONArray(payload)
        return (0 until array.length()).map { array.getString(it).trim() }.filter { it.isNotBlank() }.distinct().take(10)
    }
    val legacy = loadGeminiApiKey(context)
    return if (legacy.isBlank()) emptyList() else listOf(legacy)
}

private fun saveGeminiApiKey(context: Context, apiKey: String) {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, getGeminiEncryptionKey())
    val encrypted = Base64.encodeToString(cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
    val saved = context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE).edit()
        .putString("ciphertext", encrypted).putString("iv", iv).commit()
    check(saved) { "ذخیره‌سازی در حافظه دستگاه انجام نشد." }
    val verify = loadGeminiApiKey(context)
    check(verify == apiKey) { "کلید پس از ذخیره قابل بازیابی نیست." }
}

private fun loadGeminiApiKey(context: Context): String {
    val prefs = context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE)
    val encrypted = prefs.getString("ciphertext", null) ?: return ""
    return try {
        val ivText = prefs.getString("iv", null) ?: error("شناسه رمزگذاری کلید ناقص است.")
        val iv = Base64.decode(ivText, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getGeminiEncryptionKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
    } catch (e: Exception) {
        // Preserve the ciphertext. Keystore loss or device migration must not silently
        // erase the user's saved API key; report recovery failure to the UI instead.
        throw IllegalStateException("کلید ذخیره شده قابل رمزگشایی نیست؛ داده ذخیره‌شده حذف نشده است.", e)
    }
}

private fun clearGeminiApiKey(context: Context) {
    context.getSharedPreferences(GEMINI_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(GEMINI_KEY_ALIAS) } }
}
