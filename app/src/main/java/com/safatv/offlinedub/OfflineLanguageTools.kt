package com.safatv.offlinedub

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.provider.Settings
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
private val OfflineSoft = androidx.compose.ui.graphics.Color(0xFFEAF4FF)

@Composable
fun OfflineLanguageTools(
    offlineDub: Boolean,
    onOfflineDubChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val audioManager = remember { context.getSystemService(AudioManager::class.java) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val languages = remember {
        listOf(
            "انگلیسی" to (TranslateLanguage.ENGLISH to "en-US"),
            "عربی" to (TranslateLanguage.ARABIC to "ar-SA"),
            "ترکی" to (TranslateLanguage.TURKISH to "tr-TR"),
            "روسی" to (TranslateLanguage.RUSSIAN to "ru-RU"),
            "آلمانی" to (TranslateLanguage.GERMAN to "de-DE"),
            "فرانسوی" to (TranslateLanguage.FRENCH to "fr-FR"),
            "اسپانیایی" to (TranslateLanguage.SPANISH to "es-ES"),
            "فارسی (بدون ترجمه)" to (TranslateLanguage.PERSIAN to "fa-IR")
        )
    }
    var selected by remember { mutableStateOf(languages.first()) }
    var recognizedText by remember { mutableStateOf("") }
    var translatedText by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("برای شروع، زبان صدای شبکه را انتخاب کنید.") }
    var translating by remember { mutableStateOf(false) }
    var ttsStatus by remember { mutableStateOf("در حال بررسی موتور گفتار فارسی…") }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    var ttsReady by remember { mutableStateOf(false) }
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }

    fun openTtsInstall() {
        val intents = listOf(
            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA),
            Intent("com.android.settings.TTS_SETTINGS"),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in intents) {
            try { context.startActivity(intent); return } catch (_: Exception) { }
        }
        ttsStatus = "صفحه دانلود صدای فارسی در این دستگاه در دسترس نیست."
    }

    DisposableEffect(context) {
        val engine = TextToSpeech(context) { result ->
            if (result == TextToSpeech.SUCCESS) {
                val current = tts
                val langResult = current?.setLanguage(Locale("fa", "IR")) ?: TextToSpeech.LANG_MISSING_DATA
                ttsReady = langResult >= TextToSpeech.LANG_AVAILABLE
                ttsStatus = if (ttsReady) "صدای فارسی آماده است." else "صدای فارسی روی موتور فعلی نصب نیست؛ دانلود زبان فارسی را بزنید."
                try {
                    current?.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                } catch (_: Exception) { }
            } else {
                ttsReady = false
                ttsStatus = "موتور گفتار دستگاه راه‌اندازی نشد."
            }
        }
        tts = engine
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { }
            override fun onDone(utteranceId: String?) {
                if (recognizer != null) mainHandler.postDelayed({
                    if (recognizer != null) startRecognizerListening(recognizer, selected.second.second)
                }, 450)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (recognizer != null) mainHandler.postDelayed({
                    if (recognizer != null) startRecognizerListening(recognizer, selected.second.second)
                }, 700)
            }
        })
        onDispose {
            mainHandler.removeCallbacksAndMessages(null)
            recognizer?.cancel()
            recognizer?.destroy()
            recognizer = null
            engine.stop()
            engine.shutdown()
            tts = null
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onOfflineDubChange(true)
            status = "مجوز میکروفون داده شد؛ در حال اتصال دوبله آفلاین…"
        } else {
            status = "برای تشخیص گفتار، اجازه دسترسی به میکروفون لازم است."
            onOfflineDubChange(false)
        }
    }

    fun speakPersian(text: String) {
        if (!ttsReady) {
            ttsStatus = "صدای فارسی نصب نیست؛ ابتدا دانلود صدای فارسی را انجام دهید."
            if (recognizer != null) mainHandler.postDelayed({
                if (recognizer != null) startRecognizerListening(recognizer, selected.second.second)
            }, 900)
            openTtsInstall()
            return
        }
        try {
            // Keep playback on the phone's media loudspeaker, not the earpiece.
            audioManager.mode = AudioManager.MODE_NORMAL
            @Suppress("DEPRECATION")
            run { audioManager.isSpeakerphoneOn = true }
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "safa-offline-dub")
        } catch (e: Exception) {
            ttsStatus = "پخش صدای فارسی ناموفق بود: ${e.localizedMessage ?: "خطای صوتی"}"
        }
    }

    fun translateAndSpeak(text: String) {
        if (text.isBlank()) return
        recognizedText = text
        if (selected.second.first == TranslateLanguage.PERSIAN) {
            translatedText = text
            translating = false
            status = "گفتار فارسی شناسایی شد؛ بدون ترجمه پخش می‌شود."
            speakPersian(text)
            return
        }
        translating = true
        status = "در حال ترجمه گفتار به فارسی…"
        val translator: Translator = Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(selected.second.first)
                .setTargetLanguage(TranslateLanguage.PERSIAN)
                .build()
        )
        translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener {
                translator.translate(text)
                    .addOnSuccessListener { result ->
                        translatedText = result
                        translating = false
                        status = "ترجمه انجام شد؛ صدای فارسی در حال پخش است."
                        speakPersian(result)
                        translator.close()
                    }
                    .addOnFailureListener { error ->
                        translating = false
                        status = "خطای ترجمه: ${error.localizedMessage ?: "نامشخص"}"
                        if (offlineDub && recognizer != null) startRecognizerListening(recognizer, selected.second.second)
                        translator.close()
                    }
            }
            .addOnFailureListener { error ->
                translating = false
                status = "دانلود مدل ترجمه فارسی ناموفق: ${error.localizedMessage ?: "اتصال اینترنت را بررسی کنید"}"
                if (offlineDub && recognizer != null) startRecognizerListening(recognizer, selected.second.second)
                translator.close()
            }
    }

    LaunchedEffect(offlineDub, selected) {
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
        if (!offlineDub) {
            status = "دوبله آفلاین قطع است."
            return@LaunchedEffect
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status = "مجوز میکروفون لازم است."
            onOfflineDubChange(false)
            return@LaunchedEffect
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            status = "سرویس تشخیص گفتار روی این دستگاه نصب یا فعال نیست."
            onOfflineDubChange(false)
            return@LaunchedEffect
        }
        try {
            val speech = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = speech
            fun listenAgain(delayMs: Long = 650) {
                if (!offlineDub) return
                mainHandler.postDelayed({
                    if (offlineDub && recognizer === speech) startRecognizerListening(speech, selected.second.second)
                }, delayMs)
            }
            speech.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { status = "میکروفون متصل است؛ در حال شنیدن صدای شبکه…" }
                override fun onBeginningOfSpeech() { status = "گفتار شناسایی شد…" }
                override fun onRmsChanged(rmsdB: Float) { }
                override fun onBufferReceived(buffer: ByteArray?) { }
                override fun onEndOfSpeech() { status = "گفتار دریافت شد؛ در حال پردازش…" }
                override fun onError(error: Int) {
                    status = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "گفتاری دریافت نشد؛ میکروفون دوباره گوش می‌دهد."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "موتور گفتار مشغول است؛ اتصال دوباره تلاش می‌شود."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "مجوز میکروفون لازم است."
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "زبان انتخابی در موتور گفتار گوشی موجود نیست."
                        else -> "ارتباط موتور گفتار موقتاً قطع شد ($error)؛ تلاش مجدد…"
                    }
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) onOfflineDubChange(false)
                    else listenAgain(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1300 else 900)
                }
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) translateAndSpeak(text) else listenAgain()
                }
                override fun onPartialResults(partialResults: Bundle?) { }
                override fun onEvent(eventType: Int, params: Bundle?) { }
            })
            startRecognizerListening(speech, selected.second.second)
        } catch (e: Exception) {
            status = "شروع تشخیص گفتار ناموفق بود: ${e.localizedMessage ?: "خطای موتور گفتار"}"
            onOfflineDubChange(false)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("اتصال دوبله آفلاین", color = OfflineWhite, fontSize = 15.sp)
        Text(
            "میکروفون پس از مکث یا خطای موقت خودکار دوباره متصل می‌شود. برای دوبله، صدای شبکه باید از بلندگوی گوشی شنیده شود؛ برنامه صدای داخلی جریان IPTV را مستقیماً دریافت نمی‌کند.",
            color = OfflineSoft, fontSize = 11.sp
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            items(languages) { item ->
                FilterChip(selected = selected == item, onClick = { selected = item }, label = { Text(item.first, fontSize = 11.sp) })
            }
        }
        Button(
            onClick = {
                if (offlineDub) onOfflineDubChange(false)
                else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) onOfflineDubChange(true)
                else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }, modifier = Modifier.fillMaxWidth()
        ) {
            if (offlineDub) Icon(Icons.Default.Stop, null) else Icon(Icons.Default.Mic, null)
            Spacer(Modifier.width(7.dp))
            Text(if (offlineDub) "قطع دوبله آفلاین" else "اتصال دوبله آفلاین")
        }
        Text(status, color = OfflineSoft, fontSize = 11.sp)
        if (recognizedText.isNotBlank()) Text("متن تشخیص‌داده‌شده: $recognizedText", color = OfflineWhite, fontSize = 12.sp)
        if (translatedText.isNotBlank()) {
            Text("خروجی فارسی: $translatedText", color = OfflineWhite, fontSize = 13.sp)
            OutlinedButton(onClick = { speakPersian(translatedText) }) {
                Icon(Icons.Default.VolumeUp, null)
                Text("پخش دوباره از بلندگوی گوشی")
            }
        }
        HorizontalDivider()
        Text("دانلود زبان فارسی برای ترجمه آفلاین", color = OfflineWhite, fontSize = 14.sp)
        Text("بسته ترجمه فارسی ML Kit با انتخاب زبان ورودی دانلود می‌شود و پس از دانلود بدون اینترنت کار می‌کند.", color = OfflineSoft, fontSize = 10.sp)
        Button(onClick = {
            if (selected.second.first == TranslateLanguage.PERSIAN) {
                status = "زبان ورودی و خروجی هر دو فارسی هستند؛ بسته ترجمه لازم نیست."
            } else {
                translating = true
                status = "در حال دانلود بسته ترجمه ${selected.first} به فارسی…"
                val modelDownloader = Translation.getClient(
                    TranslatorOptions.Builder().setSourceLanguage(selected.second.first).setTargetLanguage(TranslateLanguage.PERSIAN).build()
                )
                modelDownloader.downloadModelIfNeeded(DownloadConditions.Builder().build())
                    .addOnSuccessListener { translating = false; status = "بسته ترجمه ${selected.first} به فارسی دانلود شد."; modelDownloader.close() }
                    .addOnFailureListener { e -> translating = false; status = "دانلود بسته فارسی ناموفق: ${e.localizedMessage ?: "خطای شبکه"}"; modelDownloader.close() }
            }
        }, modifier = Modifier.fillMaxWidth(), enabled = !translating) {
            Icon(Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text("دانلود بسته ترجمه به فارسی")
        }
        HorizontalDivider()
        Text("موتور گفتار و صدای خروجی فارسی", color = OfflineWhite, fontSize = 14.sp)
        Text(ttsStatus, color = OfflineSoft, fontSize = 11.sp)
        Button(onClick = { openTtsInstall() }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text("دانلود / نصب صدای فارسی")
        }
        OutlinedButton(onClick = {
            try { context.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
            catch (_: Exception) { openTtsInstall() }
        }, modifier = Modifier.fillMaxWidth()) { Text("تنظیمات موتور گفتار و زبان‌های خروجی") }
        OutlinedButton(onClick = {
            try { context.startActivity(Intent("android.speech.action.RECOGNIZER_SETTINGS")) }
            catch (_: Exception) {
                try { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) { status = "تنظیمات تشخیص گفتار باز نشد." }
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("تنظیمات موتور تشخیص گفتار / زبان فارسی") }
        if (translating) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("وجود زبان فارسی در تشخیص گفتار و صدای TTS به موتور نصب‌شده روی گوشی وابسته است؛ این برنامه صفحه دانلود زبان موتور دستگاه را باز می‌کند، اما نمی‌تواند زبانی را که سازنده موتور ارائه نکرده ایجاد کند.", color = OfflineSoft, fontSize = 10.sp)
    }
}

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
    } catch (_: Exception) { }
}
