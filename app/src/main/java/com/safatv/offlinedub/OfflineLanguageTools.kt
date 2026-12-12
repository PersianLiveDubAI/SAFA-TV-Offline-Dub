package com.safatv.offlinedub

import android.speech.tts.TextToSpeech
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.nl.translate.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import java.util.Locale

/** Real on-device ML Kit translation model download + Android TTS test. */
@Composable
fun OfflineLanguageTools() {
    val context = LocalContext.current
    val manager = remember { RemoteModelManager.getInstance() }
    val langs = remember { listOf(
        "انگلیسی" to TranslateLanguage.ENGLISH,
        "عربی" to TranslateLanguage.ARABIC,
        "ترکی" to TranslateLanguage.TURKISH,
        "روسی" to TranslateLanguage.RUSSIAN,
        "آلمانی" to TranslateLanguage.GERMAN,
        "فرانسوی" to TranslateLanguage.FRENCH,
        "عبری" to TranslateLanguage.HEBREW,
        "چینی" to TranslateLanguage.CHINESE,
        "ژاپنی" to TranslateLanguage.JAPANESE,
        "اسپانیایی" to TranslateLanguage.SPANISH,
        "هلندی" to TranslateLanguage.DUTCH
    ) }
    var selected by remember { mutableStateOf(TranslateLanguage.ENGLISH) }
    var sourceText by remember { mutableStateOf("Hello, welcome to SAFA TV") }
    var translatedText by remember { mutableStateOf("") }
    var modelStatus by remember { mutableStateOf("وضعیت مدل زبان بررسی نشده است.") }
    var busy by remember { mutableStateOf(false) }
    var ttsStatus by remember { mutableStateOf("در حال بررسی موتور گفتار دستگاه…") }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    var translator by remember { mutableStateOf<Translator?>(null) }

    DisposableEffect(context) {
        val engine = TextToSpeech(context) { result ->
            ttsStatus = if (result == TextToSpeech.SUCCESS) {
                val current = tts
                val languageResult = current?.setLanguage(Locale("fa")) ?: TextToSpeech.LANG_MISSING_DATA
                if (languageResult >= TextToSpeech.LANG_AVAILABLE) "موتور گفتار دستگاه آماده است؛ صدای فارسی باید روی گوشی نصب باشد."
                else "موتور TTS موجود است، اما صدای فارسی روی گوشی نصب نیست."
            } else "موتور گفتار دستگاه راه‌اندازی نشد."
        }
        tts = engine
        onDispose {
            translator?.close()
            engine.stop()
            engine.shutdown()
            translator = null
            tts = null
        }
    }

    fun checkModel(language: String) {
        val model = TranslateRemoteModel.Builder(language).build()
        manager.isModelDownloaded(model)
            .addOnSuccessListener { downloaded -> modelStatus = if (downloaded) "مدل ترجمه نصب است و برای ترجمه آفلاین آماده است." else "مدل این زبان هنوز دانلود نشده است." }
            .addOnFailureListener { modelStatus = "بررسی مدل ناموفق بود: ${it.localizedMessage}" }
    }

    LaunchedEffect(selected) { checkModel(selected) }

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("دانلود مدل‌های ترجمه آفلاین", color = Gold, fontSize = 15.sp)
        Text("مدل ترجمه به‌صورت رسمی از سرویس ML Kit دانلود و روی دستگاه اجرا می‌شود. پس از دانلود، خود ترجمه بدون اینترنت انجام می‌شود.", color = Pale, fontSize = 11.sp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            items(langs) { (label, code) ->
                FilterChip(selected = selected == code, onClick = { selected = code }, label = { Text(label, fontSize = 11.sp) })
            }
        }
        Text(modelStatus, color = Muted, fontSize = 11.sp)
        Button(enabled = !busy, onClick = {
            busy = true
            modelStatus = "در حال دانلود مدل زبان…"
            val model = TranslateRemoteModel.Builder(selected).build()
            manager.download(model, DownloadConditions.Builder().build())
                .addOnSuccessListener { busy = false; modelStatus = "دانلود مدل کامل شد؛ ترجمه این زبان آفلاین است." }
                .addOnFailureListener { busy = false; modelStatus = "دانلود ناموفق بود: ${it.localizedMessage}" }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Download, null); Spacer(Modifier.width(6.dp)); Text(if (busy) "در حال دانلود…" else "دانلود مدل زبان")
        }
        Divider(color = Gold.copy(alpha = .5f))
        Text("آزمایش ترجمه آفلاین به فارسی", color = Gold, fontSize = 14.sp)
        OutlinedTextField(value = sourceText, onValueChange = { sourceText = it }, modifier = Modifier.fillMaxWidth(), label = { Text("متن ورودی") })
        Button(enabled = !busy && sourceText.isNotBlank(), onClick = {
            busy = true
            modelStatus = "در حال آماده‌سازی ترجمه…"
            val options = TranslatorOptions.Builder().setSourceLanguage(selected).setTargetLanguage(TranslateLanguage.PERSIAN).build()
            val localTranslator = Translation.getClient(options)
            translator?.close()
            translator = localTranslator
            localTranslator.downloadModelIfNeeded(DownloadConditions.Builder().build())
                .addOnSuccessListener {
                    localTranslator.translate(sourceText)
                        .addOnSuccessListener { translatedText = it; busy = false; modelStatus = "ترجمه با موتور روی‌دستگاه انجام شد." }
                        .addOnFailureListener { busy = false; modelStatus = "خطای ترجمه: ${it.localizedMessage}" }
                }
                .addOnFailureListener { busy = false; modelStatus = "مدل ترجمه در دسترس نیست: ${it.localizedMessage}" }
        }, modifier = Modifier.fillMaxWidth()) { Text("ترجمه به فارسی") }
        if (translatedText.isNotBlank()) {
            Text(translatedText, color = Pale, fontSize = 13.sp)
            OutlinedButton(onClick = {
                val result = tts?.setLanguage(Locale("fa")) ?: TextToSpeech.ERROR
                if (result >= TextToSpeech.LANG_AVAILABLE) tts?.speak(translatedText, TextToSpeech.QUEUE_FLUSH, null, "safa-dub-preview")
                else ttsStatus = "صدای فارسی نصب نیست؛ از تنظیمات تبدیل متن به گفتار اندروید آن را دریافت کنید."
            }) { Icon(Icons.Default.VolumeUp, null); Text("پخش صدای فارسی") }
        }
        Text(ttsStatus, color = Muted, fontSize = 11.sp)
        Text("این قسمت مدل ترجمه آفلاین زبان انتخاب‌شده را دانلود می‌کند. توجه: این دانلودها مدل تشخیص گفتار شبکه نیستند. اتصال صدای ExoPlayer به ASR، دوبله زنده و میکس صدای دوبله هنوز در این نسخه پیاده‌سازی نشده‌اند.", color = Gold, fontSize = 11.sp)
    }
}
