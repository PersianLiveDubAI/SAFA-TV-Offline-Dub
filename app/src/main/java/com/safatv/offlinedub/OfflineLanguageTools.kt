package com.safatv.offlinedub

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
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

    val languages = remember {
        listOf(
            "انگلیسی" to (TranslateLanguage.ENGLISH to "en-US"),
            "عربی" to (TranslateLanguage.ARABIC to "ar-SA"),
            "ترکی" to (TranslateLanguage.TURKISH to "tr-TR"),
            "روسی" to (TranslateLanguage.RUSSIAN to "ru-RU"),
            "آلمانی" to (TranslateLanguage.GERMAN to "de-DE"),
            "فرانسوی" to (TranslateLanguage.FRENCH to "fr-FR"),
            "اسپانیایی" to (TranslateLanguage.SPANISH to "es-ES")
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

    DisposableEffect(context) {
        val engine = TextToSpeech(context) { result ->
            if (result == TextToSpeech.SUCCESS) {
                val languageResult = tts?.setLanguage(Locale("fa", "IR"))
                    ?: TextToSpeech.LANG_MISSING_DATA
                ttsReady = languageResult >= TextToSpeech.LANG_AVAILABLE
                ttsStatus = if (ttsReady) {
                    "موتور گفتار فارسی آماده است."
                } else {
                    "صدای فارسی نصب نیست؛ دکمه دانلود صدای فارسی را بزنید."
                }
            } else {
                ttsReady = false
                ttsStatus = "موتور گفتار دستگاه راه‌اندازی نشد."
            }
        }
        tts = engine
        onDispose {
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

    fun translateAndSpeak(text: String) {
        if (text.isBlank()) return
        translating = true
        recognizedText = text
        status = "در حال ترجمه گفتار به فارسی…"
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(selected.second.first)
            .setTargetLanguage(TranslateLanguage.PERSIAN)
            .build()
        val translator: Translator = Translation.getClient(options)
        translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener {
                translator.translate(text)
                    .addOnSuccessListener { result ->
                        translatedText = result
                        translating = false
                        status = "ترجمه انجام شد."
                        if (ttsReady) {
                            tts?.speak(result, TextToSpeech.QUEUE_FLUSH, null, "safa-offline-dub")
                        } else {
                            ttsStatus = "برای پخش، ابتدا صدای فارسی را نصب کنید."
                        }
                        translator.close()
                    }
                    .addOnFailureListener { error ->
                        translating = false
                        status = "خطای ترجمه: ${error.localizedMessage ?: "نامشخص"}"
                        translator.close()
                    }
            }
            .addOnFailureListener { error ->
                translating = false
                status = "دانلود مدل ترجمه ناموفق: ${error.localizedMessage ?: "اتصال اینترنت را بررسی کنید"}"
                translator.close()
            }
    }

    LaunchedEffect(offlineDub, selected) {
        recognizer?.destroy()
        recognizer = null

        if (offlineDub) {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                status = "سرویس تشخیص گفتار روی این دستگاه نصب یا فعال نیست."
                onOfflineDubChange(false)
                return@LaunchedEffect
            }

            val speech = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = speech
            speech.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    status = "در حال شنیدن صدای محیط؛ صدای تلویزیون باید از بلندگوی گوشی پخش شود."
                }
                override fun onBeginningOfSpeech() { status = "گفتار شناسایی شد…" }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { status = "گفتار دریافت شد؛ در حال پردازش…" }
                override fun onError(error: Int) {
                    status = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "گفتاری تشخیص داده نشد؛ دوباره اتصال را فعال کنید."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "مجوز میکروفون لازم است."
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "زبان انتخابی در موتور تشخیص گفتار پشتیبانی نمی‌شود."
                        else -> "خطای تشخیص گفتار ($error). دوباره اتصال را فعال کنید."
                    }
                    onOfflineDubChange(false)
                }
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) translateAndSpeak(text)
                    if (offlineDub) {
                        try {
                            val retry = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, selected.second.second)
                                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                            }
                            speech.startListening(retry)
                        } catch (_: Exception) {
                            status = "برای ادامه، دوبله آفلاین را دوباره متصل کنید."
                            onOfflineDubChange(false)
                        }
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, selected.second.second)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
            try {
                speech.startListening(intent)
            } catch (error: Exception) {
                status = "شروع تشخیص گفتار ناموفق بود: ${error.localizedMessage}"
                onOfflineDubChange(false)
            }
        } else {
            status = "دوبله آفلاین قطع است."
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("اتصال دوبله آفلاین", color = OfflineWhite, fontSize = 15.sp)
        Text(
            "تشخیص گفتار از میکروفون انجام می‌شود؛ برای شنیدن شبکه، صدای تلویزیون باید از بلندگوی دستگاه پخش شود. این نسخه صدای داخلی پلیر را مستقیماً ضبط نمی‌کند.",
            color = OfflineSoft, fontSize = 11.sp
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            items(languages) { item ->
                FilterChip(
                    selected = selected == item,
                    onClick = { selected = item },
                    label = { Text(item.first, fontSize = 11.sp) }
                )
            }
        }
        Button(
            onClick = {
                if (offlineDub) {
                    onOfflineDubChange(false)
                } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    onOfflineDubChange(true)
                } else {
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            if (offlineDub) Icon(Icons.Default.Stop, null) else Icon(Icons.Default.Mic, null)
            Spacer(Modifier.width(7.dp))
            Text(if (offlineDub) "قطع دوبله آفلاین" else "اتصال دوبله آفلاین")
        }
        Text(status, color = OfflineSoft, fontSize = 11.sp)
        if (recognizedText.isNotBlank()) {
            Text("متن تشخیص‌داده‌شده: $recognizedText", color = OfflineWhite, fontSize = 12.sp)
        }
        if (translatedText.isNotBlank()) {
            Text("ترجمه فارسی: $translatedText", color = OfflineWhite, fontSize = 13.sp)
            OutlinedButton(
                onClick = {
                    if (ttsReady) tts?.speak(translatedText, TextToSpeech.QUEUE_FLUSH, null, "safa-preview")
                    else ttsStatus = "ابتدا صدای فارسی را نصب کنید."
                }
            ) {
                Icon(Icons.Default.VolumeUp, null)
                Text("پخش دوباره ترجمه")
            }
        }
        HorizontalDivider()
        Text("موتور گفتار فارسی", color = OfflineWhite, fontSize = 14.sp)
        Text(ttsStatus, color = OfflineSoft, fontSize = 11.sp)
        Button(
            onClick = {
                try {
                    context.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                } catch (_: Exception) {
                    try {
                        context.startActivity(Intent(Settings.ACTION_SETTINGS))
                    } catch (_: Exception) {
                        ttsStatus = "تنظیمات نصب صدای گفتار در این دستگاه در دسترس نیست."
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Download, null)
            Spacer(Modifier.width(6.dp))
            Text("دانلود / نصب صدای فارسی")
        }
        OutlinedButton(
            onClick = {
                try {
                    context.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
                } catch (_: Exception) {
                    try {
                        context.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                    } catch (_: Exception) {
                        ttsStatus = "تنظیمات موتور گفتار باز نشد."
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("تنظیمات موتور گفتار اندروید")
        }
        if (translating) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        Text(
            "مدل ترجمه پس از دانلود از ML Kit به‌صورت آفلاین قابل استفاده است. تشخیص گفتار آفلاین به پشتیبانی سرویس گفتار نصب‌شده روی گوشی وابسته است.",
            color = OfflineSoft, fontSize = 10.sp
        )
    }
}
