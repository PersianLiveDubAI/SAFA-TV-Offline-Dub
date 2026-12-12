
package com.safatv.offlinedub

import android.speech.tts.TextToSpeech
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.nl.translate.TranslateRemoteModel

import java.util.Locale

private val OfflineGold = androidx.compose.ui.graphics.Color(0xFFFFD477)
private val OfflinePale = androidx.compose.ui.graphics.Color(0xFFEAF4FF)
private val OfflineMuted = androidx.compose.ui.graphics.Color(0xFFB8CBE0)

@Composable
fun OfflineLanguageTools() {

    val context = LocalContext.current

    val manager = remember {
        RemoteModelManager.getInstance()
    }

    val langs = remember {
        listOf(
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
        )
    }

    var selected by remember {
        mutableStateOf(TranslateLanguage.ENGLISH)
    }

    var sourceText by remember {
        mutableStateOf("Hello, welcome to SAFA TV")
    }

    var translatedText by remember {
        mutableStateOf("")
    }

    var modelStatus by remember {
        mutableStateOf("وضعیت مدل زبان بررسی نشده است.")
    }

    var busy by remember {
        mutableStateOf(false)
    }

    var ttsStatus by remember {
        mutableStateOf("در حال بررسی موتور گفتار دستگاه…")
    }

    var tts by remember {
        mutableStateOf<TextToSpeech?>(null)
    }

    var translator by remember {
        mutableStateOf<Translator?>(null)
    }

    DisposableEffect(context) {

        val engine = TextToSpeech(context) { result ->

            ttsStatus =
                if (result == TextToSpeech.SUCCESS) {

                    val languageResult =
                        tts?.setLanguage(Locale("fa"))
                            ?: TextToSpeech.LANG_MISSING_DATA

                    if (languageResult >= TextToSpeech.LANG_AVAILABLE) {
                        "موتور گفتار آماده است."
                    } else {
                        "صدای فارسی روی گوشی نصب نیست."
                    }

                } else {
                    "موتور گفتار دستگاه راه‌اندازی نشد."
                }
        }

        tts = engine

        onDispose {
            translator?.close()
            translator = null

            engine.stop()
            engine.shutdown()

            tts = null
        }
    }

    fun checkModel(language: String) {

        val model =
            TranslateRemoteModel.Builder(language).build()

        manager.isModelDownloaded(model)
            .addOnSuccessListener { downloaded ->

                modelStatus =
                    if (downloaded) {
                        "مدل ترجمه نصب است و برای ترجمه آفلاین آماده است."
                    } else {
                        "مدل این زبان هنوز دانلود نشده است."
                    }
            }
            .addOnFailureListener {

                modelStatus =
                    "بررسی مدل ناموفق بود: ${it.localizedMessage}"
            }
    }

    LaunchedEffect(selected) {
        checkModel(selected)
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {

        Text(
            "دانلود مدل‌های ترجمه آفلاین",
            color = OfflineGold,
            fontSize = 15.sp
        )

        Text(
            "مدل ترجمه به‌صورت رسمی از سرویس ML Kit دانلود می‌شود. پس از دانلود، ترجمه بدون اینترنت انجام می‌شود.",
            color = OfflinePale,
            fontSize = 11.sp
        )

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {

            items(langs) { (label, code) ->

                FilterChip(
                    selected = selected == code,
                    onClick = {
                        selected = code
                    },
                    label = {
                        Text(label, fontSize = 11.sp)
                    }
                )
            }
        }

        Text(
            modelStatus,
            color = OfflineMuted,
            fontSize = 11.sp
        )

        Button(
            enabled = !busy,
            onClick = {

                busy = true
                modelStatus = "در حال دانلود مدل زبان…"

                val model =
                    TranslateRemoteModel.Builder(selected).build()

                manager.download(
                    model,
                    DownloadConditions.Builder().build()
                )
                    .addOnSuccessListener {
                        busy = false
                        modelStatus =
                            "دانلود مدل کامل شد؛ ترجمه این زبان آفلاین است."
                    }
                    .addOnFailureListener {
                        busy = false
                        modelStatus =
                            "دانلود ناموفق بود: ${it.localizedMessage}"
                    }
            },
            modifier = Modifier.fillMaxWidth()
        ) {

            Icon(Icons.Default.Download, null)
            Spacer(Modifier.width(6.dp))

            Text(
                if (busy) "در حال دانلود…" else "دانلود مدل زبان"
            )
        }

        HorizontalDivider(
            color = OfflineGold.copy(alpha = 0.5f)
        )

        Text(
            "آزمایش ترجمه آفلاین به فارسی",
            color = OfflineGold,
            fontSize = 14.sp
        )

        OutlinedTextField(
            value = sourceText,
            onValueChange = {
                sourceText = it
            },
            modifier = Modifier.fillMaxWidth(),
            label = {
                Text("متن ورودی")
            }
        )

        Button(
            enabled = !busy && sourceText.isNotBlank(),
            onClick = {

                busy = true
                modelStatus = "در حال آماده‌سازی ترجمه…"

                val options =
                    TranslatorOptions.Builder()
                        .setSourceLanguage(selected)
                        .setTargetLanguage(TranslateLanguage.PERSIAN)
                        .build()

                val localTranslator =
                    Translation.getClient(options)

                translator?.close()
                translator = localTranslator

                localTranslator.downloadModelIfNeeded(
                    DownloadConditions.Builder().build()
                )
                    .addOnSuccessListener {

                        localTranslator.translate(sourceText)
                            .addOnSuccessListener { result ->

                                translatedText = result
                                busy = false

                                modelStatus =
                                    "ترجمه با موتور روی دستگاه انجام شد."
                            }
                            .addOnFailureListener {

                                busy = false
                                modelStatus =
                                    "خطای ترجمه: ${it.localizedMessage}"
                            }
                    }
                    .addOnFailureListener {

                        busy = false
                        modelStatus =
                            "مدل ترجمه در دسترس نیست: ${it.localizedMessage}"
                    }
            },
            modifier = Modifier.fillMaxWidth()
        ) {

            Text("ترجمه به فارسی")
        }

        if (translatedText.isNotBlank()) {

            Text(
                translatedText,
                color = OfflinePale,
                fontSize = 13.sp
            )

            OutlinedButton(
                onClick = {

                    val result =
                        tts?.setLanguage(Locale("fa"))
                            ?: TextToSpeech.ERROR

                    if (result >= TextToSpeech.LANG_AVAILABLE) {

                        tts?.speak(
                            translatedText,
                            TextToSpeech.QUEUE_FLUSH,
                            null,
                            "safa-dub-preview"
                        )

                    } else {

                        ttsStatus =
                            "صدای فارسی نصب نیست؛ آن را از تنظیمات گفتار اندروید دریافت کنید."
                    }
                }
            ) {

                Icon(Icons.Default.VolumeUp, null)
                Text("پخش صدای فارسی")
            }
        }

        Text(
            ttsStatus,
            color = OfflineMuted,
            fontSize = 11.sp
        )

        Text(
            "این قسمت مدل ترجمه آفلاین را دانلود می‌کند. دوبله زنده کامل هنوز نیازمند اتصال موتور تشخیص گفتار به صدای پخش، ترجمه و میکس صدا است.",
            color = OfflineGold,
            fontSize = 11.sp
        )
    }
}
