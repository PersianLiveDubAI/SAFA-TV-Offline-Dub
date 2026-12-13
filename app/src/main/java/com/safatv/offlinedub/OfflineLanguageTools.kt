package com.safatv.offlinedub

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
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

private val OfflineGold = androidx.compose.ui.graphics.Color(0xFFFFD166)
private val OfflineSoft = androidx.compose.ui.graphics.Color(0xFFE9D9B0)
private const val SAMPLE_RATE = 16000
private const val WHISPER_DIR = "safa-whisper-tiny-multilingual"
private const val PERSIAN_TTS_DIR = "vits-piper-fa_IR-gyro-medium"

private data class SpeechLanguage(val title: String, val translateCode: String, val whisperCode: String)

@Composable
fun OfflineLanguageTools(offlineDub: Boolean, onOfflineDubChange: (Boolean) -> Unit) {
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
    var status by remember { mutableStateOf("ابتدا مدل تشخیص و صدای فارسی را دانلود کنید.") }
    var speechStatus by remember { mutableStateOf("مدل Whisper چندزبانه هنوز نصب نشده است.") }
    var voiceStatus by remember { mutableStateOf("صدای فارسی Piper هنوز نصب نشده است.") }
    var downloadingSpeech by remember { mutableStateOf(false) }
    var downloadingVoice by remember { mutableStateOf(false) }
    var speechProgress by remember { mutableFloatStateOf(0f) }
    var voiceProgress by remember { mutableFloatStateOf(0f) }
    var speechPhase by remember { mutableStateOf("آماده دانلود") }
    var voicePhase by remember { mutableStateOf("آماده دانلود") }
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
        val w = whisperFilesDir()
        if (isWhisperModelValid(w)) {
            modelReady = true
            speechStatus = "مدل چندزبانه Whisper نصب است؛ تشخیص بدون اینترنت انجام می‌شود."
        } else { w.deleteRecursively() }
        val v = voiceFilesDir()
        if (isPersianVoiceValid(v)) {
            voiceReady = true
            voiceStatus = "صدای فارسی Gyro نصب و آماده است؛ به TTS سامسونگ وابسته نیست."
        }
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
        check(isWhisperModelValid(w)) { "فایل‌های Whisper ناقص یا خراب هستند؛ مدل را دوباره دانلود کنید." }
        check(isPersianVoiceValid(v)) { "فایل‌های صدای فارسی ناقص یا خراب هستند؛ صدا را دوباره دانلود کنید." }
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
            rec.release()
            throw error
        }
        rec to voice
    }

    suspend fun speakPersian(text: String) = withContext(Dispatchers.Default) {
        val engine = tts ?: throw IllegalStateException("مدل صدای فارسی بارگذاری نشده است")
        val audio = engine.generateWithConfig(text, GenerationConfig(sid = 0, speed = 1.0f, silenceScale = 0.15f))
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(audio.sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minBuffer = AudioTrack.getMinBufferSize(audio.sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuffer, audio.sampleRate / 2 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        try {
            track.play()
            var offset = 0
            while (offset < audio.samples.size) {
                currentCoroutineContext().ensureActive()
                val written = track.write(audio.samples, offset, audio.samples.size - offset, AudioTrack.WRITE_BLOCKING)
                if (written < 0) throw IllegalStateException("پخش صدای فارسی ناموفق بود: $written")
                offset += written
            }
            while (track.playbackHeadPosition < audio.samples.size) {
                currentCoroutineContext().ensureActive()
                kotlinx.coroutines.delay(80)
            }
        } finally {
            track.pause()
            track.flush()
            track.release()
        }
    }

    suspend fun translateAndSpeak(sourceText: String, language: SpeechLanguage) {
        if (sourceText.isBlank()) return
        recognizedText = sourceText
        val translated = if (language.translateCode == TranslateLanguage.PERSIAN) sourceText else {
            val translator = Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(language.translateCode)
                    .setTargetLanguage(TranslateLanguage.PERSIAN)
                    .build()
            )
            try {
                val manager = RemoteModelManager.getInstance()
                val sourceModel = TranslateRemoteModel.Builder(language.translateCode).build()
                val targetModel = TranslateRemoteModel.Builder(TranslateLanguage.PERSIAN).build()
                check(manager.isModelDownloaded(sourceModel).await() && manager.isModelDownloaded(targetModel).await()) {
                    "مدل ترجمه ${language.title} یا فارسی نصب نیست؛ ابتدا آن را از بخش دانلود زبان‌ها دریافت کنید."
                }
                translator.translate(sourceText).await()
            } finally { translator.close() }
        }
        translatedText = translated
        status = "ترجمه انجام شد؛ صدای فارسی در حال پخش است."
        speakPersian(translated)
    }

    suspend fun startOfflineLoop(language: SpeechLanguage) {
        val permission = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
        check(permission == PackageManager.PERMISSION_GRANTED) { "مجوز میکروفون لازم است." }
        val (newRecognizer, newTts) = loadEngines(language)
        recognizer = newRecognizer
        tts = newTts
        speechStatus = "Whisper مستقل و آفلاین فعال است (${language.title})."
        voiceStatus = "Piper فارسی فعال است؛ مستقل از موتور گفتار گوشی."
        listening = true
        status = "میکروفون فعال است؛ گفتار پس از مکث کوتاه پردازش می‌شود."
        val minBytes = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minBytes > 0) { "گوشی نرخ نمونه‌برداری ۱۶ کیلوهرتز را پشتیبانی نکرد؛ لطفاً نسخه سازگار با گوشی ساخته شود." }
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBytes * 2, SAMPLE_RATE * 4))
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { "راه‌اندازی میکروفون ناموفق بود." }
        val shortBuffer = ShortArray(4096)
        val phrase = ArrayList<Float>(SAMPLE_RATE * 8)
        var quietSamples = 0
        var speechSeen = false
        try {
            recorder.startRecording()
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = recorder.read(shortBuffer, 0, shortBuffer.size, AudioRecord.READ_NON_BLOCKING)
                currentCoroutineContext().ensureActive()
                if (count <= 0) { kotlinx.coroutines.delay(10); continue }
                var energy = 0.0
                for (i in 0 until count) {
                    val sample = shortBuffer[i].toFloat() / 32768.0f
                    phrase.add(sample)
                    energy += sample * sample
                }
                val rms = kotlin.math.sqrt(energy / count).toFloat()
                if (rms > 0.006f) {
                    speechSeen = true
                    quietSamples = 0
                } else if (speechSeen) {
                    quietSamples += count
                }
                val maxPhrase = SAMPLE_RATE * 9
                if ((speechSeen && quietSamples >= SAMPLE_RATE * 9 / 10 && phrase.size >= SAMPLE_RATE) || phrase.size >= maxPhrase) {
                    currentCoroutineContext().ensureActive()
                    val audio = phrase.toFloatArray()
                    phrase.clear()
                    quietSamples = 0
                    speechSeen = false
                    processing = true
                    listening = false
                    status = "در حال تشخیص گفتار آفلاین…"
                    // Stop capture while translating and speaking to prevent the TTS output
                    // from being re-captured by the microphone and creating a feedback loop.
                    recorder.stop()
                    try {
                        val stream = newRecognizer.createStream()
                        try {
                            stream.acceptWaveform(audio, SAMPLE_RATE)
                            newRecognizer.decode(stream)
                            val text = newRecognizer.getResult(stream).text.trim()
                            if (text.isNotBlank()) translateAndSpeak(text, language)
                            else status = "گفتاری تشخیص داده نشد؛ دوباره صحبت کنید."
                        } finally { stream.release() }
                    } catch (e: Exception) {
                        status = "خطای پردازش گفتار: ${e.localizedMessage ?: "نامشخص"}"
                    } finally {
                        processing = false
                        currentCoroutineContext().ensureActive()
                        recorder.startRecording()
                        listening = true
                        status = "میکروفون دوباره فعال است."
                    }
                }
            }
        } finally {
            try { recorder.stop() } catch (_: Exception) { }
            recorder.release()
        }
    }

    suspend fun downloadWhisper() = withContext(Dispatchers.IO) {
        val archive = File(context.cacheDir, "sherpa-onnx-whisper-tiny.tar.bz2")
        val staging = File(context.filesDir, "$WHISPER_DIR-staging")
        val destination = whisperFilesDir()
        staging.deleteRecursively(); staging.mkdirs()
        speechPhase = "دریافت فایل‌ها"
        downloadFile(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.tar.bz2",
            archive
        ) { done, total -> speechProgress = if (total > 0) (done.toFloat() / total).coerceIn(0f, 0.84f) else 0f }
        speechProgress = 0.86f
        speechPhase = "استخراج مدل"
        speechStatus = "دانلود کامل شد؛ در حال استخراج و بررسی فایل‌های Whisper…"
        extractTarBz2(archive, staging)
        speechProgress = 0.93f
        speechPhase = "اعتبارسنجی فایل‌ها"
        val encoder = staging.walkTopDown().firstOrNull { it.name == "tiny-encoder.int8.onnx" }
            ?: error("فایل encoder در بسته Whisper پیدا نشد")
        val modelDir = encoder.parentFile ?: error("پوشه مدل Whisper نامعتبر است")
        require(File(modelDir, "tiny-encoder.int8.onnx").length() > 10_000_000 &&
            File(modelDir, "tiny-decoder.int8.onnx").length() > 80_000_000 &&
            File(modelDir, "tiny-tokens.txt").length() > 700_000) { "بسته Whisper ناقص است؛ دوباره دانلود کنید." }
        speechProgress = 0.97f
        speechPhase = "نصب نهایی مدل"
        speechStatus = "فایل‌های Whisper معتبرند؛ در حال نصب نهایی مدل…"
        val installStage = File(context.filesDir, "$WHISPER_DIR-installing")
        installStage.deleteRecursively(); installStage.mkdirs()
        listOf("tiny-encoder.int8.onnx", "tiny-decoder.int8.onnx", "tiny-tokens.txt").forEach { name ->
            File(modelDir, name).copyTo(File(installStage, name), overwrite = true)
        }
        installDirectoryAtomically(installStage, destination)
        check(isWhisperModelValid(destination)) { "بررسی نهایی مدل Whisper ناموفق بود." }
        speechProgress = 1f
        speechPhase = "نصب کامل شد"
        archive.delete(); staging.deleteRecursively()
    }

    suspend fun downloadPersianVoice() = withContext(Dispatchers.IO) {
        val destination = voiceFilesDir()
        val archive = File(context.cacheDir, "$PERSIAN_TTS_DIR.tar.bz2")
        val staging = File(context.filesDir, "$PERSIAN_TTS_DIR-staging")
        staging.deleteRecursively(); staging.mkdirs()
        voicePhase = "دریافت فایل‌ها"
        downloadFile("https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$PERSIAN_TTS_DIR.tar.bz2", archive) { done, total ->
            voiceProgress = if (total > 0) (done.toFloat() / total).coerceIn(0f, 0.84f) else 0f
        }
        voiceProgress = 0.86f
        voicePhase = "استخراج مدل و داده‌های گفتار"
        voiceStatus = "دانلود کامل شد؛ در حال استخراج و بررسی صدای Gyro…"
        extractTarBz2(archive, staging)
        voiceProgress = 0.93f
        voicePhase = "اعتبارسنجی مدل و eSpeak"
        val model = staging.walkTopDown().firstOrNull { it.name == "fa_IR-gyro-medium.onnx" }
            ?: error("فایل صدای Gyro در بسته دانلودشده پیدا نشد")
        val source = model.parentFile ?: error("پوشه صدای فارسی نامعتبر است")
        require(File(source, "fa_IR-gyro-medium.onnx").length() > 1_000_000 &&
            File(source, "tokens.txt").length() > 1_000 &&
            File(source, "espeak-ng-data").isDirectory && File(source, "espeak-ng-data").list()?.isNotEmpty() == true) {
            "بسته صدای فارسی ناقص است؛ فایل مدل، tokens یا داده‌های eSpeak موجود نیست."
        }
        voiceProgress = 0.97f
        voicePhase = "نصب نهایی صدا"
        voiceStatus = "فایل‌های Piper معتبرند؛ در حال نصب نهایی صدا…"
        val installStage = File(context.filesDir, "$PERSIAN_TTS_DIR-installing")
        installStage.deleteRecursively()
        source.copyRecursively(installStage, overwrite = true)
        require(File(installStage, "fa_IR-gyro-medium.onnx").length() > 1_000_000 &&
            File(installStage, "tokens.txt").length() > 1_000 &&
            File(installStage, "espeak-ng-data").list()?.isNotEmpty() == true) { "اعتبارسنجی صدای فارسی ناموفق بود." }
        installDirectoryAtomically(installStage, destination)
        check(isPersianVoiceValid(destination)) { "بررسی نهایی صدای Gyro ناموفق بود." }
        voiceProgress = 1f
        voicePhase = "نصب کامل شد"
        archive.delete(); staging.deleteRecursively()
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onOfflineDubChange(true) else status = "مجوز میکروفون داده نشد."
    }

    LaunchedEffect(offlineDub, selected, modelReady, voiceReady, translationDownloaded[selected.translateCode]) {
        if (!offlineDub) {
            stopEngines()
            status = "دوبله آفلاین خاموش است."
            return@LaunchedEffect
        }
        if (!modelReady || !voiceReady) {
            status = "برای شروع، ابتدا مدل تشخیص Whisper و صدای فارسی Gyro را دانلود کنید."
            onOfflineDubChange(false)
            return@LaunchedEffect
        }
        if (selected.translateCode != TranslateLanguage.PERSIAN && translationDownloaded[selected.translateCode] != true) {
            status = "ابتدا مدل ترجمه ${selected.title} به فارسی را از بخش دانلود زبان‌ها نصب کنید."
            onOfflineDubChange(false)
            return@LaunchedEffect
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            onOfflineDubChange(false)
            return@LaunchedEffect
        }
        stopEngines()
        loopJob = scope.launch(Dispatchers.IO) {
            try { startOfflineLoop(selected) }
            catch (e: Exception) {
                status = "خطای موتور آفلاین: ${e.localizedMessage ?: "نامشخص"}"
                onOfflineDubChange(false)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("تشخیص گفتار و دوبلهٔ کاملاً آفلاین", color = OfflineGold, fontSize = 17.sp)
        Text("تشخیص گفتار با Whisper چندزبانه و صدای فارسی با Piper انجام می‌شود؛ به موتور سامسونگ یا سرویس گفتار آنلاین وابسته نیست.", color = OfflineSoft, fontSize = 12.sp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            items(languages) { item ->
                FilterChip(selected = selected == item, onClick = { selected = item }, label = { Text(item.title, fontSize = 13.sp) })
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
        Text(speechStatus, color = OfflineSoft, fontSize = 12.sp)
        Text(voiceStatus, color = OfflineSoft, fontSize = 12.sp)
        Text(status, color = OfflineGold, fontSize = 13.sp)
        if (recognizedText.isNotBlank()) Text("متن تشخیص‌داده‌شده: $recognizedText", color = OfflineSoft, fontSize = 13.sp)
        if (translatedText.isNotBlank()) {
            Text("خروجی فارسی: $translatedText", color = OfflineSoft, fontSize = 14.sp)
            OutlinedButton(onClick = { scope.launch { runCatching { speakPersian(translatedText) }.onFailure { status = it.localizedMessage ?: "خطای پخش صدا" } } }) {
                Icon(Icons.Default.VolumeUp, null); Text("پخش دوباره صدای فارسی")
            }
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("۱) دانلود موتور تشخیص چندزبانه Whisper", color = OfflineGold, fontSize = 15.sp)
        Text("یک مدل چندزبانه برای فارسی، انگلیسی، ترکی، عربی، فرانسوی، آلمانی، اسپانیایی، روسی و عبری. حجم دانلود حدود ۱۰۴ مگابایت است.", color = OfflineSoft, fontSize = 12.sp)
        Button(enabled = !downloadingSpeech && !modelReady, onClick = {
            scope.launch {
                downloadingSpeech = true; speechProgress = 0f; speechPhase = "آماده‌سازی دانلود"
                speechStatus = "در حال دریافت بسته رسمی Whisper؛ نصب پس از استخراج و اعتبارسنجی تکمیل می‌شود…"
                try { downloadWhisper(); modelReady = true; speechProgress = 1f; speechPhase = "نصب کامل شد"; speechStatus = "✓ مدل Whisper نصب و بررسی شد؛ تشخیص آفلاین آماده است." }
                catch (e: Exception) { modelReady = false; speechPhase = "ناموفق"; speechStatus = "دانلود/نصب Whisper ناموفق بود: ${e.localizedMessage ?: "خطا"}" }
                finally { downloadingSpeech = false }
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(if (modelReady) Icons.Default.CheckCircle else Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text(if (downloadingSpeech) "در حال دانلود Whisper…" else if (modelReady) "✓ مدل تشخیص نصب شده" else "دانلود مدل تشخیص گفتار")
        }
        if (downloadingSpeech) {
            if (speechProgress > 0f) LinearProgressIndicator(progress = { speechProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text("${speechPhase} — ${(speechProgress * 100).toInt()}٪", color = OfflineGold, fontSize = 13.sp)
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("۲) دانلود صدای فارسی Piper", color = OfflineGold, fontSize = 15.sp)
        Text("صدای فارسی Gyro با موتور محلی Sherpa-ONNX؛ مستقل از موتور TTS گوشی. حجم بسته به نسخه مدل متغیر است.", color = OfflineSoft, fontSize = 12.sp)
        Button(enabled = !downloadingVoice && !voiceReady, onClick = {
            scope.launch {
                downloadingVoice = true; voiceProgress = 0f; voicePhase = "آماده‌سازی دانلود"
                voiceStatus = "در حال دریافت بسته صدای Gyro؛ نصب پس از استخراج و اعتبارسنجی تکمیل می‌شود…"
                try { downloadPersianVoice(); voiceReady = true; voiceProgress = 1f; voicePhase = "نصب کامل شد"; voiceStatus = "✓ صدای فارسی Gyro نصب و بررسی شد؛ پخش آفلاین آماده است." }
                catch (e: Exception) { voiceReady = false; voicePhase = "ناموفق"; voiceStatus = "دانلود/نصب صدای فارسی ناموفق بود: ${e.localizedMessage ?: "خطا"}" }
                finally { downloadingVoice = false }
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(if (voiceReady) Icons.Default.CheckCircle else Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text(if (downloadingVoice) "در حال دانلود صدا…" else if (voiceReady) "✓ صدای فارسی نصب شده" else "دانلود صدای دوبله فارسی")
        }
        if (downloadingVoice) {
            if (voiceProgress > 0f) LinearProgressIndicator(progress = { voiceProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text("${voicePhase} — ${(voiceProgress * 100).toInt()}٪", color = OfflineGold, fontSize = 13.sp)
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("دانلود زبان‌های ترجمه به فارسی", color = OfflineGold, fontSize = 15.sp)
        Text("این بخش همان Google ML Kit فعلی پروژه است؛ مدل ترجمه برای استفادهٔ بعدی آفلاین دانلود می‌شود.", color = OfflineSoft, fontSize = 12.sp)
        languages.filter { it.translateCode != TranslateLanguage.PERSIAN }.forEach { language ->
            val isDone = translationDownloaded[language.translateCode] == true
            val isBusy = translationDownloading[language.translateCode] == true
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("${language.title} ← فارسی", color = OfflineSoft, modifier = Modifier.weight(1f), fontSize = 13.sp)
                if (isDone) {
                    Icon(Icons.Default.CheckCircle, contentDescription = "دانلود شده", tint = androidx.compose.ui.graphics.Color(0xFF42D17A))
                    Text("دانلود شد", color = androidx.compose.ui.graphics.Color(0xFF42D17A), fontSize = 12.sp)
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
                    }) { Icon(Icons.Default.Download, null); Text(if (isBusy) "در حال دانلود" else "دانلود", fontSize = 12.sp) }
                }
            }
            if (isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text("در حال دانلود مدل ${language.title}… (ML Kit درصد دقیق را ارائه نمی‌کند)", color = OfflineGold, fontSize = 12.sp)
            }
        }
    }
}


private fun isWhisperModelValid(dir: File): Boolean =
    File(dir, "tiny-encoder.int8.onnx").length() > 10_000_000L &&
    File(dir, "tiny-decoder.int8.onnx").length() > 80_000_000L &&
    File(dir, "tiny-tokens.txt").length() > 700_000L

private fun isPersianVoiceValid(dir: File): Boolean {
    val espeak = File(dir, "espeak-ng-data")
    return File(dir, "fa_IR-gyro-medium.onnx").length() > 50_000_000L &&
        File(dir, "tokens.txt").length() > 1_000L &&
        espeak.isDirectory && espeak.walkTopDown().any { it.isFile && it.length() > 0L }
}

private fun extractTarBz2(archive: File, destination: File) {
    val root = destination.canonicalFile
    TarArchiveInputStream(BZip2CompressorInputStream(FileInputStream(archive))).use { tar ->
        var entry = tar.nextTarEntry
        while (entry != null) {
            val out = File(root, entry.name).canonicalFile
            require(out.path.startsWith(root.path + File.separator) || out == root) { "مسیر نامعتبر در فایل فشرده" }
            when {
                entry.isDirectory -> out.mkdirs()
                entry.isFile -> {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { output ->
                        // TarArchiveInputStream continues with the next entry after the current
                        // one. copyTo() would consume the entire remaining archive into this file.
                        // Copy exactly this entry's declared byte count instead.
                        var remaining = entry.size
                        val buffer = ByteArray(64 * 1024)
                        while (remaining > 0L) {
                            val requested = minOf(buffer.size.toLong(), remaining).toInt()
                            val count = tar.read(buffer, 0, requested)
                            check(count > 0) { "فایل ${entry.name} در آرشیو ناقص است." }
                            output.write(buffer, 0, count)
                            remaining -= count
                        }
                    }
                }
                else -> error("نوع فایل پشتیبانی‌نشده در آرشیو: ${entry.name}")
            }
            entry = tar.nextTarEntry
        }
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
                readTimeout = 600000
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
