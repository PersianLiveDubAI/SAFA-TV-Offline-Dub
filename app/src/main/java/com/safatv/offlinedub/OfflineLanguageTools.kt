package com.safatv.offlinedub

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.ModelDownloadListener
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.content.Context
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.SpeechService
import org.vosk.android.RecognitionListener as VoskRecognitionListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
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
import java.util.Locale

private val OfflineGold = androidx.compose.ui.graphics.Color(0xFFFFD166)
private val OfflineSoft = androidx.compose.ui.graphics.Color(0xFFE9D9B0)

private data class SpeechLanguage(val title: String, val translateCode: String, val tag: String)

@Composable
fun OfflineLanguageTools(offlineDub: Boolean, onOfflineDubChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val handler = remember { Handler(Looper.getMainLooper()) }
    val languages = remember {
        listOf(
            SpeechLanguage("فارسی", TranslateLanguage.PERSIAN, "fa-IR"),
            SpeechLanguage("انگلیسی", TranslateLanguage.ENGLISH, "en-US"),
            SpeechLanguage("عربی", TranslateLanguage.ARABIC, "ar-SA"),
            SpeechLanguage("ترکی", TranslateLanguage.TURKISH, "tr-TR"),
            SpeechLanguage("روسی", TranslateLanguage.RUSSIAN, "ru-RU"),
            SpeechLanguage("آلمانی", TranslateLanguage.GERMAN, "de-DE"),
            SpeechLanguage("فرانسوی", TranslateLanguage.FRENCH, "fr-FR"),
            SpeechLanguage("اسپانیایی", TranslateLanguage.SPANISH, "es-ES")
        )
    }
    var selected by remember { mutableStateOf(languages[1]) }
    var recognizedText by remember { mutableStateOf("") }
    var translatedText by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("زبان صدای شبکه را انتخاب کنید.") }
    var ttsStatus by remember { mutableStateOf("در حال بررسی موتور گفتار فارسی…") }
    var speechEngineStatus by remember { mutableStateOf("در حال بررسی موتور تشخیص گفتار…") }
    var translating by remember { mutableStateOf(false) }
    var downloadingSpeech by remember { mutableStateOf(false) }
    var downloadingPersianVosk by remember { mutableStateOf(false) }
    var voskModelStatus by remember { mutableStateOf("مدل تشخیص فارسی Vosk هنوز دانلود نشده است.") }
    var voskModel by remember { mutableStateOf<Model?>(null) }
    var voskRecognizer by remember { mutableStateOf<Recognizer?>(null) }
    var voskService by remember { mutableStateOf<SpeechService?>(null) }
    val scope = rememberCoroutineScope()
    var ttsReady by remember { mutableStateOf(false) }
    var ttsEngine by remember { mutableStateOf<TextToSpeech?>(null) }
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    var isSpeaking by remember { mutableStateOf(false) }
    var processing by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    val latestOfflineDub by rememberUpdatedState(offlineDub)
    val latestSelected by rememberUpdatedState(selected)
    val latestProcessing by rememberUpdatedState(processing)
    val latestSpeaking by rememberUpdatedState(isSpeaking)

    LaunchedEffect(Unit) {
        val modelDir = File(context.filesDir, "vosk-model-small-fa-0.42")
        if (File(modelDir, "conf").exists() && File(modelDir, "am").exists()) {
            try {
                voskModel = withContext(Dispatchers.IO) { Model(modelDir.absolutePath) }
                voskModelStatus = "مدل آفلاین تشخیص فارسی نصب و آماده است."
            } catch (e: Exception) {
                voskModelStatus = "مدل فارسی پیدا شد اما بارگذاری نشد: ${e.localizedMessage ?: "خطا"}"
            }
        }
    }

    fun speechIntent(tag: String): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    }

    fun openSpeechSettings() {
        val candidates = listOf(
            Intent("android.settings.VOICE_INPUT_SETTINGS"),
            Intent("com.google.android.voicesettings"),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) try { context.startActivity(intent); return } catch (_: Exception) { }
        status = "تنظیمات موتور تشخیص گفتار در این گوشی باز نشد."
    }

    fun openTtsInstall() {
        val candidates = listOf(
            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA),
            Intent("com.android.settings.TTS_SETTINGS"),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) try { context.startActivity(intent); return } catch (_: Exception) { }
        ttsStatus = "صفحه نصب داده‌های موتور گفتار در دسترس نیست."
    }

    fun refreshPersianTtsStatus() {
        val engine = ttsEngine
        if (engine == null) {
            ttsReady = false
            ttsStatus = "موتور تبدیل متن به گفتار فعال نیست."
            return
        }
        val result = engine.isLanguageAvailable(Locale("fa", "IR"))
        ttsReady = result >= TextToSpeech.LANG_AVAILABLE
        ttsStatus = if (ttsReady) "صدای فارسی آماده پخش است."
        else "صدای فارسی هنوز روی موتور فعال نصب نیست؛ داده فارسی را از صفحه نصب موتور دریافت کنید."
    }

    fun startListeningNow() {
        val active = recognizer ?: return
        if (!latestOfflineDub || latestProcessing || latestSpeaking) return
        try {
            active.startListening(speechIntent(latestSelected.tag))
        } catch (e: Exception) {
            listening = false
            status = "شروع دوباره میکروفون ناموفق بود؛ تلاش مجدد انجام می‌شود."
            handler.postDelayed({ startListeningNow() }, 1400)
        }
    }

    fun scheduleListening(delay: Long = 700L) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            if (latestOfflineDub && !latestProcessing && !latestSpeaking) {
                if (latestSelected.translateCode == TranslateLanguage.PERSIAN && voskService != null) {
                    voskService?.setPause(false)
                    voskService?.reset()
                } else startListeningNow()
            }
        }, delay)
    }

    DisposableEffect(context) {
        lateinit var engine: TextToSpeech
        engine = TextToSpeech(context) { result ->
            if (result == TextToSpeech.SUCCESS) {
                val languageResult = engine.isLanguageAvailable(Locale("fa", "IR"))
                val ready = languageResult >= TextToSpeech.LANG_AVAILABLE
                ttsReady = ready
                ttsStatus = if (ready) "موتور گفتار فارسی آماده است."
                else "موتور نصب است، اما صدای فارسی موجود نیست؛ بسته صدای فارسی را از نصب داده‌های گفتار دریافت کنید."
            } else {
                ttsReady = false
                ttsStatus = "هیچ موتور تبدیل متن به گفتار فعال نیست؛ یک موتور TTS نصب/فعال کنید."
            }
        }
        ttsEngine = engine
        try {
            engine.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        } catch (_: Exception) { }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { handler.post { isSpeaking = true } }
            override fun onDone(utteranceId: String?) {
                handler.post {
                    isSpeaking = false
                    processing = false
                    if (latestOfflineDub) scheduleListening(650)
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                handler.post {
                    isSpeaking = false
                    processing = false
                    status = "پخش صدای دوبله خطا داشت؛ اتصال حفظ می‌شود و میکروفون دوباره فعال خواهد شد."
                    if (latestOfflineDub) scheduleListening(900)
                }
            }
        })
        onDispose {
            handler.removeCallbacksAndMessages(null)
            recognizer?.cancel()
            recognizer?.destroy()
            recognizer = null
            try { voskService?.cancel(); voskService?.shutdown() } catch (_: Exception) { }
            voskService = null
            try { voskRecognizer?.close() } catch (_: Exception) { }
            voskRecognizer = null
            try { voskModel?.close() } catch (_: Exception) { }
            voskModel = null
            engine.stop()
            engine.shutdown()
            ttsEngine = null
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onOfflineDubChange(true)
        else status = "مجوز میکروفون داده نشد؛ اتصال خاموش نشد اما برای شروع باید مجوز بدهید."
    }

    fun speakPersian(text: String) {
        val engine = ttsEngine
        if (!ttsReady || engine == null) {
            ttsStatus = "صدای فارسی آماده نیست؛ از گزینه نصب صدای فارسی استفاده کنید."
            openTtsInstall()
            processing = false
            if (offlineDub) scheduleListening(1200)
            return
        }
        try {
            // Stop recognition only while the app's own synthesized audio is playing.
            recognizer?.cancel()
            voskService?.setPause(true)
            listening = false
            val languageResult = engine.setLanguage(Locale("fa", "IR"))
            if (languageResult < TextToSpeech.LANG_AVAILABLE) {
                ttsReady = false
                ttsStatus = "موتور فعلی صدای فارسی ندارد. موتور TTS یا داده فارسی را نصب کنید."
                processing = false
                openTtsInstall()
                if (offlineDub) scheduleListening(1200)
                return
            }
            val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "safa-fa-${System.currentTimeMillis()}")
            if (result == TextToSpeech.ERROR) {
                processing = false
                status = "موتور گفتار نتوانست متن فارسی را پخش کند."
                if (offlineDub) scheduleListening(1000)
            }
        } catch (e: Exception) {
            processing = false
            status = "خطا در پخش دوبله: ${e.localizedMessage ?: "نامشخص"}"
            if (offlineDub) scheduleListening(1000)
        }
    }

    fun translateAndSpeak(text: String) {
        if (text.isBlank()) { processing = false; scheduleListening(); return }
        recognizedText = text
        if (selected.translateCode == TranslateLanguage.PERSIAN) {
            translatedText = text
            status = "گفتار فارسی تشخیص داده شد؛ ترجمه لازم نیست."
            speakPersian(text)
            return
        }
        translating = true
        status = "در حال ترجمه ${selected.title} به فارسی…"
        val translator = Translation.getClient(TranslatorOptions.Builder()
            .setSourceLanguage(selected.translateCode)
            .setTargetLanguage(TranslateLanguage.PERSIAN).build())
        translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener {
                translator.translate(text)
                    .addOnSuccessListener { result ->
                        translatedText = result
                        translating = false
                        status = "ترجمه انجام شد؛ صدای فارسی پخش می‌شود."
                        translator.close()
                        speakPersian(result)
                    }
                    .addOnFailureListener { error ->
                        translator.close()
                        translating = false
                        processing = false
                        status = "ترجمه ناموفق بود: ${error.localizedMessage ?: "خطای نامشخص"}"
                        if (offlineDub) scheduleListening(1000)
                    }
            }
            .addOnFailureListener { error ->
                translator.close()
                translating = false
                processing = false
                status = "دانلود مدل ترجمه ناموفق بود؛ اینترنت را بررسی کنید: ${error.localizedMessage ?: ""}"
                if (offlineDub) scheduleListening(1300)
            }
    }

    LaunchedEffect(offlineDub, selected, voskModel) {
        handler.removeCallbacksAndMessages(null)
        listening = false
        processing = false
        isSpeaking = false
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
        try { voskService?.cancel(); voskService?.shutdown() } catch (_: Exception) { }
        voskService = null
        try { voskRecognizer?.close() } catch (_: Exception) { }
        voskRecognizer = null
        if (!offlineDub) {
            status = "دوبله آفلاین خاموش است."
            return@LaunchedEffect
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status = "مجوز میکروفون لازم است؛ دوبله متصل باقی می‌ماند تا مجوز داده شود."
            return@LaunchedEffect
        }
        if (selected.translateCode == TranslateLanguage.PERSIAN && voskModel != null) {
            try {
                val model = voskModel ?: return@LaunchedEffect
                val recognizerFa = Recognizer(model, 16000.0f)
                val service = SpeechService(recognizerFa, 16000.0f)
                voskRecognizer = recognizerFa
                voskService = service
                speechEngineStatus = "موتور مستقل Vosk فارسی فعال است؛ تشخیص کاملاً آفلاین انجام می‌شود."
                service.startListening(object : VoskRecognitionListener {
                    override fun onPartialResult(hypothesis: String?) {
                        val partial = runCatching { JSONObject(hypothesis ?: "{}").optString("partial") }.getOrDefault("")
                        if (partial.isNotBlank()) status = "در حال شنیدن فارسی: $partial"
                    }
                    override fun onResult(hypothesis: String?) {
                        if (latestProcessing || latestSpeaking || !latestOfflineDub) return
                        val phrase = runCatching { JSONObject(hypothesis ?: "{}").optString("text") }.getOrDefault("")
                        if (phrase.isNotBlank()) { processing = true; translateAndSpeak(phrase) }
                    }
                    override fun onFinalResult(hypothesis: String?) {
                        if (latestProcessing || latestSpeaking || !latestOfflineDub) return
                        val phrase = runCatching { JSONObject(hypothesis ?: "{}").optString("text") }.getOrDefault("")
                        if (phrase.isNotBlank()) { processing = true; translateAndSpeak(phrase) }
                    }
                    override fun onError(exception: Exception?) {
                        status = "خطای موتور آفلاین فارسی: ${exception?.localizedMessage ?: "نامشخص"}؛ اتصال حفظ می‌شود."
                    }
                    override fun onTimeout() { if (latestOfflineDub) status = "در انتظار گفتار فارسی…" }
                })
                status = "میکروفون فارسی آماده است؛ تشخیص گفتار بدون اینترنت انجام می‌شود."
                return@LaunchedEffect
            } catch (e: Exception) {
                speechEngineStatus = "راه‌اندازی Vosk فارسی ناموفق بود."
                status = "موتور آفلاین فارسی خطا داد: ${e.localizedMessage ?: "نامشخص"}"
                return@LaunchedEffect
            }
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            speechEngineStatus = "سرویس تشخیص گفتار گوشی نصب یا فعال نیست."
            status = "برای زبان ${selected.title} موتور تشخیص گوشی را نصب کنید؛ برای فارسی مدل مستقل Vosk را دانلود کنید. اتصال دوبله قطع نشده است."
            return@LaunchedEffect
        }
        try {
            val useOnDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            val speech = if (useOnDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                else SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = speech
            speechEngineStatus = if (useOnDevice) "موتور تشخیص گفتار آفلاین دستگاه در دسترس است."
                else "موتور تشخیص گفتار گوشی در دسترس است؛ آفلاین بودن زبان به بسته نصب‌شده بستگی دارد."
            speech.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    listening = true
                    status = "میکروفون فعال است؛ زبان ورودی ${latestSelected.title}."
                }
                override fun onBeginningOfSpeech() { status = "گفتار دریافت شد…" }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { listening = false; status = "در حال پردازش گفتار…" }
                override fun onError(error: Int) {
                    listening = false
                    if (!latestOfflineDub) return
                    status = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "گفتاری تشخیص داده نشد؛ میکروفون دوباره گوش می‌دهد."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "موتور مشغول است؛ اتصال دوباره تلاش می‌کند."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "مجوز میکروفون لازم است."
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "زبان ${latestSelected.title} در موتور فعلی نصب نیست؛ مدل زبان را دانلود کنید. اتصال قطع نشده است."
                        else -> "خطای موقت تشخیص گفتار ($error)؛ تلاش مجدد انجام می‌شود."
                    }
                    if (error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) scheduleListening(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1500 else 900)
                }
                override fun onResults(results: Bundle?) {
                    listening = false
                    if (processing || isSpeaking) return
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (phrase.isBlank()) scheduleListening(500)
                    else { processing = true; translateAndSpeak(phrase) }
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            startListeningNow()
        } catch (e: Exception) {
            speechEngineStatus = "راه‌اندازی موتور تشخیص گفتار ناموفق بود."
            status = "خطای راه‌اندازی میکروفون: ${e.localizedMessage ?: "نامشخص"}. اتصال دوبله خاموش نشده است."
        }
    }

    fun downloadPersianVoskModel() {
        if (voskModel != null || downloadingPersianVosk) return
        downloadingPersianVosk = true
        voskModelStatus = "در حال دانلود مدل فارسی حدود ۵۳ مگابایتی…"
        scope.launch {
            try {
                val modelDir = withContext(Dispatchers.IO) { installPersianVoskModel(context) }
                val loaded = withContext(Dispatchers.IO) { Model(modelDir.absolutePath) }
                voskModel = loaded
                voskModelStatus = "مدل فارسی دانلود و نصب شد؛ برای استفاده، زبان ورودی را فارسی انتخاب کنید."
            } catch (e: Exception) {
                voskModelStatus = "دانلود یا نصب مدل فارسی ناموفق بود: ${e.localizedMessage ?: "خطای نامشخص"}"
            } finally { downloadingPersianVosk = false }
        }
    }

    fun downloadSpeechLanguage() {
        if (Build.VERSION.SDK_INT < 33) {
            status = "در این نسخه اندروید، دانلود مدل تشخیص گفتار از داخل برنامه پشتیبانی نمی‌شود؛ تنظیمات موتور را باز کنید."
            openSpeechSettings()
            return
        }
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            status = "موتور تشخیص گفتار آفلاین روی گوشی موجود نیست؛ ابتدا موتور سازگار را نصب و فعال کنید."
            openSpeechSettings()
            return
        }
        downloadingSpeech = true
        status = "درخواست دانلود مدل آفلاین ${selected.title} ارسال شد…"
        val temporary = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                temporary.triggerModelDownload(speechIntent(selected.tag), context.mainExecutor,
                    object : ModelDownloadListener {
                        override fun onProgress(completedPercent: Int) {
                            status = "دریافت مدل تشخیص ${selected.title}: $completedPercent٪"
                        }
                        override fun onScheduled() {
                            downloadingSpeech = false
                            status = "درخواست دانلود مدل ${selected.title} در صف موتور گوشی قرار گرفت؛ پس از آماده‌شدن قابل استفاده است."
                            temporary.destroy()
                        }
                        override fun onSuccess() {
                            downloadingSpeech = false
                            status = "مدل تشخیص گفتار ${selected.title} دریافت شد."
                            temporary.destroy()
                        }
                        override fun onError(error: Int) {
                            downloadingSpeech = false
                            status = "دانلود مدل گفتار انجام نشد (کد $error). تنظیمات موتور را بررسی کنید."
                            temporary.destroy()
                        }
                    })
            } else {
                temporary.triggerModelDownload(speechIntent(selected.tag))
                downloadingSpeech = false
                status = "درخواست دانلود مدل ${selected.title} به موتور گوشی ارسال شد؛ وضعیت دانلود را در تنظیمات موتور بررسی کنید."
                temporary.destroy()
            }
        } catch (e: Exception) {
            downloadingSpeech = false
            status = "درخواست دانلود مدل ناموفق بود: ${e.localizedMessage ?: "نامشخص"}"
            temporary.destroy()
        }
    }

    fun downloadTranslation(language: SpeechLanguage) {
        if (language.translateCode == TranslateLanguage.PERSIAN) {
            status = "زبان ورودی و خروجی هر دو فارسی هستند؛ مدل ترجمه لازم نیست."
            return
        }
        translating = true
        status = "در حال دانلود مدل ${language.title} به فارسی…"
        val downloader = Translation.getClient(TranslatorOptions.Builder()
            .setSourceLanguage(language.translateCode)
            .setTargetLanguage(TranslateLanguage.PERSIAN).build())
        downloader.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener {
                translating = false
                status = "مدل ${language.title} به فارسی آماده استفاده آفلاین است."
                downloader.close()
            }
            .addOnFailureListener { e ->
                translating = false
                status = "دانلود مدل ${language.title} ناموفق بود: ${e.localizedMessage ?: "خطای نامشخص"}"
                downloader.close()
            }
    }

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("تشخیص گفتار فارسی و دوبله فارسی", color = OfflineGold, fontSize = 16.sp)
        Text("زبان ورودی را انتخاب کنید. خروجی دوبله همیشه فارسی است. هنگام پخش دوبله، فقط شنود میکروفون موقتاً مکث می‌کند؛ اتصال دوبله قطع نمی‌شود و پس از پایان صدا دوباره گوش می‌دهد.", color = OfflineSoft, fontSize = 10.sp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            items(languages) { item ->
                FilterChip(selected = selected == item, onClick = { selected = item },
                    label = { Text(item.title, fontSize = 11.sp) })
            }
        }
        Button(onClick = {
            if (offlineDub) onOfflineDubChange(false)
            else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                onOfflineDubChange(true)
            else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }, modifier = Modifier.fillMaxWidth()) {
            if (offlineDub) Icon(Icons.Default.Stop, null) else Icon(Icons.Default.Mic, null)
            Spacer(Modifier.width(7.dp))
            Text(if (offlineDub) "قطع دوبله آفلاین" else "اتصال دوبله آفلاین")
        }
        Text(speechEngineStatus, color = OfflineSoft, fontSize = 10.sp)
        Text(status, color = OfflineGold, fontSize = 11.sp)
        if (recognizedText.isNotBlank()) Text("متن تشخیص‌داده‌شده: $recognizedText", color = OfflineSoft, fontSize = 11.sp)
        if (translatedText.isNotBlank()) {
            Text("خروجی فارسی: $translatedText", color = OfflineSoft, fontSize = 12.sp)
            OutlinedButton(onClick = { speakPersian(translatedText) }) {
                Icon(Icons.Default.VolumeUp, null); Text("پخش دوباره صدای فارسی")
            }
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("موتور مستقل تشخیص گفتار فارسی (آفلاین)", color = OfflineGold, fontSize = 14.sp)
        Text(voskModelStatus, color = OfflineSoft, fontSize = 10.sp)
        Button(enabled = voskModel == null && !downloadingPersianVosk, onClick = { downloadPersianVoskModel() }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text(if (downloadingPersianVosk) "در حال دانلود مدل فارسی…" else "دانلود موتور تشخیص فارسی (حدود ۵۳ مگابایت)")
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("دانلود مدل تشخیص گفتار (میکروفون) برای زبان‌های دیگر", color = OfflineGold, fontSize = 14.sp)
        Text("در اندروید ۱۳ به بعد، اگر موتور تشخیص آفلاین گوشی این قابلیت را داشته باشد، مدل زبان انتخاب‌شده درخواست دانلود می‌شود. وجود زبان فارسی به موتور و پشتیبانی سازنده گوشی وابسته است.", color = OfflineSoft, fontSize = 10.sp)
        Button(enabled = !downloadingSpeech, onClick = { downloadSpeechLanguage() }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text(if (downloadingSpeech) "در حال دریافت مدل…" else "دانلود مدل تشخیص ${selected.title}")
        }
        OutlinedButton(onClick = { openSpeechSettings() }, modifier = Modifier.fillMaxWidth()) { Text("تنظیمات موتور تشخیص گفتار گوشی") }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("دانلود زبان‌های ترجمه به فارسی", color = OfflineGold, fontSize = 14.sp)
        Text("برای هر زبان ورودی، مدل ترجمه همان زبان به فارسی دانلود می‌شود. مدل مقصد فارسی همراه هر مدل زوجی دریافت می‌شود؛ دانلود جداگانه فارسی لازم نیست.", color = OfflineSoft, fontSize = 10.sp)
        languages.filter { it.translateCode != TranslateLanguage.PERSIAN }.forEach { language ->
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("${language.title} ← فارسی", color = OfflineSoft, modifier = Modifier.weight(1f), fontSize = 11.sp)
                TextButton(enabled = !translating, onClick = { downloadTranslation(language) }) {
                    Icon(Icons.Default.Download, null); Text("دانلود", fontSize = 10.sp)
                }
            }
        }
        HorizontalDivider(color = OfflineGold.copy(alpha = .5f))
        Text("تبدیل متن فارسی به صدای گفتار", color = OfflineGold, fontSize = 14.sp)
        Text(ttsStatus, color = OfflineSoft, fontSize = 10.sp)
        Button(onClick = { openTtsInstall() }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text("نصب یا دانلود صدای فارسی موتور گفتار")
        }
        OutlinedButton(onClick = { refreshPersianTtsStatus() }, modifier = Modifier.fillMaxWidth()) { Text("بررسی مجدد صدای فارسی") }
        OutlinedButton(onClick = { openSpeechSettings() }, modifier = Modifier.fillMaxWidth()) { Text("تنظیمات موتور تبدیل متن به گفتار") }
        Text("نکته: برنامه می‌تواند صفحه نصب صدای فارسی را باز کند و وضعیت پشتیبانی را بررسی کند؛ نصب فایل صدای فارسی را خود موتور TTS گوشی انجام می‌دهد و اندروید اجازه نصب مخفیانه صدای موتور را به برنامه نمی‌دهد.", color = OfflineSoft, fontSize = 10.sp)
    }
}


private fun installPersianVoskModel(context: Context): File {
    val modelName = "vosk-model-small-fa-0.42"
    val destination = File(context.filesDir, modelName)
    if (File(destination, "conf").exists() && File(destination, "am").exists()) return destination
    val archive = File(context.cacheDir, "$modelName.zip")
    val connection = (URL("https://alphacephei.com/vosk/models/$modelName.zip").openConnection() as HttpURLConnection).apply {
        connectTimeout = 30000
        readTimeout = 120000
        setRequestProperty("User-Agent", "SAFA-TV/1.0")
    }
    try {
        connection.inputStream.use { input -> FileOutputStream(archive).use { output -> input.copyTo(output) } }
    } finally { connection.disconnect() }
    val staging = File(context.filesDir, "vosk-fa-staging")
    if (staging.exists()) staging.deleteRecursively()
    staging.mkdirs()
    ZipInputStream(FileInputStream(archive)).use { zip ->
        var entry = zip.nextEntry
        while (entry != null) {
            val out = File(staging, entry.name)
            val base = staging.canonicalPath + File.separator
            require(out.canonicalPath.startsWith(base)) { "مسیر نامعتبر داخل فایل مدل" }
            if (entry.isDirectory) out.mkdirs() else {
                out.parentFile?.mkdirs()
                FileOutputStream(out).use { output -> zip.copyTo(output) }
            }
            zip.closeEntry()
            entry = zip.nextEntry
        }
    }
    val extractedRoot = File(staging, modelName)
    val source = if (File(extractedRoot, "conf").exists()) extractedRoot else staging
    require(File(source, "conf").exists() && File(source, "am").exists()) { "ساختار مدل فارسی معتبر نیست" }
    if (destination.exists()) destination.deleteRecursively()
    if (!source.renameTo(destination)) {
        source.copyRecursively(destination, overwrite = true)
    }
    staging.deleteRecursively()
    archive.delete()
    return destination
}
