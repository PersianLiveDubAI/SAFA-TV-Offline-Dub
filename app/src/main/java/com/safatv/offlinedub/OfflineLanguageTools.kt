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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.google.mlkit.common.model.DownloadConditions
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
        if (File(w, "tiny-encoder.int8.onnx").exists() && File(w, "tiny-decoder.int8.onnx").exists() && File(w, "tiny-tokens.txt").exists()) {
            modelReady = true
            speechStatus = "مدل چندزبانه Whisper نصب است؛ تشخیص بدون اینترنت انجام می‌شود."
        }
        val v = voiceFilesDir()
        if (File(v, "fa_IR-gyro-medium.onnx").exists() && File(v, "tokens.txt").exists() && File(v, "espeak-ng-data").isDirectory) {
            voiceReady = true
            voiceStatus = "صدای فارسی Gyro نصب و آماده است؛ به TTS سامسونگ وابسته نیست."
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
        val voice = OfflineTts(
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
        )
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
                translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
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
        val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBytes, SAMPLE_RATE * 2))
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { "راه‌اندازی میکروفون ناموفق بود." }
        val shortBuffer = ShortArray(4096)
        val phrase = ArrayList<Float>(SAMPLE_RATE * 8)
        var quietSamples = 0
        var speechSeen = false
        try {
            recorder.startRecording()
            while (offlineDub) {
                currentCoroutineContext().ensureActive()
                val count = recorder.read(shortBuffer, 0, shortBuffer.size)
                currentCoroutineContext().ensureActive()
                if (count <= 0) continue
                var energy = 0.0
                for (i in 0 until count) {
                    val sample = shortBuffer[i].toFloat() / 32768.0f
                    phrase.add(sample)
                    energy += sample * sample
                }
                val rms = kotlin.math.sqrt(energy / count).toFloat()
                if (rms > 0.012f) {
                    speechSeen = true
                    quietSamples = 0
                } else if (speechSeen) {
                    quietSamples += count
                }
                val maxPhrase = SAMPLE_RATE * 9
                if ((speechSeen && quietSamples >= SAMPLE_RATE * 7 / 10 && phrase.size >= SAMPLE_RATE) || phrase.size >= maxPhrase) {
                    currentCoroutineContext().ensureActive()
                    val audio = phrase.toFloatArray()
                    phrase.clear()
                    quietSamples = 0
                    speechSeen = false
                    processing = true
                    listening = false
                    status = "در حال تشخیص گفتار آفلاین…"
                    val stream = newRecognizer.createStream()
                    try {
                        stream.acceptWaveform(audio, SAMPLE_RATE)
                        newRecognizer.decode(stream)
                        val text = newRecognizer.getResult(stream).text.trim()
                        if (text.isNotBlank()) translateAndSpeak(text, language)
                    } finally { stream.release() }
                    processing = false
                    listening = true
                    status = "میکروفون دوباره فعال است."
                }
            }
        } finally {
            try { recorder.stop() } catch (_: Exception) { }
            recorder.release()
        }
    }

    suspend fun downloadWhisper() = withContext(Dispatchers.IO) {
        val dir = whisperFilesDir()
        dir.mkdirs()
        val files = listOf(
            "tiny-encoder.int8.onnx" to "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-encoder.int8.onnx",
            "tiny-decoder.int8.onnx" to "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-decoder.int8.onnx",
            "tiny-tokens.txt" to "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-tokens.txt"
        )
        for ((name, url) in files) downloadFile(url, File(dir, name))
        require(File(dir, "tiny-encoder.int8.onnx").length() > 1_000_000 && File(dir, "tiny-decoder.int8.onnx").length() > 10_000_000 && File(dir, "tiny-tokens.txt").length() > 100_000) {
            "فایل‌های مدل Whisper ناقص دریافت شدند."
        }
    }

    suspend fun downloadPersianVoice() = withContext(Dispatchers.IO) {
        val destination = voiceFilesDir()
        val archive = File(context.cacheDir, "$PERSIAN_TTS_DIR.tar.bz2")
        downloadFile("https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$PERSIAN_TTS_DIR.tar.bz2", archive)
        val staging = File(context.filesDir, "$PERSIAN_TTS_DIR-staging")
        staging.deleteRecursively()
        staging.mkdirs()
        TarArchiveInputStream(BZip2CompressorInputStream(FileInputStream(archive))).use { tar ->
            var entry = tar.nextTarEntry
            while (entry != null) {
                val out = File(staging, entry.name)
                val base = staging.canonicalPath + File.separator
                require(out.canonicalPath.startsWith(base) || out.canonicalPath == staging.canonicalPath) { "مسیر نامعتبر در بسته مدل" }
                if (entry.isDirectory) out.mkdirs() else {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { output -> tar.copyTo(output) }
                }
                entry = tar.nextTarEntry
            }
        }
        val source = File(staging, PERSIAN_TTS_DIR).takeIf { it.isDirectory } ?: staging
        require(File(source, "fa_IR-gyro-medium.onnx").exists() && File(source, "tokens.txt").exists() && File(source, "espeak-ng-data").isDirectory) {
            "ساختار بسته صدای فارسی معتبر نیست."
        }
        destination.deleteRecursively()
        if (!source.renameTo(destination)) source.copyRecursively(destination, overwrite = true)
        staging.deleteRecursively()
        archive.delete()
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
        Text("تشخیص گفتار و دوبلهٔ کاملاً آفلاین", color = OfflineGold, fontSize = 16.sp)
        Text("تشخیص گفتار با Whisper چندزبانه و صدای فارسی با Piper انجام می‌شود؛ به موتور سامسونگ یا سرویس گفتار آنلاین وابسته نیست.", color = OfflineSoft, fontSize = 10.sp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            items(languages) { item ->
                FilterChip(selected = selected == item, onClick = { selected = item }, label = { Text(item.title, fontSize = 11.sp) })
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
        Text(speechStatus, color = OfflineSoft, fontSize = 10.sp)
        Text(voiceStatus, color = OfflineSoft, fontSize = 10.sp)
        Text(status, color = OfflineGold, fontSize = 11.sp)
        if (recognizedText.isNotBlank()) Text("متن تشخیص‌داده‌شده: $recognizedText", color = OfflineSoft, fontSize = 11.sp)
        if (translatedText.isNotBlank()) {
            Text("خروجی فارسی: $translatedText", color = OfflineSoft, fontSize = 12.sp)
            OutlinedButton(onClick = { scope.launch { runCatching { speakPersian(translatedText) }.onFailure { status = it.localizedMessage ?: "خطای پخش صدا" } } }) {
                Icon(Icons.Default.VolumeUp, null); Text("پخش دوباره صدای فارسی")
            }
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("۱) دانلود موتور تشخیص چندزبانه Whisper", color = OfflineGold, fontSize = 14.sp)
        Text("یک مدل چندزبانه برای فارسی، انگلیسی، ترکی، عربی، فرانسوی، آلمانی، اسپانیایی، روسی و عبری. حجم دانلود حدود ۱۰۴ مگابایت است.", color = OfflineSoft, fontSize = 10.sp)
        Button(enabled = !downloadingSpeech && !modelReady, onClick = {
            scope.launch {
                downloadingSpeech = true
                speechStatus = "در حال دریافت مدل Whisper (حدود ۱۰۴ مگابایت)…"
                try { downloadWhisper(); modelReady = true; speechStatus = "مدل Whisper نصب شد و آفلاین آماده است." }
                catch (e: Exception) { speechStatus = "دانلود مدل ناموفق بود: ${e.localizedMessage ?: "خطا"}" }
                finally { downloadingSpeech = false }
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text(if (downloadingSpeech) "در حال دانلود مدل…" else if (modelReady) "مدل تشخیص نصب شده" else "دانلود مدل تشخیص گفتار")
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("۲) دانلود صدای فارسی Piper", color = OfflineGold, fontSize = 14.sp)
        Text("صدای فارسی Gyro با موتور محلی Sherpa-ONNX؛ مستقل از موتور TTS گوشی. حجم بسته به نسخه مدل متغیر است.", color = OfflineSoft, fontSize = 10.sp)
        Button(enabled = !downloadingVoice && !voiceReady, onClick = {
            scope.launch {
                downloadingVoice = true
                voiceStatus = "در حال دریافت بسته صدای فارسی…"
                try { downloadPersianVoice(); voiceReady = true; voiceStatus = "صدای فارسی Gyro نصب شد و آفلاین آماده است." }
                catch (e: Exception) { voiceStatus = "دانلود صدای فارسی ناموفق بود: ${e.localizedMessage ?: "خطا"}" }
                finally { downloadingVoice = false }
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text(if (downloadingVoice) "در حال دانلود صدا…" else if (voiceReady) "صدای فارسی نصب شده" else "دانلود صدای دوبله فارسی")
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("دانلود زبان‌های ترجمه به فارسی", color = OfflineGold, fontSize = 14.sp)
        Text("این بخش همان Google ML Kit فعلی پروژه است؛ مدل ترجمه برای استفادهٔ بعدی آفلاین دانلود می‌شود.", color = OfflineSoft, fontSize = 10.sp)
        languages.filter { it.translateCode != TranslateLanguage.PERSIAN }.forEach { language ->
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("${language.title} ← فارسی", color = OfflineSoft, modifier = Modifier.weight(1f), fontSize = 11.sp)
                TextButton(onClick = {
                    scope.launch {
                        val translator = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(language.translateCode).setTargetLanguage(TranslateLanguage.PERSIAN).build())
                        status = "در حال دانلود مدل ترجمه ${language.title}…"
                        translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
                            .addOnSuccessListener { status = "مدل ترجمه ${language.title} آمادهٔ استفادهٔ آفلاین است."; translator.close() }
                            .addOnFailureListener { status = "دانلود مدل ترجمه ناموفق بود: ${it.localizedMessage ?: "خطا"}"; translator.close() }
                    }
                }) { Icon(Icons.Default.Download, null); Text("دانلود", fontSize = 10.sp) }
            }
        }
    }
}

private fun downloadFile(url: String, destination: File) {
    destination.parentFile?.mkdirs()
    val temporary = File(destination.parentFile, destination.name + ".part")
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 30000
        readTimeout = 180000
        instanceFollowRedirects = true
        setRequestProperty("User-Agent", "SAFA-TV-Offline-Dub/1.0")
    }
    try {
        connection.connect()
        if (connection.responseCode !in 200..299) throw IllegalStateException("HTTP ${connection.responseCode}")
        connection.inputStream.use { input -> FileOutputStream(temporary).use { output -> input.copyTo(output) } }
        if (destination.exists()) destination.delete()
        check(temporary.renameTo(destination)) { "ذخیره فایل مدل ناموفق بود." }
    } finally {
        connection.disconnect()
        if (temporary.exists()) temporary.delete()
    }
}
