package com.safatv.offlinedub

import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private val Navy = Color(0xFF071A35)
private val Blue = Color(0xFF123D70)
private val Glass = Color(0xB91C4770)
private val Gold = Color(0xFFFFD477)
private val Pale = Color(0xFFEAF4FF)
private val Muted = Color(0xFFB8CBE0)

data class TvChannel(val name: String, val streamUrl: String, val logoUrl: String? = null, val source: String = "")

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.statusBarColor = android.graphics.Color.rgb(7, 26, 53)
        window.navigationBarColor = android.graphics.Color.rgb(7, 26, 53)
        setContent { SafaTheme { SafaTvApp() } }
    }
}

@Composable
private fun SafaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Gold, secondary = Color(0xFF69B8FF),
        background = Navy, surface = Blue, onPrimary = Navy, onBackground = Pale, onSurface = Pale), content = content)
}

@Composable
private fun SafaTvApp() {
    val context = LocalContext.current
    val player = remember {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 60_000, 2_500, 5_000)
            .build()
        ExoPlayer.Builder(context).setLoadControl(loadControl).build()
    }
    DisposableEffect(player) { onDispose { player.release() } }
    val scope = rememberCoroutineScope()
    var channels by remember { mutableStateOf(listOf<TvChannel>()) }
    var sources by remember { mutableStateOf(listOf<String>()) }
    var selected by remember { mutableIntStateOf(-1) }
    var search by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("برای افزودن شبکه، فایل یا پوشه M3U را انتخاب کنید.") }
    var loading by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(false) }
    var full by remember { mutableStateOf(false) }
    var offlineDub by remember { mutableStateOf(false) }
    var onlineDub by remember { mutableStateOf(false) }
    var volume by remember { mutableFloatStateOf(1f) }

    fun addChannels(items: List<TvChannel>, source: String) {
        channels = channels + items.map { it.copy(source = source) }
        if (source !in sources) sources = sources + source
        status = "${items.size} شبکه اضافه شد."
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                loading = true
                try {
                    context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {}
                try {
                    val parsed = withContext(Dispatchers.IO) { M3uParser.fromUri(context, uri) }
                    addChannels(parsed, uri.toString())
                } catch (e: Exception) { status = "خطا در خواندن فایل: ${e.message}" }
                loading = false
            }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                loading = true
                try {
                    context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    val parsed = withContext(Dispatchers.IO) {
                        val root = DocumentFile.fromTreeUri(context, uri)
                        val files = mutableListOf<TvChannel>()
                        fun walk(dir: DocumentFile) {
                            dir.listFiles().forEach { f ->
                                if (f.isDirectory) walk(f)
                                else if (f.name?.substringAfterLast('.', "")?.lowercase() in listOf("m3u", "m3u8")) {
                                    files += M3uParser.fromUri(context, f.uri)
                                }
                            }
                        }
                        root?.let { walk(it) }
                        files
                    }
                    addChannels(parsed, uri.toString())
                } catch (e: Exception) { status = "خطا در خواندن پوشه: ${e.message}" }
                loading = false
            }
        }
    }

    fun importM3uFromUrl() {
        if (url.isBlank()) { status = "نشانی M3U را وارد کنید."; return }
        scope.launch {
            loading = true
            try {
                val result = withContext(Dispatchers.IO) { M3uParser.fromUrl(url.trim()) }
                addChannels(result, url.trim())
            } catch (e: Exception) { status = "بارگذاری ناموفق: ${e.message}" }
            loading = false
        }
    }

    CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl) {
        Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF06152B), Color(0xFF164B7D), Color(0xFF071A35)))).padding(10.dp)) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Glass)
                    .border(1.dp, Gold.copy(alpha=.45f), RoundedCornerShape(18.dp)).padding(horizontal=14.dp, vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Icon(Icons.Default.LiveTv, null, tint=Gold, modifier=Modifier.size(30.dp))
                    Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text("صفا تی‌وی", color=Pale, fontWeight=FontWeight.Black, fontSize=19.sp)
                        Text("پخش زنده • رابط آبی طلایی کریستالی", color=Gold, fontSize=10.sp)
                    }
                    TextButton(onClick={tab=false}) { Text("شبکه‌ها", color=if(!tab) Gold else Pale) }
                    TextButton(onClick={tab=true}) { Text("ابزارها", color=if(tab) Gold else Pale) }
                }
                Spacer(Modifier.height(8.dp))
                if (!tab) {
                    if (full) {
                        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp)).background(Color.Black)) {
                            PlayerSurface(player, Modifier.fillMaxSize())
                            FilledTonalButton(onClick={full=false}, modifier=Modifier.align(Alignment.TopStart).padding(10.dp)) {
                                Icon(Icons.Default.ArrowBack, null); Text("بازگشت به برنامه")
                            }
                        }
                    } else {
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                            Column(Modifier.weight(0.38f).fillMaxHeight().clip(RoundedCornerShape(18.dp))
                                .background(Glass).border(1.dp, Gold.copy(alpha=.4f), RoundedCornerShape(18.dp)).padding(9.dp)) {
                                OutlinedTextField(value=search, onValueChange={search=it}, modifier=Modifier.fillMaxWidth(),
                                    placeholder={Text("جستجوی شبکه", fontSize=11.sp)}, leadingIcon={Icon(Icons.Default.Search,null)},
                                    singleLine=true, colors=fieldColors())
                                Spacer(Modifier.height(5.dp))
                                Row(verticalAlignment=Alignment.CenterVertically) {
                                    Text("شبکه‌ها (${channels.size})", color=Gold, fontWeight=FontWeight.Bold, modifier=Modifier.weight(1f))
                                    IconButton(onClick={ if (sources.isNotEmpty()) {
                                        val last=sources.last(); channels=channels.filterNot{it.source==last}; sources=sources.dropLast(1)
                                        if (selected>=channels.size) selected=-1
                                        status="آخرین فهرست حذف شد."
                                    } else status="فهرستی برای حذف وجود ندارد." }) { Icon(Icons.Default.Delete, "حذف آخرین فهرست", tint=Gold) }
                                }
                                LazyColumn(Modifier.weight(1f), verticalArrangement=Arrangement.spacedBy(5.dp)) {
                                    val filtered=channels.withIndex().filter { it.value.name.contains(search, true) }
                                    itemsIndexed(filtered) { _, entry ->
                                        val i=entry.index; val c=entry.value
                                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                            .background(if(i==selected) Color(0xAA926D28) else Color(0x663B78A8))
                                            .clickable {
                                                selected=i
                                                try { player.setMediaItem(MediaItem.fromUri(c.streamUrl)); player.prepare(); player.playWhenReady=true }
                                                catch (_: Exception) { status="نشانی این شبکه معتبر نیست." }
                                            }.padding(7.dp), verticalAlignment=Alignment.CenterVertically) {
                                            Box(Modifier.size(38.dp).clip(CircleShape).background(Color(0xFF0A2B50)), contentAlignment=Alignment.Center) {
                                                Icon(Icons.Default.Tv, null, tint=Gold, modifier=Modifier.size(25.dp))
                                            }
                                            Spacer(Modifier.width(8.dp))
                                            Text(c.name, color=Pale, fontSize=12.sp, maxLines=2)
                                        }
                                    }
                                }
                                Text(status, color=Muted, fontSize=9.sp, maxLines=2)
                                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                    OutlinedButton(onClick={filePicker.launch(arrayOf("*/*"))}, modifier=Modifier.weight(1f), contentPadding=PaddingValues(3.dp)) { Text("افزودن فایل", fontSize=10.sp) }
                                    OutlinedButton(onClick={folderPicker.launch(null)}, modifier=Modifier.weight(1f), contentPadding=PaddingValues(3.dp)) { Text("افزودن پوشه", fontSize=10.sp) }
                                }
                                OutlinedTextField(value=url, onValueChange={url=it}, modifier=Modifier.fillMaxWidth(),
                                    placeholder={Text("آدرس M3U / M3U8", fontSize=10.sp)}, singleLine=true,
                                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri), colors=fieldColors())
                                Button(onClick={importM3uFromUrl()}, enabled=!loading, modifier=Modifier.fillMaxWidth()) {
                                    Text(if(loading) "در حال دریافت…" else "افزودن از اینترنت")
                                }
                            }
                            Column(Modifier.weight(0.62f).fillMaxHeight(), verticalArrangement=Arrangement.spacedBy(7.dp)) {
                                Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(18.dp))
                                    .border(1.dp, Gold.copy(alpha=.5f), RoundedCornerShape(18.dp)).background(Color.Black)) {
                                    PlayerSurface(player, Modifier.fillMaxSize())
                                    Text(channels.getOrNull(selected)?.name ?: "پنجره پخش", Modifier.align(Alignment.TopStart).padding(10.dp),
                                        color=Gold, fontWeight=FontWeight.Bold)
                                    IconButton(onClick={full=true}, modifier=Modifier.align(Alignment.TopEnd).padding(5.dp)) {
                                        Icon(Icons.Default.Fullscreen, "بزرگ‌نمایی", tint=Gold)
                                    }
                                }
                                Row(verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                                    Text("صدا", color=Gold, fontSize=11.sp)
                                    Slider(value=volume, onValueChange={volume=it; player.volume=it}, modifier=Modifier.weight(1f))
                                    Text("${(volume*100).toInt()}٪", color=Pale, fontSize=10.sp)
                                    OutlinedButton(onClick={tab=true}) { Icon(Icons.Default.Settings,null); Text("ابزارها") }
                                }
                            }
                        }
                    }
                } else {
                    ToolsPanel(onlineDub, offlineDub, {onlineDub=it}, {offlineDub=it})
                }
            }
        }
    }
}

@Composable private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor=Gold, unfocusedBorderColor=Color(0x8879A9D0),
    focusedTextColor=Pale, unfocusedTextColor=Pale, focusedLeadingIconColor=Gold, unfocusedLeadingIconColor=Muted
)

@Composable private fun PlayerSurface(player: ExoPlayer, modifier: Modifier) {
    AndroidView(modifier=modifier, factory={ ctx -> PlayerView(ctx).apply {
        this.player=player; useController=true; setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
    } }, update={it.player=player})
}

@Composable private fun ToolsPanel(online: Boolean, offline: Boolean, onOnline:(Boolean)->Unit, onOffline:(Boolean)->Unit) {
    Column(Modifier.fillMaxSize().clip(RoundedCornerShape(20.dp)).background(Glass)
        .border(1.dp, Gold.copy(alpha=.45f), RoundedCornerShape(20.dp)).padding(18.dp)) {
        Text("ابزارها و تنظیمات دوبله", color=Gold, fontSize=20.sp, fontWeight=FontWeight.Bold)
        Text("مدیریت زبان، گفتار، ترجمه و صدای دوبله", color=Muted, fontSize=12.sp)
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("اتصال دوبله زنده آفلاین", color=Pale, modifier=Modifier.weight(1f))
            Switch(checked=offline, onCheckedChange=onOffline)
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("سرویس دوبله آنلاین", color=Pale, modifier=Modifier.weight(1f))
            Switch(checked=online, onCheckedChange=onOnline)
        }
        Text("تنظیم میزان صدای شبکه و دوبله در پنجره پخش قرار دارد.", color=Gold, fontSize=12.sp)
        Spacer(Modifier.height(12.dp))
        Text("وضعیت موتورهای هوش مصنوعی", color=Pale, fontWeight=FontWeight.Bold)
        Text("در این بسته موتور ASR، ترجمه و TTS و فایل مدل‌ها وجود ندارد. برای دوبله واقعی باید مدل‌های دارای مجوز و موتور سازگار به پروژه اضافه و روی دستگاه آزمایش شوند؛ کلید دوبله در این نسخه به‌تنهایی پردازش صوت انجام نمی‌دهد.", color=Muted, fontSize=12.sp)
        Spacer(Modifier.height(8.dp))
        Text("دانلود زبان‌ها پس از افزودن کاتالوگ معتبر مدل و نشانی فایل‌ها قابل پیاده‌سازی است؛ از نمایش دانلود ساختگی خودداری شده است.", color=Gold, fontSize=11.sp)
    }
}

private object M3uParser {
    fun fromUrl(address:String):List<TvChannel> {
        require(address.startsWith("http://") || address.startsWith("https://")) { "آدرس باید http یا https باشد." }
        val c=URL(address).openConnection() as HttpURLConnection
        c.connectTimeout=20000; c.readTimeout=30000; c.setRequestProperty("User-Agent","SAFA-TV/1.0")
        return try { parse(c.inputStream.bufferedReader().use { it.readLines() }, address) } finally { c.disconnect() }
    }
    fun fromUri(context:android.content.Context, uri:Uri):List<TvChannel> =
        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { parse(it.readLines(), uri.toString()) }
            ?: throw IllegalStateException("فایل قابل خواندن نیست")
    private fun parse(lines:List<String>, source:String):List<TvChannel> {
        val out= mutableListOf<TvChannel>(); var name="شبکه"; var logo:String?=null
        lines.forEach { raw ->
            val line=raw.trim()
            when {
                line.startsWith("#EXTINF",true) -> {
                    name=line.substringAfterLast(',').trim().ifBlank{"شبکه"}
                    logo=Regex("""tvg-logo="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                }
                line.isNotBlank() && !line.startsWith("#") -> {
                    val stream=if(line.startsWith("http://")||line.startsWith("https://")) line else Uri.parse(source).let { base ->
                        try { URL(URL(source), line).toString() } catch (_:Exception) { line }
                    }
                    out += TvChannel(name, stream, logo, source); name="شبکه"; logo=null
                }
            }
        }
        return out
    }
}
