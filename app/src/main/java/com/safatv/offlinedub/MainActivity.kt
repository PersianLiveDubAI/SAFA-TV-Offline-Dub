package com.safatv.offlinedub

import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private val Background = Color(0xFF07182D)
private val SurfaceGlass = Color(0xB8224263)
private val Orange = Color(0xFFD5A84C)
private val Gold = Color(0xFFFFD978)
private val Muted = Color(0xFFB7C9DA)
private val CrystalBlue = Color(0xFF163B5D)

data class TvChannel(val name: String, val streamUrl: String, val logoUrl: String? = null)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(7, 24, 45)
        window.navigationBarColor = android.graphics.Color.rgb(7, 24, 45)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        setContent {
            SafaTheme {
                SafaTvApp(
                    setLandscape = { enabled ->
                        requestedOrientation = if (enabled) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    }
                )
            }
        }
    }
}

@Composable
private fun SafaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Orange, secondary = Gold, background = Background,
            surface = SurfaceGlass, onPrimary = Background,
            onBackground = Color.White, onSurface = Color.White
        ),
        content = content
    )
}

@Composable
private fun SafaTvApp(setLandscape: (Boolean) -> Unit) {
    val context = LocalContext.current
    val player = remember { ExoPlayer.Builder(context).build() }
    DisposableEffect(Unit) { onDispose { player.release() } }

    var activeTab by remember { mutableStateOf("tv") }
    var playlistUrl by remember { mutableStateOf("") }
    var channels by remember { mutableStateOf(emptyList<TvChannel>()) }
    var channelSearch by remember { mutableStateOf("") }
    var selectedIndex by remember { mutableIntStateOf(-1) }
    var status by remember { mutableStateOf("برای شروع، نشانی فهرست M3U را وارد کنید.") }
    var loading by remember { mutableStateOf(false) }
    var fullScreen by remember { mutableStateOf(false) }
    var onlineDub by remember { mutableStateOf(false) }
    var offlineDub by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
    Box(
        Modifier.fillMaxSize().background(
            Brush.linearGradient(listOf(Color(0xFF0A2948), Color(0xFF102F50), Color(0xFF07182D), Color(0xFF25496A)))
        )
    ) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            TopBar(activeTab, onTv = { activeTab = "tv" }, onTools = { activeTab = "tools" })
            Spacer(Modifier.height(12.dp))

            if (activeTab == "tv") {
                if (fullScreen) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        VideoSurface(player, Modifier.fillMaxSize())
                        Row(Modifier.align(Alignment.TopStart).padding(12.dp)) {
                            GlassButton("بازگشت", Icons.Default.Close) {
                                fullScreen = false
                                setLandscape(true)
                            }
                        }
                        Text(
                            channels.getOrNull(selectedIndex)?.name ?: "صفا تی‌وی",
                            Modifier.align(Alignment.TopEnd).padding(16.dp),
                            color = Gold, fontWeight = FontWeight.Bold
                        )
                    }
                } else {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ChannelList(
                            channels = channels,
                            selectedIndex = selectedIndex,
                            search = channelSearch,
                            onSearch = { channelSearch = it },
                            modifier = Modifier.weight(0.30f),
                            onSelect = { index ->
                                val channel = channels.getOrNull(index) ?: return@ChannelList
                                selectedIndex = index
                                runCatching {
                                    player.stop()
                                    player.clearMediaItems()
                                    player.setMediaItem(MediaItem.fromUri(channel.streamUrl))
                                    player.prepare()
                                    player.playWhenReady = true
                                }.onFailure { error ->
                                    status = "پخش این شبکه ممکن نشد: ${error.message ?: "نشانی یا قالب پخش نامعتبر است"}"
                                }
                            }
                        )
                        Column(Modifier.weight(0.70f)) {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                VideoSurface(player, Modifier.fillMaxSize())
                                Text(
                                    channels.getOrNull(selectedIndex)?.name ?: "پخش‌کننده صفا",
                                    Modifier.align(Alignment.TopStart).padding(12.dp),
                                    color = Gold, fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(Modifier.height(9.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                DubToggle("دوبله آنلاین", onlineDub, Modifier.weight(1f)) { onlineDub = it }
                                DubToggle("دوبله آفلاین", offlineDub, Modifier.weight(1f)) { offlineDub = it }
                                GlassButton("تمام‌صفحه", Icons.Default.Fullscreen) {
                                    fullScreen = true
                                    setLandscape(true)
                                }
                            }
                        }
                    }
                    }
                    Spacer(Modifier.height(10.dp))
                    PlaylistBox(
                        url = playlistUrl,
                        onUrlChange = { playlistUrl = it },
                        loading = loading,
                        status = status,
                        onLoad = {
                            if (playlistUrl.isBlank()) {
                                status = "ابتدا نشانی فهرست پخش را وارد کنید."
                            } else {
                                loading = true
                                status = "در حال دریافت فهرست شبکه‌ها…"
                                scope.launch {
                                    try {
                                        val result = withContext(Dispatchers.IO) { M3uParser.load(playlistUrl) }
                                        channels = result
                                        selectedIndex = -1
                                        status = if (result.isEmpty()) "شبکه‌ای در فهرست پیدا نشد." else "${result.size} شبکه با موفقیت اضافه شد."
                                    } catch (e: Exception) {
                                        status = "دریافت فهرست ناموفق بود: ${e.message ?: "خطای نامشخص"}"
                                    } finally {
                                        loading = false
                                    }
                                }
                            }
                        }
                    )
                }
            } else {
                ToolsPage(
                    onlineDub = onlineDub,
                    offlineDub = offlineDub,
                    onOnlineChange = { onlineDub = it },
                    onOfflineChange = { offlineDub = it }
                )
            }
        }
    }
    }
}

@Composable
private fun TopBar(tab: String, onTv: () -> Unit, onTools: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
            .background(Brush.horizontalGradient(listOf(Color(0xDD17466D), Color(0xAA0B2744), Color(0xCC315879))))
            .border(1.dp, Color(0x99E8C56C), RoundedCornerShape(22.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(Brush.linearGradient(listOf(Gold, Orange))), Alignment.Center) {
            Icon(Icons.Default.LiveTv, null, tint = Background)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("صفا تی‌وی", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Black)
            Text("تلویزیون هوشمند با دوبله فارسی", color = Gold, fontSize = 10.sp)
        }
        TextButton(onClick = onTv) { Text("شبکه‌ها", color = if (tab == "tv") Gold else Muted) }
        TextButton(onClick = onTools) { Text("ابزارها", color = if (tab == "tools") Gold else Muted) }
    }
}

@Composable
private fun ChannelList(
    channels: List<TvChannel>,
    selectedIndex: Int,
    search: String,
    onSearch: (String) -> Unit,
    modifier: Modifier,
    onSelect: (Int) -> Unit
) {
    Column(
        modifier.clip(RoundedCornerShape(20.dp))
            .background(SurfaceGlass)
            .border(1.dp, Color(0x55FF9A43), RoundedCornerShape(20.dp))
            .padding(9.dp)
    ) {
        Text("فهرست شبکه‌ها", color = Gold, fontWeight = FontWeight.Bold)
        Text("${channels.size} شبکه", color = Muted, fontSize = 11.sp)
        Spacer(Modifier.height(5.dp))
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            OutlinedTextField(
                value = search, onValueChange = onSearch,
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                placeholder = { Text("جستجوی شبکه", fontSize = 11.sp) },
                leadingIcon = { Icon(Icons.Default.Search, null, tint = Gold) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Gold, unfocusedBorderColor = Color(0x667EA6C8),
                    focusedTextColor = Color.White, unfocusedTextColor = Color.White
                )
            )
        }
        Spacer(Modifier.height(8.dp))
        val visibleChannels = channels.withIndex().filter { it.value.name.contains(search, ignoreCase = true) }
        if (channels.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("پس از افزودن فهرست M3U، شبکه‌ها اینجا نمایش داده می‌شوند.", color = Muted, fontSize = 11.sp)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(visibleChannels) { _, indexed ->
                    val index = indexed.index
                    val channel = indexed.value
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(if (index == selectedIndex) Color(0x66FF8A24) else Color(0x66365A78))
                            .clickable { onSelect(index) }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(42.dp).clip(CircleShape).background(Color(0xFF54331F)), Alignment.Center) {
                            Icon(Icons.Default.Tv, null, tint = Gold, modifier = Modifier.size(25.dp))
                        }
                        Spacer(Modifier.width(7.dp))
                        Text(channel.name, color = Color.White, fontSize = 11.sp, maxLines = 2)
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoSurface(player: ExoPlayer, modifier: Modifier) {
    AndroidView(
        modifier = modifier.clip(RoundedCornerShape(19.dp))
            .border(1.dp, Color(0x88FF9A43), RoundedCornerShape(19.dp)),
        factory = { ctx ->
            PlayerView(ctx).apply {
                this.player = player
                useController = true
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            }
        },
        update = { it.player = player }
    )
}

@Composable
private fun PlaylistBox(
    url: String, onUrlChange: (String) -> Unit,
    loading: Boolean, status: String, onLoad: () -> Unit
) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(SurfaceGlass).border(1.dp, Color(0x55FF9A43), RoundedCornerShape(18.dp))
            .padding(11.dp)
    ) {
        Text("افزودن فهرست شبکه‌ها", color = Gold, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = url, onValueChange = onUrlChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text("نشانی اینترنتی فهرست M3U یا M3U8", fontSize = 11.sp) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Orange, unfocusedBorderColor = Color(0x668C7060),
                    focusedTextColor = Color.White, unfocusedTextColor = Color.White
                )
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = onLoad, enabled = !loading, colors = ButtonDefaults.buttonColors(containerColor = Orange)) {
                if (loading) CircularProgressIndicator(Modifier.size(18.dp), color = Background, strokeWidth = 2.dp)
                else Text("بارگذاری", color = Background)
            }
        }
        Text(status, color = Muted, fontSize = 10.sp)
    }
}

@Composable
private fun DubToggle(label: String, enabled: Boolean, modifier: Modifier, onChange: (Boolean) -> Unit) {
    OutlinedButton(
        onClick = { onChange(!enabled) }, modifier = modifier.height(42.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (enabled) Gold else Color.White),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (enabled) Orange else Color(0x667B6A62))
    ) {
        Icon(if (enabled) Icons.Default.VolumeUp else Icons.Default.VolumeOff, null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, fontSize = 10.sp, maxLines = 1)
    }
}

@Composable
private fun GlassButton(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Gold),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x88FF9A43))
    ) {
        Icon(icon, null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, fontSize = 10.sp)
    }
}

@Composable
private fun ToolsPage(
    onlineDub: Boolean, offlineDub: Boolean,
    onOnlineChange: (Boolean) -> Unit, onOfflineChange: (Boolean) -> Unit
) {
    var selectedTool by remember { mutableStateOf("offline") }
    Column(Modifier.fillMaxSize().clip(RoundedCornerShape(22.dp)).background(SurfaceGlass).padding(14.dp)) {
        Text("مرکز ابزارهای هوش مصنوعی", color = Gold, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Text("مدیریت موتورهای گفتار، ترجمه و دوبله", color = Muted, fontSize = 11.sp)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToolCard("ترجمه آفلاین", Icons.Default.Translate, Modifier.weight(1f)) { selectedTool = "translate" }
            ToolCard("موتور گفتار", Icons.Default.RecordVoiceOver, Modifier.weight(1f)) { selectedTool = "speech" }
            ToolCard("دوبله آفلاین", Icons.Default.Headphones, Modifier.weight(1f)) { selectedTool = "offline" }
        }
        Spacer(Modifier.height(14.dp))
        when (selectedTool) {
            "translate" -> ModelDownloads(title = "مدل‌های ترجمه آفلاین", subtitle = "مدل ترجمه زبان انتخاب‌شده به فارسی")
            "speech" -> ModelDownloads(title = "مدل‌های تشخیص گفتار", subtitle = "مدل تشخیص صدای زبان شبکه")
            else -> {
                Text("تنظیم دوبله", color = Color.White, fontWeight = FontWeight.Bold)
                SettingRow("دوبله آنلاین", onlineDub, onOnlineChange)
                SettingRow("دوبله آفلاین", offlineDub, onOfflineChange)
                Spacer(Modifier.height(8.dp))
                ModelDownloads(title = "بسته‌های لازم دوبله آفلاین", subtitle = "برای هر زبان، مدل گفتار + ترجمه + صدای فارسی لازم است.")
            }
        }
    }
}

@Composable
private fun ToolCard(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(15.dp)).background(Color(0x88365A78))
            .border(1.dp, Color(0x66FF9A43), RoundedCornerShape(15.dp))
            .clickable { onClick() }.padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, null, tint = Gold, modifier = Modifier.size(25.dp))
        Spacer(Modifier.height(5.dp))
        Text(title, color = Color.White, fontSize = 10.sp)
    }
}

@Composable
private fun SettingRow(label: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = Color.White, fontSize = 13.sp)
        Switch(checked = checked, onCheckedChange = onChecked)
    }
}

private data class LanguagePack(val code: String, val language: String, val native: String)

private val languages = listOf(
    LanguagePack("en", "انگلیسی", "English"),
    LanguagePack("ar", "عربی", "العربية"),
    LanguagePack("tr", "ترکی", "Türkçe"),
    LanguagePack("fr", "فرانسوی", "Français"),
    LanguagePack("de", "آلمانی", "Deutsch"),
    LanguagePack("es", "اسپانیایی", "Español"),
    LanguagePack("ru", "روسی", "Русский"),
    LanguagePack("it", "ایتالیایی", "Italiano"),
    LanguagePack("zh", "چینی", "中文"),
    LanguagePack("ja", "ژاپنی", "日本語"),
    LanguagePack("he", "عبری", "עברית")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelDownloads(title: String, subtitle: String) {
    var languageCode by remember { mutableStateOf("en") }
    Column(Modifier.fillMaxWidth()) {
        Text(title, color = Color.White, fontWeight = FontWeight.Bold)
        Text(subtitle, color = Muted, fontSize = 10.sp)
        Spacer(Modifier.height(8.dp))
        Text("زبان مبدأ را انتخاب کنید", color = Gold, fontSize = 12.sp)
        var expanded by remember { mutableStateOf(false) }
        ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
            OutlinedTextField(
                value = languages.first { it.code == languageCode }.let { "${it.language} — ${it.native}" },
                onValueChange = {}, readOnly = true, modifier = Modifier.menuAnchor().fillMaxWidth(),
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Orange, unfocusedBorderColor = Color(0x668C7060))
            )
            ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                languages.forEach { language ->
                    DropdownMenuItem(
                        text = { Text("${language.language} — ${language.native}") },
                        onClick = { languageCode = language.code; expanded = false }
                    )
                }
            }
        }
        Spacer(Modifier.height(9.dp))
        listOf(
            "مدل تشخیص گفتار ${languages.first { it.code == languageCode }.language}",
            "مدل ترجمه ${languages.first { it.code == languageCode }.language} به فارسی",
            "مدل صدای فارسی مردانه",
            "مدل صدای فارسی زنانه"
        ).forEach { item ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.CloudDownload, null, tint = Gold, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
                Text(item, Modifier.weight(1f), color = Color.White, fontSize = 11.sp)
                Text("مدل هنوز متصل نیست", color = Muted, fontSize = 9.sp)
            }
        }
        Text(
            "دانلود واقعی و دوبله خودکار تا اتصال مدل‌های معتبر گفتار، ترجمه و صدای فارسی فعال نمی‌شود. این نسخه عمداً دانلود ساختگی نمایش نمی‌دهد.",
            color = Gold, fontSize = 10.sp
        )
    }
}

private object M3uParser {
    fun load(address: String): List<TvChannel> {
        require(address.startsWith("https://") || address.startsWith("http://")) {
            "نشانی باید با http:// یا https:// شروع شود."
        }
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        connection.setRequestProperty("User-Agent", "SAFA-TV/0.1")
        return try {
            connection.connect()
            require(connection.responseCode in 200..299) { "سرور پاسخ ${connection.responseCode} داد." }
            val lines = connection.inputStream.bufferedReader(Charsets.UTF_8).readLines()
            val result = mutableListOf<TvChannel>()
            var name = "شبکه"
            var logo: String? = null
            for (line in lines) {
                when {
                    line.startsWith("#EXTINF", ignoreCase = true) -> {
                        name = line.substringAfterLast(",").trim().ifBlank { "شبکه" }
                        logo = Regex("""tvg-logo="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                    }
                    line.isNotBlank() && !line.startsWith("#") -> {
                        result += TvChannel(name, line.trim(), logo)
                        name = "شبکه"
                        logo = null
                    }
                }
            }
            result
        } finally {
            connection.disconnect()
        }
    }
}
