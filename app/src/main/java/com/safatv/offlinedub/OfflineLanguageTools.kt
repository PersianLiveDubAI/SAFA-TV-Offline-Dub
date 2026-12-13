package com.safatv.offlinedub

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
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
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.Locale

private val OfflineWhite = androidx.compose.ui.graphics.Color.White
private val OfflineSoft = androidx.compose.ui.graphics.Color(0xFFD8F8FA)

private data class SpeechLanguage(val title: String, val translateCode: String, val tag: String)

@Composable
fun OfflineLanguageTools(offlineDub: Boolean, onOfflineDubChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val audioManager = remember { context.getSystemService(AudioManager::class.java) }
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
    var ttsStatus by remember { mutableStateOf("در حال بررسی صدای فارسی…") }
    var translating by remember { mutableStateOf(false) }
    var ttsReady by remember { mutableStateOf(false) }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    var isSpeaking by remember { mutableStateOf(false) }
    var processing by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    val latestOfflineDub by rememberUpdatedState(offlineDub)
    val latestSelected by rememberUpdatedState(selected)

    fun openSpeechSettings() {
        val candidates = listOf(
            Intent("android.settings.VOICE_INPUT_SETTINGS"),
            Intent("com.google.android.voicesettings"),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            try { context.startActivity(intent); return } catch (_: Exception) { }
        }
        status = "تنظیمات موتور گفتار در این گوشی باز نشد."
    }

    fun openTtsInstall() {
        val candidates = listOf(
            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA),
            Intent("com.android.settings.TTS_SETTINGS"),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            try { context.startActivity(intent); return } catch (_: Exception) { }
        }
        ttsStatus = "صفحه نصب صدای فارسی در گوشی در دسترس نیست."
    }

    DisposableEffect(context) {
        val engine = TextToSpeech(context) { result ->
            if (result == TextToSpeech.SUCCESS) {
                val languageResult = engineLanguageStatus(tts, Locale("fa", "IR"))
                ttsReady = languageResult >= TextToSpeech.LANG_AVAILABLE
                ttsStatus = if (ttsReady) "صدای فارسی آماده پخش است." else
                    "صدای فارسی روی موتور فعلی نصب نیست؛ از بخش نصب داده‌های گفتار گوشی اقدام کنید."
            } else {
                ttsReady = false
                ttsStatus = "موتور تبدیل متن به گفتار راه‌اندازی نشد."
            }
        }
        tts = engine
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
                    if (latestOfflineDub) scheduleListen()
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                handler.post {
                    isSpeaking = false
                    processing = false
                    status = "پخش صدای دوبله با خطا روبه‌رو شد."
                    if (latestOfflineDub) scheduleListen()
                }
            }
            fun scheduleListen() {
                handler.postDelayed({
                    if (latestOfflineDub && !processing && !isSpeaking) startRecognizerListening(recognizer, latestSelected.tag)
                }, 500)
            }
        })
        onDispose {
            handler.removeCallbacksAndMessages(null)
            recognizer?.cancel()
            recognizer?.destroy()
            recognizer = null
            engine.stop()
            engine.shutdown()
            tts = null
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onOfflineDubChange(true)
        else {
            status = "برای تشخیص صدای شبکه، مجوز میکروفون لازم است."
            onOfflineDubChange(false)
        }
    }

    fun speak(text: String) {
        if (!ttsReady || tts == null) {
            ttsStatus = "صدای فارسی نصب یا پشتیبانی نشده است."
            openTtsInstall()
            processing = false
            return
        }
        try {
            audioManager.mode = AudioManager.MODE_NORMAL
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = true
            val result = tts?.setLanguage(Locale("fa", "IR")) ?: TextToSpeech.ERROR
            if (result < TextToSpeech.LANG_AVAILABLE) {
                ttsReady = false
                ttsStatus = "موتور گفتار فعلی صدای فارسی ندارد."
                processing = false
                openTtsInstall()
                return
            }
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "safa-dub-${System.currentTimeMillis()}")
        } catch (e: Exception) {
            processing = false
            status = "خطا در پخش دوبله: ${e.localizedMessage ?: "نامشخص"}"
        }
    }

    fun translateAndSpeak(text: String) {
        if (text.isBlank()) {
            processing = false
            return
        }
        recognizedText = text
        if (selected.translateCode == TranslateLanguage.PERSIAN) {
            translatedText = text
            status = "صدای فارسی تشخیص داده شد؛ ترجمه لازم نیست."
            speak(text)
            return
        }
        translating = true
        status = "در حال ترجمه به فارسی…"
        val translator: Translator = Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(selected.translateCode)
                .setTargetLanguage(TranslateLanguage.PERSIAN)
                .build()
        )
        translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener {
                translator.translate(text)
                    .addOnSuccessListener { result ->
                        translatedText = result
                        translating = false
                        status = "ترجمه انجام شد؛ صدای فارسی پخش می‌شود."
                        translator.close()
                        speak(result)
                    }
                    .addOnFailureListener { error ->
                        translator.close()
                        translating = false
                        processing = false
                        status = "ترجمه انجام نشد: ${error.localizedMessage ?: "خطای نامشخص"}"
                        if (offlineDub) handler.postDelayed({ startRecognizerListening(recognizer, selected.tag) }, 900)
                    }
            }
            .addOnFailureListener { error ->
                translator.close()
                translating = false
                processing = false
                status = "دانلود مدل ترجمه ناموفق بود؛ ابتدا اینترنت را بررسی کنید: ${error.localizedMessage ?: ""}"
                if (offlineDub) handler.postDelayed({ startRecognizerListening(recognizer, selected.tag) }, 1200)
            }
    }

    LaunchedEffect(offlineDub, selected) {
        handler.removeCallbacksAndMessages(null)
        listening = false
        processing = false
        isSpeaking = false
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
        if (!offlineDub) {
            status = "دوبله آفلاین خاموش است."
            return@LaunchedEffect
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status = "مجوز میکروفون داده نشده است."
            onOfflineDubChange(false)
            return@LaunchedEffect
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            status = "هیچ سرویس تشخیص گفتاری روی گوشی فعال نیست."
            onOfflineDubChange(false)
            return@LaunchedEffect
        }
        try {
            val speech = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = speech
            speech.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    listening = true
                    status = "میکروفون فعال است؛ صدای شبکه را می‌شنوم."
                }
                override fun onBeginningOfSpeech() { status = "گفتار دریافت شد…" }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { listening = false; status = "در حال پردازش گفتار…" }
                override fun onError(error: Int) {
                    listening = false
                    if (!offlineDub) return
                    status = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "صدایی تشخیص داده نشد؛ دوباره گوش می‌دهم."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "موتور گفتار مشغول است؛ اتصال دوباره انجام می‌شود."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "مجوز میکروفون لازم است."
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "این زبان در موتور تشخیص گفتار گوشی نصب نیست."
                        else -> "خطای موقت تشخیص گفتار ($error)؛ تلاش دوباره…"
                    }
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) onOfflineDubChange(false)
                    else if (!processing && !isSpeaking) handler.postDelayed({
                        if (offlineDub && !processing && !isSpeaking) startRecognizerListening(speech, selected.tag)
                    }, if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1400 else 800)
                }
                override fun onResults(results: Bundle?) {
                    listening = false
                    if (processing || isSpeaking) return
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (phrase.isBlank()) {
                        handler.postDelayed({ if (offlineDub && !processing && !isSpeaking) startRecognizerListening(speech, selected.tag) }, 500)
                    } else {
                        processing = true
                        translateAndSpeak(phrase)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            startRecognizerListening(speech, selected.tag)
        } catch (e: Exception) {
            status = "راه‌اندازی تشخیص گفتار ناموفق بود: ${e.localizedMessage ?: "نامشخص"}"
            onOfflineDubChange(false)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("اتصال دوبله آفلاین", color = OfflineWhite, fontSize = 15.sp)
        Text("زبان ورودی، زبان صدای شبکه است. خروجی ترجمه همیشه فارسی است. هنگام پخش صدای دوبله، میکروفون موقتاً متوقف می‌شود تا صدای خودش را دوباره تشخیص ندهد.",
            color = OfflineSoft, fontSize = 10.sp)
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
        Text(status, color = OfflineSoft, fontSize = 11.sp)
        if (recognizedText.isNotBlank()) Text("متن تشخیص‌داده‌شده: $recognizedText", color = OfflineWhite, fontSize = 11.sp)
        if (translatedText.isNotBlank()) {
            Text("خروجی فارسی: $translatedText", color = OfflineWhite, fontSize = 12.sp)
            OutlinedButton(onClick = { speak(translatedText) }) {
                Icon(Icons.Default.VolumeUp, null); Text("پخش دوباره صدای فارسی")
            }
        }
        HorizontalDivider()
        Text("دانلود مدل ترجمه به فارسی", color = OfflineWhite, fontSize = 14.sp)
        Text("مدل ترجمه برای زبان انتخابی به فارسی دریافت می‌شود. برای هر زبان ورودی، مدل جداگانه لازم است.",
            color = OfflineSoft, fontSize = 10.sp)
        Button(enabled = !translating, onClick = {
            if (selected.translateCode == TranslateLanguage.PERSIAN) {
                status = "زبان ورودی فارسی است؛ برای آن ترجمه‌ای به فارسی انجام نمی‌شود."
            } else {
                translating = true
                status = "در حال دریافت مدل ${selected.title} به فارسی…"
                val downloader = Translation.getClient(TranslatorOptions.Builder()
                    .setSourceLanguage(selected.translateCode)
                    .setTargetLanguage(TranslateLanguage.PERSIAN).build())
                downloader.downloadModelIfNeeded(DownloadConditions.Builder().build())
                    .addOnSuccessListener { translating = false; status = "مدل ترجمه ${selected.title} به فارسی آماده شد."; downloader.close() }
                    .addOnFailureListener { e -> translating = false; status = "دریافت مدل ناموفق بود: ${e.localizedMessage ?: ""}"; downloader.close() }
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text("دریافت مدل ترجمه فارسی")
        }
        HorizontalDivider()
        Text("دانلود زبان فارسی موتور گفتار", color = OfflineWhite, fontSize = 14.sp)
        Text(ttsStatus, color = OfflineSoft, fontSize = 10.sp)
        Button(onClick = { openTtsInstall() }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text("بازکردن دانلود صدای فارسی")
        }
        OutlinedButton(onClick = { openSpeechSettings() }, modifier = Modifier.fillMaxWidth()) {
            Text("تنظیمات موتور تشخیص گفتار و زبان‌ها")
        }
        Text("توجه: اندروید اجازه نمی‌دهد برنامه بسته تشخیص گفتار فارسی را از ML Kit دانلود کند؛ ML Kit فقط ترجمه متن را انجام می‌دهد. فهرست زبان‌های قابل دانلود تشخیص گفتار و صدای فارسی را موتور Google یا موتور نصب‌شده روی گوشی تعیین می‌کند.",
            color = OfflineSoft, fontSize = 10.sp)
    }
}

private fun engineLanguageStatus(engine: TextToSpeech?, locale: Locale): Int =
    engine?.isLanguageAvailable(locale) ?: TextToSpeech.LANG_MISSING_DATA

private fun startRecognizerListening(recognizer: SpeechRecognizer?, languageTag: String) {
    if (recognizer == null) return
    try {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        recognizer.startListening(intent)
    } catch (_: Exception) {}
}
