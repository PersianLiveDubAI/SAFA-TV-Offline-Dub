package com.safatv.offlinedub

import android.app.Activity
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import coil.compose.AsyncImage
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Size
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private fun countryFlag(code: String): String = code.uppercase(java.util.Locale.ROOT).map { Character.toChars(0x1F1E6 + (it - 'A')).concatToString() }.joinToString("")

// Crystal-violet velvet with metallic gold typography and highlights.
private val Navy = Color(0xFF062B38)
private val Blue = Color(0xFF087487)
private val Glass = Color(0xCC0B7182)
private val Gold = Color(0xFFFFD978)
private val Pale = Color(0xFFF0FCFF)
private val Muted = Color(0xFFB9DCE2)
private val Crystal = Color(0xFF5BE4E8)
private val DeepViolet = Color(0xFF063744)

private data class SavedPlaylist(val name: String, val address: String)
private data class MovieItem(val title: String, val uri: String, val category: String)
private data class LicensedVodItem(
    val title: String,
    val year: Int,
    val category: String,
    val streamUrl: String,
    val posterUrl: String? = null,
    val sourceUrl: String,
    val rightsApproved: Boolean = false
)

private fun readLicensedVod(context: android.content.Context): List<LicensedVodItem> {
    val raw = context.getSharedPreferences("safa_licensed_vod", android.content.Context.MODE_PRIVATE)
        .getString("items", "[]") ?: "[]"
    return runCatching {
        val a = JSONArray(raw)
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val stream = o.optString("streamUrl")
            if (stream.isBlank()) null else LicensedVodItem(
                o.optString("title", "فیلم"), o.optInt("year"), o.optString("category", "فیلم خارجی"),
                stream, o.optString("posterUrl").takeIf { it.isNotBlank() }, o.optString("sourceUrl"),
                o.optBoolean("rightsApproved", false)
            )
        }
    }.getOrDefault(emptyList())
}

private fun writeLicensedVod(context: android.content.Context, items: List<LicensedVodItem>) {
    val a = JSONArray()
    items.forEach { m -> a.put(JSONObject().put("title", m.title).put("year", m.year)
        .put("category", m.category).put("streamUrl", m.streamUrl).put("posterUrl", m.posterUrl ?: "")
        .put("sourceUrl", m.sourceUrl).put("rightsApproved", m.rightsApproved)) }
    context.getSharedPreferences("safa_licensed_vod", android.content.Context.MODE_PRIVATE)
        .edit().putString("items", a.toString()).apply()
}

private fun fetchLicensedVodFeed(feedUrl: String): List<LicensedVodItem> {
    require(feedUrl.startsWith("https://", true)) { "فهرست محتوای دارای مجوز باید از HTTPS دریافت شود." }
    val root = archiveJson(feedUrl)
    val array = root.optJSONArray("movies") ?: throw IllegalStateException("فیلد movies در JSON پیدا نشد")
    return (0 until array.length()).mapNotNull { i ->
        val o = array.optJSONObject(i) ?: return@mapNotNull null
        if (!o.optString("rights").equals("licensed", true)) return@mapNotNull null
        val stream = o.optString("streamUrl")
        val parsed = runCatching { Uri.parse(stream) }.getOrNull() ?: return@mapNotNull null
        val ext = parsed.lastPathSegment?.substringAfterLast('.', "")?.lowercase(java.util.Locale.ROOT)
        if (parsed.scheme != "https" || ext !in setOf("mp4", "m3u8")) return@mapNotNull null
        LicensedVodItem(
            o.optString("title", "فیلم بدون عنوان"), o.optInt("year"),
            o.optString("category", "فیلم خارجی"), stream,
            o.optString("poster").takeIf { it.startsWith("https://", true) }, feedUrl, false
        )
    }.distinctBy { it.streamUrl }
}

private data class LiveMovieChannel(
    val name: String,
    val streamUrl: String,
    val logoUrl: String? = null,
    val source: String = "",
    val rightsApproved: Boolean = false
)

private const val DEFAULT_MOVIES_M3U = "https://iptv-org.github.io/iptv/categories/movies.m3u"

private fun readLiveMovieChannels(context: android.content.Context): List<LiveMovieChannel> {
    val raw = context.getSharedPreferences("safa_live_movies", android.content.Context.MODE_PRIVATE)
        .getString("channels", "[]") ?: "[]"
    return runCatching {
        val a = JSONArray(raw)
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val url = o.optString("url")
            if (url.isBlank()) null else LiveMovieChannel(
                o.optString("name", "شبکه فیلم"), url,
                o.optString("logo").takeIf { it.isNotBlank() },
                o.optString("source"), o.optBoolean("rightsApproved", false)
            )
        }
    }.getOrDefault(emptyList())
}

private fun writeLiveMovieChannels(context: android.content.Context, items: List<LiveMovieChannel>) {
    val a = JSONArray()
    items.forEach { c -> a.put(JSONObject()
        .put("name", c.name).put("url", c.streamUrl).put("logo", c.logoUrl ?: "")
        .put("source", c.source).put("rightsApproved", c.rightsApproved)) }
    context.getSharedPreferences("safa_live_movies", android.content.Context.MODE_PRIVATE)
        .edit().putString("channels", a.toString()).apply()
}

private fun checkLiveStream(url: String): String {
    require(url.startsWith("https://", true) || url.startsWith("http://", true)) { "نشانی استریم معتبر نیست" }
    val c = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000; readTimeout = 8000; instanceFollowRedirects = true
        requestMethod = "GET"; setRequestProperty("Range", "bytes=0-0")
        setRequestProperty("User-Agent", "SAFA-TV/1.0")
    }
    return try {
        val code = c.responseCode
        if (code in 200..299) "پاسخ سرور برقرار است (HTTP $code)" else "سرور پاسخ HTTP $code داد"
    } finally { c.disconnect() }
}

// Internet Archive: only items explicitly marked public domain or CC0.
private fun archiveJson(url: String): JSONObject {
    val c = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 12000; readTimeout = 18000
        setRequestProperty("Accept", "application/json")
    }
    try {
        if (c.responseCode !in 200..299) throw IllegalStateException("Archive HTTP ${c.responseCode}")
        return c.inputStream.bufferedReader().use { JSONObject(it.readText()) }
    } finally { c.disconnect() }
}
private fun archiveAllowed(license: String): Boolean {
    val l = license.lowercase(java.util.Locale.US).trim().trimEnd('/')
    return l == "http://creativecommons.org/publicdomain/zero/1.0" || l == "https://creativecommons.org/publicdomain/zero/1.0" || l == "http://creativecommons.org/publicdomain/mark/1.0" || l == "https://creativecommons.org/publicdomain/mark/1.0"
}
private fun archiveCatalog(selectedYear: Int?): List<Pair<String, String>> {
    // Only list entries explicitly tagged Public Domain Mark or CC0; years are
    // metadata filters, not proof of copyright status.
    val yearFilter = selectedYear?.let { "year:$it" } ?: "year:[1998 TO 2026]"
    val query = "mediatype:movies AND $yearFilter AND (licenseurl:*publicdomain* OR licenseurl:*zero/1.0*)"
    val q = java.net.URLEncoder.encode(query, "UTF-8")
    val docs = archiveJson("https://archive.org/advancedsearch.php?q=$q&fl[]=identifier&fl[]=title&fl[]=licenseurl&fl[]=year&fl[]=format&sort[]=year%20desc&rows=5000&output=json").getJSONObject("response").getJSONArray("docs")
    return (0 until docs.length()).mapNotNull { i ->
        val d = docs.optJSONObject(i) ?: return@mapNotNull null
        val id = d.optString("identifier")
        val license = d.optString("licenseurl")
        val formats = d.optJSONArray("format")
        val hasMpeg4 = formats != null && (0 until formats.length()).any { formats.optString(it).equals("MPEG4", true) }
        if (!id.matches(Regex("[A-Za-z0-9_.-]+")) || !archiveAllowed(license) || !hasMpeg4) null
        else d.optString("title", id) to id
    }
}
private fun archiveVideo(id: String): String {
    val data = archiveJson("https://archive.org/metadata/$id")
    val meta = data.getJSONObject("metadata")
    require(archiveAllowed(meta.optString("licenseurl"))) { "مجوز عمومی تأیید نشد" }
    val files = data.getJSONArray("files")
    val names = (0 until files.length()).mapNotNull { i ->
        val f = files.optJSONObject(i) ?: return@mapNotNull null
        val name = f.optString("name")
        if (name.endsWith(".mp4", true) && f.optString("private") != "true") name else null
    }
    val name = names.firstOrNull() ?: throw IllegalStateException("فایل MP4 عمومی موجود نیست")
    val path = name.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
    return "https://archive.org/download/$id/$path"
}

private fun readSavedMovies(context: android.content.Context): List<MovieItem> {
    val raw = context.getSharedPreferences("safa_movies", android.content.Context.MODE_PRIVATE).getString("items", null) ?: return emptyList()
    return runCatching {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val uri = o.optString("uri")
            if (uri.isBlank()) null else MovieItem(o.optString("title", "فیلم"), uri, o.optString("category", "فیلم خارجی"))
        }
    }.getOrDefault(emptyList())
}

private fun writeSavedMovies(context: android.content.Context, items: List<MovieItem>) {
    val array = JSONArray()
    items.forEach { item -> array.put(JSONObject().put("title", item.title).put("uri", item.uri).put("category", item.category)) }
    context.getSharedPreferences("safa_movies", android.content.Context.MODE_PRIVATE).edit().putString("items", array.toString()).apply()
}

data class TvChannel(val name: String, val streamUrl: String, val logoUrl: String? = null, val source: String = "", val category: String = "همه")

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.statusBarColor = android.graphics.Color.rgb(16, 8, 33)
        window.navigationBarColor = android.graphics.Color.rgb(16, 8, 33)
        setContent { SafaTheme { SafaTvApp(); SafaUpdater(auto = true) } }
    }
}

@Composable
private fun SafaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Gold, secondary = Crystal,
        tertiary = Color(0xFF55D8DC), background = Navy, surface = Blue,
        surfaceVariant = Color(0xFF126477), onPrimary = DeepViolet,
        onBackground = Pale, onSurface = Pale, onSurfaceVariant = Muted,
        outline = Color(0xFF55C9D0)), content = content)
}

@Composable
private fun SafaTvApp() {
    val context = LocalContext.current
    var trusted by remember { mutableStateOf(AppIntegrity.isTrusted(context)) }
    var activationState by remember { mutableStateOf(ActivationManager.state(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            activationState = ActivationManager.state(context)
            trusted = AppIntegrity.isTrusted(context)
        }
    }
    if (!trusted) {
        Column(
            Modifier.fillMaxSize().background(Navy).padding(28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("نسخه برنامه معتبر نیست", color = Gold, fontSize = 23.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Text("این نسخه با امضای ناشر اصلی مطابقت ندارد. نسخه اصلی SAFA TV را نصب کنید.", color = Pale, textAlign = TextAlign.Center)
        }
    } else if (activationState.activated || !activationState.expired) {
        Box(Modifier.fillMaxSize()) {
            SafaTvMainApp()
            if (!activationState.activated) {
                TrialNotice(
                    days = activationState.remainingDays,
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            }
        }
    } else {
        ActivationScreen(
            deviceId = activationState.deviceId,
            onActivated = { code ->
                val ok = ActivationManager.activate(context, code)
                activationState = ActivationManager.state(context)
                ok
            }
        )
    }
}

@Composable
private fun TrialNotice(days: Int, modifier: Modifier = Modifier) {
    // Visible, non-blocking trial reminder. It does not cover the playback controls.
    Surface(
        modifier = modifier.padding(top = 8.dp),
        color = Color(0xE6123440),
        contentColor = Pale,
        shape = RoundedCornerShape(18.dp),
        tonalElevation = 6.dp
    ) {
        Text(
            text = if (days <= 1) "نسخه آزمایشی: کمتر از یک روز باقی مانده" else "نسخه آزمایشی رایگان: $days روز باقی مانده",
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            color = Gold,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ActivationScreen(deviceId: String, onActivated: (String) -> Boolean) {
    val context = LocalContext.current
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF1596A8), Color(0xFF08677A), Navy))
        ).padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("فعال‌سازی صفا تی‌وی", color = Gold, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text("دوره رایگان پنج‌روزه به پایان رسیده است.", color = Pale, fontSize = 15.sp)
        Spacer(Modifier.height(12.dp))
        Text("شناسه دستگاه:", color = Gold, fontWeight = FontWeight.Bold)
        SelectionContainer { Text(deviceId, color = Pale, textAlign = TextAlign.Center) }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = code, onValueChange = { code = it; error = "" },
            singleLine = true, label = { Text("کد فعال‌سازی") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii)
        )
        if (error.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(error, color = Color(0xFFFF7777), fontSize = 13.sp)
        }
        Spacer(Modifier.height(12.dp))
        Button(onClick = {
            error = if (onActivated(code.trim())) "" else "کد نامعتبر است یا برای این دستگاه صادر نشده."
        }) { Text("فعال‌سازی") }
        Spacer(Modifier.height(18.dp))
        Text("پس از پایان ۵ روز رایگان، برای دریافت کد فعال‌سازی در تلگرام پیام دهید:", color = Pale, fontSize = 13.sp)
        Row(
            modifier = Modifier.clickable {
                runCatching {
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://t.me/Tnhabrayto")))
                }
            }.padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(Icons.Default.Send, contentDescription = "آیکن تلگرام", tint = Color(0xFF29A9EB), modifier = Modifier.size(16.dp))
            Text("تلگرام: @Tnhabrayto", color = Gold, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun SafaTvMainApp() {
    val context = LocalContext.current
    var recordingIndicator by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        val prefs = context.getSharedPreferences("safa_recording_state", android.content.Context.MODE_PRIVATE)
        while (true) {
            recordingIndicator = prefs.getBoolean("active", false)
            delay(400)
        }
    }
    val screenCaptureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = android.content.Intent(context, ScreenRecordingService::class.java).apply {
                action = ScreenRecordingService.ACTION_START
                putExtra(ScreenRecordingService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenRecordingService.EXTRA_RESULT_DATA, result.data)
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        }
    }
    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val manager = context.getSystemService(android.content.Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
            screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
        }
    }
    val pcmTapProcessor = remember { TeeAudioProcessor(PlayerAudioTapAudioBufferSink()) }
    val player = remember {
        // Adaptive live-TV buffering: start sooner, then keep a larger reserve for weak networks.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(20_000, 120_000, 4_000, 12_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val httpFactory = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(30_000)
            .setReadTimeoutMs(60_000)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(mapOf("Connection" to "keep-alive", "Accept" to "*/*"))
            .setUserAgent("SAFA-TV/1.3 (Android)")
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: android.content.Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    // Use the standard PCM processing chain so TeeAudioProcessor always sees decoded audio.
                    // Keep playback-rate handling in ExoPlayer rather than device-dependent
                    // AudioTrack playback parameters; normal playback remains 1.0x.
                    .setEnableFloatOutput(false)
                    // TeeAudioProcessor is Media3's pass-through tap: it observes PCM for
                    // dubbing while forwarding the original samples unchanged to AudioTrack.
                    .setAudioProcessors(arrayOf(pcmTapProcessor))
                    .build()
            }
        }
        ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(context)
                .setDataSourceFactory(httpFactory)
                .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(10)))
            .build()
    }
    var estimatedBitrate by remember { mutableLongStateOf(0L) }
    DisposableEffect(player) {
        val listener = object : AnalyticsListener {
            override fun onBandwidthEstimate(
                eventTime: AnalyticsListener.EventTime,
                totalLoadTimeMs: Int,
                totalBytesLoaded: Long,
                bitrateEstimate: Long
            ) { estimatedBitrate = bitrateEstimate.coerceAtLeast(0L) }
        }
        player.addAnalyticsListener(listener)
        onDispose { player.removeAnalyticsListener(listener); player.release() }
    }
    val scope = rememberCoroutineScope()
    var channels by remember { mutableStateOf(listOf<TvChannel>()) }
    var sources by remember { mutableStateOf(listOf<String>()) }
    var selected by remember { mutableIntStateOf(-1) }
    // Tracks the user playback intent separately from ExoPlayer state. Player errors can
    // temporarily clear playWhenReady; that must not disable automatic recovery.
    var playbackRequested by remember { mutableStateOf(false) }
    // Persist each channel's quality cap by stream URL across app restarts.
    val channelQuality = remember(context) {
        mutableStateMapOf<String, String>().apply {
            val saved = context.getSharedPreferences("safa_tv_quality", android.content.Context.MODE_PRIVATE)
                .getString("per_stream", null)
            if (!saved.isNullOrBlank()) runCatching {
                val json = JSONObject(saved)
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    put(key, json.optString(key, "خودکار"))
                }
            }
        }
    }
    var qualityMenuExpanded by remember { mutableStateOf(false) }
    var safaMenuExpanded by remember { mutableStateOf(false) }
    var currentQuality by remember { mutableStateOf("خودکار") }
    fun setChannelQuality(quality: String) {
        currentQuality = quality
        val builder = player.trackSelectionParameters.buildUpon()
        when (quality) {
            "1080p" -> builder.setMaxVideoSize(1920, 1080).setMaxVideoBitrate(4_000_000)
            "HD تطبیقی" -> builder.setMaxVideoSize(1920, 1080).setMaxVideoBitrate(6_000_000)
            "720p" -> builder.setMaxVideoSize(1280, 720).setMaxVideoBitrate(2_000_000)
            "360p" -> builder.setMaxVideoSize(640, 360).setMaxVideoBitrate(900_000)
            "کم‌مصرف" -> builder.setMaxVideoSize(854, 480).setMaxVideoBitrate(650_000)
            else -> builder.clearVideoSizeConstraints().setMaxVideoBitrate(Int.MAX_VALUE)
        }
        player.trackSelectionParameters = builder.build()
        channels.getOrNull(selected)?.let { channel ->
            channelQuality[channel.streamUrl] = quality
            val json = JSONObject()
            channelQuality.forEach { (stream, value) -> json.put(stream, value) }
            context.getSharedPreferences("safa_tv_quality", android.content.Context.MODE_PRIVATE)
                .edit().putString("per_stream", json.toString()).apply()
        }
    }
    var search by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("برای افزودن شبکه، فایل یا پوشه M3U را انتخاب کنید.") }
    // Auto-reload is global for every channel and remains enabled across app restarts.
    var autoReloadEnabled by remember {
        mutableStateOf(context.getSharedPreferences("safa_tv_playback", android.content.Context.MODE_PRIVATE)
            .getBoolean("auto_reload", true))
    }
    fun setAutoReloadEnabled(enabled: Boolean) {
        autoReloadEnabled = enabled
        context.getSharedPreferences("safa_tv_playback", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("auto_reload", enabled).apply()
    }
    var loading by remember { mutableStateOf(false) }

    // Recover immediately from explicit player errors and from streams stuck buffering.
    // The effect is scoped to the selected URL, so retries from an old channel cannot
    // interrupt a channel the user has selected in the meantime.
    LaunchedEffect(player, autoReloadEnabled, selected, channels, playbackRequested) {
        val streamUrl = channels.getOrNull(selected)?.streamUrl
        if (!autoReloadEnabled || !playbackRequested || streamUrl.isNullOrBlank()) return@LaunchedEffect

        var lastRetryAt = 0L
        var bufferingSince = 0L
        var idleSince = 0L
        var positionStuckSince = 0L
        var lastPosition = -1L
        fun isStillSelected(): Boolean = autoReloadEnabled && playbackRequested &&
            channels.getOrNull(selected)?.streamUrl == streamUrl

        suspend fun reloadCurrentStream() {
            val now = android.os.SystemClock.elapsedRealtime()
            if (!isStillSelected() || now - lastRetryAt < 4_000L) return
            lastRetryAt = now
            runCatching {
                player.setMediaItem(MediaItem.fromUri(streamUrl))
                player.prepare()
                player.playWhenReady = true
            }
        }

        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // playWhenReady may be cleared by ExoPlayer after an error. Use the
                // independent user intent flag so recovery still happens automatically.
                if (isStillSelected()) launch { reloadCurrentStream() }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                // A live stream should not normally finish. Treat ENDED as a disconnect.
                if (playbackState == Player.STATE_ENDED && isStillSelected()) {
                    launch { reloadCurrentStream() }
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // Respect an explicit pause/play action from the PlayerView controls.
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                    playbackRequested = playWhenReady
                }
            }
        }
        player.addListener(listener)
        try {
            while (isStillSelected()) {
                delay(1_000L)
                if (!isStillSelected()) {
                    bufferingSince = 0L
                    idleSince = 0L
                    positionStuckSince = 0L
                    lastPosition = -1L
                    continue
                }
                val now = android.os.SystemClock.elapsedRealtime()
                when (player.playbackState) {
                    Player.STATE_BUFFERING -> {
                        if (bufferingSince == 0L) bufferingSince = now
                        idleSince = 0L
                        // Some providers stop responding without returning an HTTP error.
                        if (now - bufferingSince >= 15_000L) {
                            reloadCurrentStream()
                            bufferingSince = now
                        }
                    }
                    Player.STATE_IDLE -> {
                        if (idleSince == 0L) idleSince = now
                        bufferingSince = 0L
                        if (now - idleSince >= 3_000L) {
                            reloadCurrentStream()
                            idleSince = now
                        }
                    }
                    else -> {
                        bufferingSince = 0L
                        idleSince = 0L
                    }
                }
                // Catch rare providers that leave the player READY but stop advancing
                // the media clock while playback is expected to be running.
                if (player.isPlaying) {
                    val position = player.currentPosition
                    if (position == lastPosition) {
                        if (positionStuckSince == 0L) positionStuckSince = now
                        if (now - positionStuckSince >= 20_000L) {
                            reloadCurrentStream()
                            positionStuckSince = now
                        }
                    } else {
                        lastPosition = position
                        positionStuckSince = 0L
                    }
                } else {
                    lastPosition = player.currentPosition
                    positionStuckSince = 0L
                }
            }
        } finally {
            player.removeListener(listener)
        }
    }

    var tab by remember { mutableStateOf(false) }
    var moviesTab by remember { mutableStateOf(false) }
    var liveMoviesTab by remember { mutableStateOf(false) }
    var liveMovieChannels by remember { mutableStateOf(readLiveMovieChannels(context)) }
    var movies by remember { mutableStateOf(readSavedMovies(context)) }
    var selectedMovieCategory by remember { mutableStateOf("فیلم خارجی") }
    var full by remember { mutableStateOf(false) }
    var offlineDub by remember { mutableStateOf(false) }
    var volume by remember { mutableFloatStateOf(1f) }
    var dubbingPlaybackActive by remember { mutableStateOf(false) }
    var geminiConfigured by remember { mutableStateOf(false) }
    var geminiEnabled by remember { mutableStateOf(false) }
    var geminiReady by remember { mutableStateOf(false) }
    var geminiStatus by remember { mutableStateOf("وضعیت Gemini هنوز بررسی نشده است.") }
    var geminiCaption by remember { mutableStateOf("") }
    var geminiSourceCaption by remember { mutableStateOf("") }
    var showSubtitles by remember { mutableStateOf(true) }
    var onlineDubVolume by remember { mutableFloatStateOf(1f) }
    var playOriginalDuringDub by remember { mutableStateOf(true) }
    LaunchedEffect(volume, dubbingPlaybackActive, offlineDub, geminiReady, playOriginalDuringDub) { player.volume = if (dubbingPlaybackActive || offlineDub || geminiReady) { if (playOriginalDuringDub) (volume * 0.72f).coerceIn(0f, 1f) else 0f } else volume }
    var categories by remember { mutableStateOf(listOf("ایران", "اروپا", "ترکیه")) }
    var selectedCategory by remember { mutableStateOf("همه") }
    var savedPlaylists by remember { mutableStateOf(readSavedPlaylists(context)) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var playlistName by remember { mutableStateOf("") }
    var pendingPlaylistAddress by remember { mutableStateOf("") }
    var pendingPlaylistChannels by remember { mutableStateOf(emptyList<TvChannel>()) }
    var brightness by remember { mutableFloatStateOf(0.65f) }

    // Full-player mode: draw edge-to-edge and hide both system bars so the video uses the entire screen.
    val hostActivity = context as? Activity
    DisposableEffect(hostActivity, full) {
        val window = hostActivity?.window
        val decor = window?.decorView
        val oldVisibility = decor?.systemUiVisibility ?: 0
        if (window != null && decor != null) {
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, !full)
            if (full) {
                val controller = androidx.core.view.WindowInsetsControllerCompat(window, decor)
                controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            } else {
                androidx.core.view.WindowInsetsControllerCompat(window, decor).show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (window != null && decor != null) {
                androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, true)
                decor.systemUiVisibility = oldVisibility
            }
        }
    }
    BackHandler(enabled = full) { full = false }
    BackHandler(enabled = tab || moviesTab || liveMoviesTab) { if (tab) tab = false else if (moviesTab) moviesTab = false else liveMoviesTab = false }

    val countryCodes = remember { java.util.Locale.getISOCountries().sortedBy { java.util.Locale("", it).getDisplayCountry(java.util.Locale("fa")) } }
    var country by remember { mutableStateOf("") }
    var countryLoading by remember { mutableStateOf(false) }
    var countryRequest by remember { mutableIntStateOf(0) }
    LaunchedEffect(country, countryRequest) {
        if (country.isNotEmpty()) {
            countryLoading = true
            try {
                val address = "https://iptv-org.github.io/iptv/countries/${country.lowercase(java.util.Locale.ROOT)}.m3u"
                val list = withContext(Dispatchers.IO) { M3uParser.fromUrl(address) }
                if (list.isNotEmpty()) {
                    channels = list.map { it.copy(source = address, category = "همه") }
                    selected = -1
                    selectedCategory = "همه"
                    status = "${list.size} شبکه دریافت شد."
                } else status = "شبکه‌ای برای این کشور پیدا نشد."
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
              catch (e: Exception) { status = "دریافت شبکه‌ها ناموفق بود؛ دوباره بروزرسانی کنید." }
            finally { countryLoading = false }
        }
    }

    fun addChannels(items: List<TvChannel>, source: String) {
        // The channel pane represents one active playlist at a time. Saved playlist
        // definitions remain in preferences, so switching folders never deletes them.
        channels = items.map { it.copy(source = source, category = selectedCategory) }
        selected = -1
        if (source !in sources) sources = sources + source
        status = "${items.size} شبکه بارگذاری شد."
    }

    fun askToSavePlaylist(address: String, items: List<TvChannel>, suggestedName: String) {
        pendingPlaylistAddress = address
        pendingPlaylistChannels = items
        playlistName = suggestedName.ifBlank { "فهرست جدید" }
        showSaveDialog = true
    }

    fun savePendingPlaylist() {
        val name = playlistName.trim().ifBlank { "فهرست ${savedPlaylists.size + 1}" }
        val entry = SavedPlaylist(name, pendingPlaylistAddress)
        savedPlaylists = savedPlaylists.filterNot { it.address == entry.address } + entry
        writeSavedPlaylists(context, savedPlaylists)
        addChannels(pendingPlaylistChannels, pendingPlaylistAddress)
        status = "فهرست «$name» ذخیره و بارگذاری شد."
        pendingPlaylistChannels = emptyList()
        showSaveDialog = false
    }

    fun loadSavedPlaylist(item: SavedPlaylist) {
        scope.launch {
            loading = true
            try {
                val parsed = withContext(Dispatchers.IO) {
                    if (item.address.startsWith("content://")) M3uParser.fromUri(context, Uri.parse(item.address))
                    else M3uParser.fromUrl(item.address)
                }
                addChannels(parsed, item.address)
                status = "فهرست «${item.name}» بارگذاری شد."
            } catch (e: Exception) { status = "بارگذاری فهرست ناموفق بود: ${e.localizedMessage ?: "خطا"}" }
            loading = false
        }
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
                    val suggested = DocumentFile.fromSingleUri(context, uri)?.name?.substringBeforeLast('.') ?: "فهرست فایل"
                    askToSavePlaylist(uri.toString(), parsed, suggested)
                } catch (e: Exception) { status = "خطا در خواندن فایل: ${e.message}" }
                loading = false
            }
        }
    }
    val moviePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val title = DocumentFile.fromSingleUri(context, uri)?.name?.substringBeforeLast('.')?.ifBlank { "فیلم جدید" } ?: "فیلم جدید"
            val item = MovieItem(title, uri.toString(), selectedMovieCategory)
            movies = movies.filterNot { it.uri == item.uri } + item
            writeSavedMovies(context, movies)
            moviesTab = true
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
                val suggested = runCatching { URL(url.trim()).host }.getOrDefault("فهرست اینترنتی")
                askToSavePlaylist(url.trim(), result, suggested)
            } catch (e: Exception) { status = "بارگذاری ناموفق: ${e.message}" }
            loading = false
        }
    }

    CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl) {
        Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF041F2A), Color(0xFF07596A), Color(0xFF062B38))))
            .padding(if (full) 0.dp else 4.dp)) {
            Column(Modifier.fillMaxSize()) {
                if (!tab && !moviesTab && !liveMoviesTab) {
                    if (full) {
                        Box(Modifier.fillMaxSize().background(Color.Black)) {
                            PlayerSurface(player, Modifier.fillMaxSize())
                            Box(Modifier.fillMaxSize().pointerInput(player) {
                                detectVerticalDragGestures { change, dragAmount ->
                                    val rightSide = change.position.x >= size.width / 2f
                                    if (rightSide) { player.volume = (player.volume - dragAmount / size.height.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f); volume = player.volume }
                                    else {
                                        val activity = context as? Activity
                                        if (activity != null) {
                                            val current = activity.window.attributes.screenBrightness.let { if (it < 0f) brightness else it }
                                            brightness = (current - dragAmount / size.height.coerceAtLeast(1).toFloat()).coerceIn(0.05f, 1f)
                                            val params = activity.window.attributes; params.screenBrightness = brightness; activity.window.attributes = params
                                        }
                                    }
                                    change.consume()
                                }
                            }) { }
                            FilledTonalButton(onClick={full=false}, modifier=Modifier.align(Alignment.TopStart).padding(10.dp),
                                contentPadding=PaddingValues(10.dp)) {
                                Icon(Icons.Default.Close, "بازگشت به فهرست")
                            }
                            Box(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
                                Text(
                                    "SAFA TV ▼",
                                    color = Gold,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.clickable { safaMenuExpanded = true }.padding(8.dp)
                                )
                                DropdownMenu(expanded = safaMenuExpanded, onDismissRequest = { safaMenuExpanded = false }) {
                                    DropdownMenuItem(
                                        text = { Text("کیفیت پخش: $currentQuality") },
                                        onClick = { safaMenuExpanded = false; qualityMenuExpanded = true }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (showSubtitles) "زیرنویس: روشن" else "زیرنویس: خاموش") },
                                        onClick = { showSubtitles = !showSubtitles; safaMenuExpanded = false }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (autoReloadEnabled) "بارگذاری خودکار: روشن ✓" else "بارگذاری خودکار: خاموش") },
                                        onClick = {
                                            setAutoReloadEnabled(!autoReloadEnabled)
                                            safaMenuExpanded = false
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("شروع ضبط ویدئو + صدای شبکه و دوبله") },
                                        onClick = {
                                            safaMenuExpanded = false
                                            if (android.os.Build.VERSION.SDK_INT >= 29 &&
                                                context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                                audioPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                                            } else {
                                                val manager = context.getSystemService(android.content.Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                                                screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("توقف ضبط") },
                                        onClick = {
                                            safaMenuExpanded = false
                                            context.startService(android.content.Intent(context, ScreenRecordingService::class.java).apply {
                                                action = ScreenRecordingService.ACTION_STOP
                                            })
                                        }
                                    )
                                }
                                DropdownMenu(expanded = qualityMenuExpanded, onDismissRequest = { qualityMenuExpanded = false }) {
                                    listOf("خودکار", "HD تطبیقی", "کم‌مصرف", "1080p", "720p", "360p").forEach { quality ->
                                        DropdownMenuItem(text = { Text(quality) }, onClick = { setChannelQuality(quality); qualityMenuExpanded = false })
                                    }
                                }
                            }
                            if (showSubtitles && (geminiEnabled || offlineDub) && geminiCaption.isNotBlank()) {
                                Text(
                                    text = geminiCaption,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.align(Alignment.BottomCenter)
                                        .fillMaxWidth(0.86f).padding(bottom = 34.dp, start = 8.dp, end = 8.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color(0xCC160A2B))
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    } else {
                        CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                            Column(Modifier.weight(0.20f).fillMaxHeight().clip(RoundedCornerShape(18.dp))
                                 .background(Brush.linearGradient(listOf(Color(0xEE0A7182), Color(0xEE07576B), Color(0xF0063545))))
                                .border(1.8.dp, Color(0xFFFFD978), RoundedCornerShape(22.dp)).padding(6.dp)) {
                                // Branding and status indicators live above the channel list, never above the video.
                                Column(Modifier.fillMaxWidth().padding(bottom = 3.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                                        Image(painterResource(R.drawable.safa_logo), "SAFA TV", Modifier.size(26.dp))
                                        IconButton(onClick = { tab = true }, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Menu, "ابزارها", tint = Gold) }
                                        IconButton(onClick = { moviesTab = true }, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Movie, "آرشیو فیلم‌ها", tint = Gold) }
                                        IconButton(onClick = { liveMoviesTab = true }, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.LiveTv, "فیلم زنده", tint = Gold) }
                                    }
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center) {
                                        val offlineColor = if (offlineDub) Color(0xFF43D17A) else Color(0xFFB7A7C9)
                                        Box(Modifier.size(7.dp).clip(CircleShape).background(offlineColor))
                                        Spacer(Modifier.width(3.dp))
                                        Text("آفلاین", color = Pale, fontSize = 10.sp)
                                        Spacer(Modifier.width(9.dp))
                                        val onlineColor = when {
                                            geminiStatus.contains("متصل") || geminiStatus.contains("موفق") -> Color(0xFF43D17A)
                                            geminiEnabled -> Color(0xFFFFC04D)
                                            else -> Color(0xFFFF6B6B)
                                        }
                                        Box(Modifier.size(7.dp).clip(CircleShape).background(onlineColor))
                                        Spacer(Modifier.width(3.dp))
                                        Text("آنلاین", color = Pale, fontSize = 10.sp)
                                        Spacer(Modifier.width(3.dp))
                                        Switch(
                                            checked = geminiEnabled,
                                            onCheckedChange = { enabled -> geminiEnabled = enabled; if (enabled) offlineDub = false },
                                            enabled = geminiConfigured,
                                            modifier = Modifier.height(22.dp)
                                        )
                                    }
                                }
                                OutlinedTextField(
                                    value = search, onValueChange = { search = it },
                                    modifier = Modifier.fillMaxWidth().height(32.dp),
                                    placeholder = { Text("جستجو", fontSize = 10.sp) },
                                    leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(14.dp)) },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    colors = fieldColors()
                                )
                                androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                    items(countryCodes.size) { index ->
                                        val code = countryCodes[index]
                                        Box(Modifier.clip(RoundedCornerShape(6.dp)).background(if (country == code) Blue else Color(0x55335566)).clickable { country = code }.padding(horizontal = 5.dp, vertical = 3.dp)) {
                                            Text(countryFlag(code), fontSize = 19.sp, modifier = Modifier, color = Pale)
                                        }
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    if (country.isNotEmpty()) Text(java.util.Locale("", country).getDisplayCountry(java.util.Locale("fa")), color = Pale, fontSize = 10.sp)
                                    Spacer(Modifier.weight(1f))
                                    IconButton(onClick = { if (country.isNotEmpty()) countryRequest++ }, enabled = country.isNotEmpty() && !countryLoading, modifier = Modifier.size(24.dp)) {
                                        if (countryLoading) CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp)
                                        else Icon(Icons.Default.Refresh, "بروزرسانی شبکه کشور", tint = Gold, modifier = Modifier.size(15.dp))
                                    }
                                }
                                LazyColumn(Modifier.weight(1f), verticalArrangement=Arrangement.spacedBy(3.dp)) {
                                    val filtered=channels.withIndex().filter { it.value.name.contains(search, true) && (selectedCategory == "همه" || it.value.category == selectedCategory) }
                                    itemsIndexed(filtered) { _, entry ->
                                        val i=entry.index; val c=entry.value
                                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                            .background(if(i==selected) Color(0xCC087F95) else Color(0x88416D7A))
                                            .clickable {
                                                selected=i
                                                playbackRequested=true
                                                setChannelQuality(channelQuality[c.streamUrl] ?: "خودکار")
                                                try { player.setMediaItem(MediaItem.fromUri(c.streamUrl)); player.prepare(); player.playWhenReady=true }
                                                catch (_: Exception) { status="نشانی این شبکه معتبر نیست." }
                                            }.padding(horizontal=5.dp, vertical=3.dp), verticalAlignment=Alignment.CenterVertically) {
                                            Box(Modifier.size(42.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Color(0xFFFFD76A), Color(0xFF6C43A5)))), contentAlignment=Alignment.Center) {
                                                if (!c.logoUrl.isNullOrBlank()) {
                                                    AsyncImage(model=c.logoUrl, contentDescription=c.name, modifier=Modifier.fillMaxSize().clip(CircleShape))
                                                } else Icon(Icons.Default.Tv, null, tint=Gold, modifier=Modifier.size(25.dp))
                                            }
                                            Spacer(Modifier.width(6.dp))
                                            Text(c.name, color=Pale, fontSize=13.sp, maxLines=2)
                                        }
                                    }
                                }
                                Text("${channels.size} شبکه در فهرست", color=Muted, fontSize=11.sp, maxLines=1)
                            }
                            Column(Modifier.weight(0.80f).fillMaxHeight(), verticalArrangement=Arrangement.spacedBy(0.dp)) {
                                Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(24.dp))
                                    .background(Color.Black).border(2.dp, Color(0xFF5BE4E8), RoundedCornerShape(24.dp))) {
                                    if (selected < 0) {
                                        Image(
                                            painter = painterResource(id = R.drawable.safa_welcome),
                                            contentDescription = "پس‌زمینه کوهستان SAFA TV",
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Crop
                                        )
                                        Box(Modifier.fillMaxSize().background(Color(0x22001A27)))
                                    } else {
                                        PlayerSurface(player, Modifier.fillMaxSize())
                                    }
                                    // Two tall, visually hidden touch rails: brightness on the left,
                                    // volume on the right. Their hit areas are deliberately wide.
                                    Box(Modifier.align(Alignment.CenterStart).fillMaxHeight(0.88f).width(76.dp)
                                        .pointerInput(player) {
                                            detectVerticalDragGestures { change, dragAmount ->
                                                val activity = context as? Activity
                                                if (activity != null) {
                                                    val current = activity.window.attributes.screenBrightness.let { if (it < 0f) brightness else it }
                                                    brightness = (current - dragAmount / size.height.coerceAtLeast(1).toFloat()).coerceIn(0.05f, 1f)
                                                    val params = activity.window.attributes
                                                    params.screenBrightness = brightness
                                                    activity.window.attributes = params
                                                }
                                                change.consume()
                                            }
                                        })
                                    Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight(0.88f).width(76.dp)
                                        .pointerInput(player) {
                                            detectVerticalDragGestures { change, dragAmount ->
                                                player.volume = (player.volume - dragAmount / size.height.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                                                volume = player.volume
                                                change.consume()
                                            }
                                        })
                                    if (recordingIndicator) {
                                        Row(
                                            modifier = Modifier.align(Alignment.BottomEnd)
                                                .padding(end = 12.dp, bottom = 12.dp)
                                                .clip(RoundedCornerShape(18.dp))
                                                .background(Color(0xCC160909))
                                                .border(1.dp, Color(0xFFFF4545), RoundedCornerShape(18.dp))
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Box(
                                                Modifier.size(9.dp).clip(CircleShape)
                                                    .background(Color(0xFFFF2424))
                                            )
                                            Text("در حال ضبط", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Text(
                                        text = if (estimatedBitrate > 0) "${(estimatedBitrate / 1000L).coerceAtLeast(1)} kb/s" else "-- kb/s",
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        modifier = Modifier.align(Alignment.TopStart).padding(7.dp)
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(Color(0x99000000))
                                            .padding(horizontal = 6.dp, vertical = 3.dp)
                                    )
                                    if (showSubtitles && (geminiEnabled || offlineDub) && geminiCaption.isNotBlank()) {
                                        Text(
                                            text = geminiCaption,
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.align(Alignment.BottomCenter)
                                                .fillMaxWidth(0.86f).padding(bottom = 58.dp, start = 8.dp, end = 8.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(Color(0xCC160A2B))
                                                .padding(horizontal = 10.dp, vertical = 5.dp)
                                        )
                                    }
                                    // SAFA TV controls are overlaid inside the player at the bottom.
                                    // Keep the separate tools screen and all of its M3U/dubbing controls intact.
                                    Box(
                                        modifier = Modifier.align(Alignment.BottomStart)
                                            .padding(start = 12.dp, bottom = 10.dp)
                                    ) {
                                        Text(
                                            text = "SAFA TV ▼",
                                            color = Color(0xFFFFD978),
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { safaMenuExpanded = true }
                                                .padding(horizontal = 8.dp, vertical = 6.dp)
                                        )
                                        DropdownMenu(
                                            expanded = safaMenuExpanded,
                                            onDismissRequest = { safaMenuExpanded = false }
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("کیفیت پخش: $currentQuality") },
                                                onClick = {
                                                    safaMenuExpanded = false
                                                    qualityMenuExpanded = true
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(if (showSubtitles) "زیرنویس: روشن" else "زیرنویس: خاموش") },
                                                onClick = {
                                                    showSubtitles = !showSubtitles
                                                    safaMenuExpanded = false
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(if (autoReloadEnabled) "بارگذاری خودکار: روشن ✓" else "بارگذاری خودکار: خاموش") },
                                                onClick = {
                                                    setAutoReloadEnabled(!autoReloadEnabled)
                                                    safaMenuExpanded = false
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("شروع ضبط ویدئو + صدای شبکه و دوبله") },
                                                onClick = {
                                                    safaMenuExpanded = false
                                                    if (android.os.Build.VERSION.SDK_INT >= 29 &&
                                                        context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                                        audioPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                                                    } else {
                                                        val manager = context.getSystemService(android.content.Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                                                        screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
                                                    }
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("توقف ضبط") },
                                                onClick = {
                                                    safaMenuExpanded = false
                                                    context.startService(android.content.Intent(context, ScreenRecordingService::class.java).apply {
                                                        action = ScreenRecordingService.ACTION_STOP
                                                    })
                                                }
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = qualityMenuExpanded,
                                            onDismissRequest = { qualityMenuExpanded = false }
                                        ) {
                                            listOf("خودکار", "HD تطبیقی", "کم‌مصرف", "1080p", "720p", "360p").forEach { quality ->
                                                DropdownMenuItem(
                                                    text = { Text(quality) },
                                                    onClick = {
                                                        setChannelQuality(quality)
                                                        qualityMenuExpanded = false
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    IconButton(onClick={full=true}, modifier=Modifier.align(Alignment.TopEnd).padding(3.dp)) {
                                        Icon(Icons.Default.Fullscreen, "بزرگ‌نمایی", tint=Gold)
                                    }
                            }
                        }
                        }
                    }
                    }
                } else if (liveMoviesTab) {
                    LiveMoviesPanel(
                        player = player,
                        estimatedBitrate = estimatedBitrate,
                        playerFullscreen = full,
                        onPlayerFullscreenChange = { full = it },
                        offlineDub = offlineDub,
                        onOfflineDub = { offlineDub = it; if (it) geminiEnabled = false },
                        onlineDub = geminiEnabled,
                        onOnlineDub = { enabled ->
                            if (enabled && !geminiConfigured) {
                                status = "برای فعال‌سازی دوبله آنلاین، ابتدا اتصال Gemini را در تنظیمات تکمیل کنید."
                                tab = true
                            } else {
                                geminiEnabled = enabled
                                if (enabled) offlineDub = false
                            }
                        },
                        geminiStatus = geminiStatus,
                        showSubtitles = showSubtitles,
                        onToggleSubtitles = { showSubtitles = !showSubtitles },
                        caption = geminiCaption,
                        channels = liveMovieChannels,
                        onBack = { liveMoviesTab = false },
                        onSettings = { tab = true },
                        importStatus = status,
                        importing = loading,
                        onImport = {
                            scope.launch {
                                loading = true
                                try {
                                    val imported = withContext(Dispatchers.IO) { M3uParser.fromUrl(DEFAULT_MOVIES_M3U) }
                                    val refreshed = imported.map { LiveMovieChannel(it.name, it.streamUrl, it.logoUrl, DEFAULT_MOVIES_M3U, false) }
                                    val refreshedUrls = refreshed.map { it.streamUrl }.toSet()
                                    val merged = (liveMovieChannels.filterNot { it.streamUrl in refreshedUrls } + refreshed)
                                        .distinctBy { it.streamUrl }
                                    liveMovieChannels = merged
                                    writeLiveMovieChannels(context, merged)
                                } catch (e: Exception) { status = "اتصال به سرور فهرست فیلم ناموفق بود: ${e.localizedMessage ?: "خطا"}" }
                                finally { loading = false }
                            }
                        },
                        onToggleRights = { item, approved ->
                            liveMovieChannels = liveMovieChannels.map { if (it.streamUrl == item.streamUrl) it.copy(rightsApproved = approved) else it }
                            writeLiveMovieChannels(context, liveMovieChannels)
                        },
                        onPlay = { item ->
                            if (!item.rightsApproved) status = "پخش مسدود است؛ ابتدا مجوز این شبکه را بررسی و تأیید کنید."
                            else {
                                selected = -1; playbackRequested = false
                                runCatching { player.setMediaItem(MediaItem.fromUri(item.streamUrl)); player.prepare(); player.playWhenReady = true }
                                    .onFailure { status = "پخش استریم ناموفق بود: ${it.localizedMessage ?: "خطا"}" }
                            }
                        }
                    )
                } else if (moviesTab) {
                    MoviesPanel(
                        player = player, movies = movies,
                        playerFullscreen = full,
                        onPlayerFullscreenChange = { full = it },
                        onBack = { moviesTab = false },
                        initialCategory = selectedMovieCategory,
                        onCategoryChange = { selectedMovieCategory = it },
                        onPickMovie = { moviePicker.launch(arrayOf("video/*")) },
                        onAddMovie = { title, uri, category ->
                            val item = MovieItem(title.trim().ifBlank { "فیلم جدید" }, uri.trim(), category)
                            movies = movies.filterNot { it.uri == item.uri } + item
                            writeSavedMovies(context, movies)
                        },
                        onDeleteMovie = { item -> movies = movies.filterNot { it.uri == item.uri }; writeSavedMovies(context, movies) },
                        onPlayMovie = { item ->
                            selected = -1
                            playbackRequested = false
                            runCatching { player.setMediaItem(MediaItem.fromUri(item.uri)); player.prepare(); player.playWhenReady = true }
                                .onFailure { status = "پخش این فایل یا لینک ممکن نیست: ${it.localizedMessage ?: "خطا"}" }
                        },
                        offlineDub = offlineDub, onOfflineDub = { offlineDub = it; if (it) geminiEnabled = false },
                        onlineDub = geminiEnabled, onOnlineDub = { geminiEnabled = it; if (it) offlineDub = false },
                        geminiStatus = geminiStatus, caption = geminiCaption, showSubtitles = showSubtitles,
                        onToggleSubtitles = { showSubtitles = !showSubtitles }
                    )
                }
            }
        }
        // Keep ToolsPanel composed while hidden. OfflineLanguageTools owns the
        // offline dubbing coroutine and audio listener; removing this composable when
        // leaving Tools cancelled the loop and stopped dubbing on the main screen.
        Box(Modifier.then(if (tab) Modifier.fillMaxSize() else Modifier.size(0.dp))) {
                ToolsPanel(offlineDub, {offlineDub=it; if (it) geminiEnabled=false},
                    modifier=Modifier.fillMaxSize(),
                    onBack={tab=false}, onPickFile={filePicker.launch(arrayOf("*/*"))},
                    onPickFolder={folderPicker.launch(null)}, url=url, onUrlChange={url=it},
                    onImportUrl={importM3uFromUrl()}, loading=loading,
                    savedPlaylists=savedPlaylists, onLoadPlaylist={loadSavedPlaylist(it)},
                    onDeletePlaylist={item -> savedPlaylists=savedPlaylists.filterNot { it.address==item.address }; writeSavedPlaylists(context,savedPlaylists); channels=channels.filterNot { it.source==item.address }; sources=sources.filterNot { it==item.address }; status="فهرست حذف شد."},
                    categories=categories, selectedCategory=selectedCategory,
                    onSelectCategory={selectedCategory=it},
                    onAddCategory={name -> if(name.isNotBlank() && name !in categories) categories=categories+name.trim()},
                    onDeleteCategory={name -> if(name !in listOf("ایران","اروپا","ترکیه")) { categories=categories-name; channels=channels.map { if(it.category==name) it.copy(category="همه") else it } } },
                    volume=volume, onVolumeChange={volume=it; player.volume=it},
                    onlineDubVolume=onlineDubVolume, onOnlineDubVolumeChange={onlineDubVolume=it},
                    playOriginalDuringDub=playOriginalDuringDub, onPlayOriginalDuringDubChange={playOriginalDuringDub=it},
                    onDubbingPlaybackChange={dubbingPlaybackActive=it},
                    geminiEnabled=geminiEnabled,
                    onGeminiToggle={geminiEnabled=it; if (it) offlineDub=false},
                    onGeminiStateChange={configured, enabled, message ->
                        geminiConfigured=configured
                        // `enabled` here represents an established live session, not the
                        // user's requested switch. Never write it back to geminiEnabled:
                        // doing so during setup cancelled the connection coroutine.
                        geminiReady=enabled
                        geminiStatus=message
                    },
                    onGeminiTranscript={ source, translated ->
                        if (source.isNotBlank()) geminiSourceCaption = source
                        if (translated.isNotBlank()) geminiCaption = translated
                    })
        }
        if (showSaveDialog) {
            AlertDialog(onDismissRequest={ showSaveDialog=false },
                title={ Text("ذخیره فهرست M3U", color=Gold) },
                text={ Column { Text("برای این فهرست یک نام انتخاب کنید.", color=Pale); OutlinedTextField(value=playlistName,onValueChange={playlistName=it},singleLine=true,modifier=Modifier.fillMaxWidth(),colors=fieldColors()) } },
                confirmButton={ TextButton(onClick={savePendingPlaylist()}) { Text("ذخیره و بارگذاری", color=Gold) } },
                dismissButton={ TextButton(onClick={showSaveDialog=false}) { Text("انصراف", color=Pale) } })
        }
    }
}

@Composable private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor=Gold, unfocusedBorderColor=Color(0x887DECF0),
    focusedTextColor=Pale, unfocusedTextColor=Pale, focusedLeadingIconColor=Gold, unfocusedLeadingIconColor=Muted
)

@Composable
private fun VideoQualityControl(
    currentQuality: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (String) -> Unit
) {
    Box {
        FilledTonalButton(
            onClick = { onExpandedChange(true) },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp)
        ) { Text("کیفیت $currentQuality", fontSize = 10.sp) }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            listOf("خودکار", "HD تطبیقی", "کم‌مصرف", "1080p", "720p", "360p").forEach { quality ->
                DropdownMenuItem(
                    text = { Text(quality) },
                    onClick = { onSelect(quality); onExpandedChange(false) }
                )
            }
        }
    }
}

@Composable private fun PlayerSurface(player: ExoPlayer, modifier: Modifier) {
    AndroidView(modifier=modifier, factory={ ctx -> PlayerView(ctx).apply {
        this.player=player; useController=true; setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
        resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    } }, update={it.player=player})
}

@Composable
private fun LiveMoviesPanel(
    player: ExoPlayer,
    estimatedBitrate: Long,
    playerFullscreen: Boolean,
    onPlayerFullscreenChange: (Boolean) -> Unit,
    offlineDub: Boolean,
    onOfflineDub: (Boolean) -> Unit,
    onlineDub: Boolean,
    onOnlineDub: (Boolean) -> Unit,
    geminiStatus: String,
    showSubtitles: Boolean,
    onToggleSubtitles: () -> Unit,
    caption: String,
    channels: List<LiveMovieChannel>,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    importStatus: String,
    importing: Boolean,
    onImport: () -> Unit,
    onToggleRights: (LiveMovieChannel, Boolean) -> Unit,
    onPlay: (LiveMovieChannel) -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf("") }
    var health by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val visible = channels.filter { query.isBlank() || it.name.contains(query, true) }
    Column(
        Modifier.fillMaxSize().background(Color(0xFF062B38))
            .then(if (playerFullscreen) Modifier else Modifier.padding(6.dp))
    ) {
        if (playerFullscreen) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                PlayerSurface(player, Modifier.fillMaxSize())
                IconButton(onClick = { onPlayerFullscreenChange(false) }, modifier = Modifier.align(Alignment.TopStart).padding(6.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "بازگشت به فهرست", tint = Gold)
                }
                if (showSubtitles && caption.isNotBlank()) Text(caption, color = Color.White, textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(10.dp).background(Color(0xCC160A2B)).padding(7.dp))
            }
        } else {
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Left pane: 20% of the screen; playback receives the remaining 80%.
                    Column(Modifier.weight(20f).fillMaxHeight().clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF073541)).padding(5.dp)) {
                        // Ultra-compact controls: no playlist/movie heading, preserving
                        // vertical space for the channel list. The left pane remains 30%.
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp),
                                    modifier = Modifier.height(25.dp).width(23.dp)) {
                                    Text("‹", color = Crystal, fontSize = 20.sp)
                                }
                                Switch(checked = onlineDub, onCheckedChange = onOnlineDub,
                                    modifier = Modifier.height(19.dp).scale(.62f))
                                Text("آنلاین", color = Pale, fontSize = 7.sp, maxLines = 1)
                                Switch(checked = offlineDub, onCheckedChange = onOfflineDub,
                                    modifier = Modifier.height(19.dp).scale(.62f))
                                Text("آفلاین", color = Pale, fontSize = 7.sp, maxLines = 1)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = onToggleSubtitles,
                                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
                                    modifier = Modifier.height(24.dp)) {
                                    Text(if (showSubtitles) "CC ✓" else "CC", color = Gold, fontSize = 8.sp)
                                }
                                IconButton(onClick = onSettings, modifier = Modifier.size(23.dp)) {
                                    Icon(Icons.Default.Settings, contentDescription = "تنظیمات", tint = Crystal,
                                        modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                        TextButton(onClick = onImport, enabled = !importing,
                            modifier = Modifier.fillMaxWidth().height(25.dp),
                            contentPadding = PaddingValues(horizontal = 3.dp, vertical = 0.dp)) {
                            Text(if (importing) "در حال اتصال و بروزرسانی…" else "اتصال به سرور و بروزرسانی شبکه‌ها",
                                color = Crystal, fontSize = 8.sp, maxLines = 1)
                        }
                        OutlinedTextField(value = query, onValueChange = { query = it },
                            modifier = Modifier.fillMaxWidth().height(24.dp), singleLine = true,
                            shape = RoundedCornerShape(5.dp),
                            placeholder = { Text("جست‌وجو", fontSize = 7.sp) },
                            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 8.sp))
                        if (importing || importStatus.contains("ناموفق") || importStatus.contains("خطا"))
                            Text(importStatus, color = Muted, fontSize = 7.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        Divider(color = Gold.copy(alpha = .35f))
                        if (visible.isEmpty()) Text("شبکه‌ای پیدا نشد؛ اتصال و بروزرسانی را بزنید.", color = Muted, fontSize = 9.sp,
                            modifier = Modifier.padding(5.dp))
                        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            itemsIndexed(visible, key = { _, item -> item.streamUrl }) { _, item ->
                                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF0B5363)).padding(horizontal = 3.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                    if (!item.logoUrl.isNullOrBlank()) AsyncImage(model = item.logoUrl, contentDescription = null,
                                        modifier = Modifier.size(58.dp).clip(RoundedCornerShape(5.dp)), contentScale = ContentScale.Fit)
                                    Column(Modifier.weight(1f).padding(horizontal = 2.dp), verticalArrangement = Arrangement.Center) {
                                        Text(item.name, color = Pale, fontWeight = FontWeight.SemiBold, fontSize = 11.sp,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(if (item.rightsApproved) "مجوز تأیید شده" else "در انتظار تأیید مجوز",
                                            color = if (item.rightsApproved) Color(0xFF7BE0A0) else Color(0xFFFFC46B),
                                            fontSize = 7.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(health[item.streamUrl] ?: "بررسی‌نشده", color = Muted, fontSize = 7.sp, maxLines = 1)
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        TextButton(enabled = item.rightsApproved, onClick = { onPlay(item) },
                                            contentPadding = PaddingValues(0.dp), modifier = Modifier.height(21.dp)) {
                                            Text("▶", color = if (item.rightsApproved) Gold else Muted, fontSize = 10.sp)
                                        }
                                        TextButton(enabled = checking != item.streamUrl, onClick = {
                                            checking = item.streamUrl
                                            scope.launch {
                                                val result = withContext(Dispatchers.IO) { runCatching { checkLiveStream(item.streamUrl) }.getOrElse { "بررسی ناموفق" } }
                                                health = health + (item.streamUrl to result); checking = ""
                                            }
                                        }, contentPadding = PaddingValues(0.dp), modifier = Modifier.height(18.dp)) {
                                            Text(if (checking == item.streamUrl) "…" else "آزمایش", color = Crystal, fontSize = 7.sp)
                                        }
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Checkbox(checked = item.rightsApproved, onCheckedChange = { onToggleRights(item, it) },
                                            modifier = Modifier.size(19.dp))
                                        Text("مجوز", color = Muted, fontSize = 6.sp)
                                    }
                                }
                            }
                        }
                    }
                    // Right pane: exactly 80% of the available width; playback remains in ExoPlayer.
                    Box(Modifier.weight(80f).fillMaxHeight().clip(RoundedCornerShape(10.dp))
                        .background(Color.Black).border(1.dp, Color(0xFF5BE4E8), RoundedCornerShape(10.dp))) {
                        PlayerSurface(player, Modifier.fillMaxSize())
                        // Live stream bitrate indicator, pinned to the upper-left corner.
                        Text(
                            text = "سرعت لود: ${if (estimatedBitrate > 0) "${(estimatedBitrate / 1000L).coerceAtLeast(1)} kb/s" else "-- kb/s"}",
                            color = Color.White,
                            fontSize = 9.sp,
                            modifier = Modifier.align(Alignment.TopStart).padding(7.dp)
                        )
                        // Invisible elongated touch rails. Swipe up/down anywhere in each
                        // wide side strip; no icons, tracks, or slider thumb are drawn.
                        var brightness by remember { mutableFloatStateOf(0.5f) }
                        var volume by remember { mutableFloatStateOf(player.volume) }
                        Box(Modifier.align(Alignment.CenterStart).fillMaxHeight(0.88f).width(76.dp)
                            .pointerInput(player) {
                                detectVerticalDragGestures { change, dragAmount ->
                                    brightness = (brightness - dragAmount / size.height.coerceAtLeast(1).toFloat()).coerceIn(0.05f, 1f)
                                    (context as? Activity)?.window?.let { window ->
                                        val attrs = window.attributes
                                        attrs.screenBrightness = brightness
                                        window.attributes = attrs
                                    }
                                    change.consume()
                                }
                            })
                        Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight(0.88f).width(76.dp)
                            .pointerInput(player) {
                                detectVerticalDragGestures { change, dragAmount ->
                                    volume = (player.volume - dragAmount / size.height.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                                    player.volume = volume
                                    change.consume()
                                }
                            })
                        IconButton(onClick = { onPlayerFullscreenChange(true) },
                            modifier = Modifier.align(Alignment.TopEnd).padding(5.dp)
                                .background(Color(0x66062B38), CircleShape).size(34.dp)) {
                            Icon(Icons.Default.Fullscreen, contentDescription = "بزرگ‌نمایی پنجره پخش", tint = Gold,
                                modifier = Modifier.size(23.dp))
                        }
                        // Quality and bitrate controls live in one SAFA-TV badge at the lower-left.
                        var playerSettingsMenu by remember { mutableStateOf(false) }
                        var resolutionMenu by remember { mutableStateOf(false) }
                        var bitrateMenu by remember { mutableStateOf(false) }
                        var selectedResolution by remember { mutableStateOf("خودکار") }
                        var selectedBitrate by remember { mutableStateOf("خودکار") }
                        if (showSubtitles && caption.isNotBlank()) Text(caption, color = Color.White, textAlign = TextAlign.Center,
                            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(10.dp)
                                .background(Color(0xCC160A2B)).padding(7.dp))
                        Box(Modifier.align(Alignment.BottomStart).padding(8.dp)) {
                            TextButton(
                                onClick = { playerSettingsMenu = true },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                            ) {
                                Text("SAFA-TV  ⚙", color = Gold, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                            DropdownMenu(expanded = playerSettingsMenu, onDismissRequest = { playerSettingsMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("کیفیت تصویر: $selectedResolution") },
                                    onClick = { playerSettingsMenu = false; resolutionMenu = true }
                                )
                                DropdownMenuItem(
                                    text = { Text("وضوح / بیت‌ریت: $selectedBitrate") },
                                    onClick = { playerSettingsMenu = false; bitrateMenu = true }
                                )
                            }
                            DropdownMenu(expanded = resolutionMenu, onDismissRequest = { resolutionMenu = false }) {
                                listOf("خودکار", "1080p", "750p", "340p").forEach { q ->
                                    DropdownMenuItem(text = { Text(q) }, onClick = {
                                        selectedResolution = q
                                        val h = when (q) { "1080p" -> 1080; "750p" -> 750; "340p" -> 340; else -> Int.MAX_VALUE }
                                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                            .setMaxVideoSize(Int.MAX_VALUE, h).build()
                                        resolutionMenu = false
                                    })
                                }
                            }
                            DropdownMenu(expanded = bitrateMenu, onDismissRequest = { bitrateMenu = false }) {
                                listOf("خودکار", "8 Mbps", "4 Mbps", "1 Mbps").forEach { b ->
                                    DropdownMenuItem(text = { Text(b) }, onClick = {
                                        selectedBitrate = b
                                        val rate = when (b) { "8 Mbps" -> 8_000_000; "4 Mbps" -> 4_000_000; "1 Mbps" -> 1_000_000; else -> Int.MAX_VALUE }
                                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                            .setMaxVideoBitrate(rate).build()
                                        bitrateMenu = false
                                    })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoviesPanel(
    player: ExoPlayer,
    movies: List<MovieItem>,
    playerFullscreen: Boolean,
    onPlayerFullscreenChange: (Boolean) -> Unit,
    initialCategory: String,
    onCategoryChange: (String) -> Unit,
    onBack: () -> Unit,
    onPickMovie: () -> Unit,
    onAddMovie: (String, String, String) -> Unit,
    onDeleteMovie: (MovieItem) -> Unit,
    onPlayMovie: (MovieItem) -> Unit,
    offlineDub: Boolean,
    onOfflineDub: (Boolean) -> Unit,
    onlineDub: Boolean,
    onOnlineDub: (Boolean) -> Unit,
    geminiStatus: String,
    caption: String,
    showSubtitles: Boolean,
    onToggleSubtitles: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var archive by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var archiveStatus by remember { mutableStateOf("در حال دریافت آرشیو آنلاین…") }
    var archiveBusy by remember { mutableStateOf(false) }
    var category by remember { mutableStateOf("فیلم خارجی") }
    var selectedYear by remember { mutableIntStateOf(0) }
    var yearMenuExpanded by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var streamUrl by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var showAdd by remember { mutableStateOf(false) }
    var licensedFeedUrl by remember { mutableStateOf("") }
    var licensedFeedStatus by remember { mutableStateOf("فهرست JSON متعلق به صاحب مجوز را وارد کنید.") }
    var licensedFeedBusy by remember { mutableStateOf(false) }
    var licensedItems by remember { mutableStateOf(readLicensedVod(context)) }
    fun importLicensedFeed() {
        licensedFeedBusy = true
        licensedFeedStatus = "در حال دریافت فهرست HTTPS و بررسی ساختار…"
        scope.launch {
            try {
                val fetched = withContext(Dispatchers.IO) { fetchLicensedVodFeed(licensedFeedUrl.trim()) }
                val refreshedUrls = fetched.map { it.streamUrl }.toSet()
                val merged = (licensedItems.filterNot { it.streamUrl in refreshedUrls } + fetched).distinctBy { it.streamUrl }
                licensedItems = merged
                writeLicensedVod(context, merged)
                licensedFeedStatus = "${fetched.size} عنوان دارای ادعای مجوز وارد شد؛ همه تا بررسی حقوقی در انتظار تأیید هستند."
            } catch (e: Exception) { licensedFeedStatus = "ورود فهرست ناموفق بود: ${e.localizedMessage ?: "خطا"}" }
            finally { licensedFeedBusy = false }
        }
    }
    fun loadArchive() {
        archiveBusy = true
        archiveStatus = "در حال دریافت فهرست منابع ویدئویی مجاز…"
        scope.launch {
            try {
                archive = withContext(Dispatchers.IO) { archiveCatalog(selectedYear.takeIf { it != 0 }) }
                archiveStatus = if (archive.isEmpty()) "برای این سال، ویدئوی MP4 با مجوز عمومی/CC0 پیدا نشد." else "${archive.size} عنوان از Internet Archive؛ برای هر عنوان لینک ویدئوی واقعی هنگام پخش بررسی می‌شود."
            } catch (e: Exception) { archiveStatus = "اتصال به Internet Archive ناموفق بود؛ دوباره تلاش کنید." }
            finally { archiveBusy = false }
        }
    }
    LaunchedEffect(category, selectedYear) { archive = emptyList(); loadArchive() }
    val filtered = movies.filter { (search.isBlank() || it.title.contains(search, true)) && it.category == category }
    val archiveFiltered = archive.filter { search.isBlank() || it.first.contains(search, true) }
    // The full-player system-bar handling above also applies while the movie player is expanded.
    Column(Modifier.fillMaxSize().background(Color(0xFF062B38)).padding(horizontal = 0.dp, vertical = 0.dp)) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
        if (playerFullscreen) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                PlayerSurface(player, Modifier.fillMaxSize())
                IconButton(onClick = { onPlayerFullscreenChange(false) }, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "بازگشت به فهرست", tint = Gold)
                }
                if (showSubtitles && caption.isNotBlank()) Text(caption, color = Color.White, textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp).background(Color(0xCC160A2B)).padding(6.dp))
            }
        } else Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.weight(20f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = onBack, contentPadding = PaddingValues(horizontal = 5.dp, vertical = 0.dp), modifier = Modifier.height(28.dp)) { Text("بازگشت", fontSize = 9.sp) }
                    TextButton(onClick = { loadArchive() }, enabled = !archiveBusy, contentPadding = PaddingValues(horizontal = 3.dp, vertical = 0.dp)) {
                        Icon(Icons.Default.Refresh, "بروزرسانی", tint = Gold, modifier = Modifier.size(14.dp))
                        Text("بروزرسانی آرشیو", color = Gold, fontSize = 9.sp)
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Switch(checked = offlineDub, onCheckedChange = onOfflineDub, modifier = Modifier.height(25.dp))
                        Text("آفلاین", color = Pale, fontSize = 9.sp)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Switch(checked = onlineDub, onCheckedChange = onOnlineDub, modifier = Modifier.height(25.dp))
                        Text("آنلاین", color = Pale, fontSize = 9.sp)
                    }
                }
                TextButton(onClick = onToggleSubtitles, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(2.dp)) {
                    Text(if (showSubtitles) "زیرنویس: روشن" else "زیرنویس: خاموش", color = Gold, fontSize = 9.sp)
                }
                Text(if (onlineDub) geminiStatus else if (offlineDub) "دوبله آفلاین فعال" else "دوبله خاموش",
                    color = Muted, fontSize = 9.sp, maxLines = 2)
                Box {
                    TextButton(onClick = { yearMenuExpanded = true }, modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(2.dp)) {
                        Text("سال آرشیو: ${if (selectedYear == 0) "همه سال‌ها" else selectedYear} ▾", color = Gold, fontSize = 10.sp)
                    }
                    DropdownMenu(expanded = yearMenuExpanded, onDismissRequest = { yearMenuExpanded = false }) {
                        DropdownMenuItem(text = { Text("همه سال‌ها · حداکثر ۵۰۰۰ نتیجه") }, onClick = { selectedYear = 0; yearMenuExpanded = false })
                        (2026 downTo 1998).forEach { year ->
                            DropdownMenuItem(text = { Text(year.toString()) }, onClick = {
                                selectedYear = year
                                yearMenuExpanded = false
                            })
                        }
                    }
                }
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("جست‌وجو در آرشیو") }
                )
                OutlinedButton(onClick = onPickMovie, modifier = Modifier.fillMaxWidth()) {
                    Text("افزودن فایل فیلم از گوشی")
                }
                Text("اتصال آرشیو VOD دارای مجوز", color = Gold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                OutlinedTextField(value = licensedFeedUrl, onValueChange = { licensedFeedUrl = it },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("آدرس HTTPS فهرست JSON صاحب مجوز") },
                    placeholder = { Text("https://provider.example/catalog.json") })
                OutlinedButton(onClick = { importLicensedFeed() }, enabled = !licensedFeedBusy && licensedFeedUrl.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text(if (licensedFeedBusy) "در حال دریافت…" else "دریافت فهرست مجاز")
                }
                Text(licensedFeedStatus, color = Muted, fontSize = 9.sp)
                Text("فهرست VOD واردشده · تأیید حقوق پیش از پخش", color = Gold, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                licensedItems.filter { search.isBlank() || it.title.contains(search, true) }.forEach { item ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp)).background(Color(0xFF0B5363)).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!item.posterUrl.isNullOrBlank()) AsyncImage(model = item.posterUrl, contentDescription = null, modifier = Modifier.width(34.dp).height(48.dp), contentScale = ContentScale.Crop)
                        Column(Modifier.weight(1f).padding(horizontal = 5.dp)) {
                            Text(item.title, color = Pale, fontSize = 10.sp, maxLines = 2)
                            Text(if (item.rightsApproved) "مجوز بررسی و تأیید شده" else "در انتظار بررسی سند مجوز", color = if (item.rightsApproved) Color(0xFF7BE0A0) else Color(0xFFFFC46B), fontSize = 8.sp)
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Checkbox(checked = item.rightsApproved, onCheckedChange = { checked ->
                                licensedItems = licensedItems.map { if (it.streamUrl == item.streamUrl) it.copy(rightsApproved = checked) else it }
                                writeLicensedVod(context, licensedItems)
                            })
                            Text("تأیید", color = Muted, fontSize = 8.sp)
                        }
                        TextButton(enabled = item.rightsApproved, onClick = { onPlayMovie(MovieItem(item.title, item.streamUrl, item.category)) }) { Text("پخش", color = if (item.rightsApproved) Gold else Muted, fontSize = 10.sp) }
                    }
                }
                if (category == "فیلم خارجی" && (search.isBlank() || "Singularity".contains(search, true))) {
                    Text("Singularity (2026) · فیلم کوتاه آزاد", color = Gold, fontWeight = FontWeight.Bold)
                    Text("Blender Studio · CC BY 4.0 · https://creativecommons.org/licenses/by/4.0/", color = Muted, fontSize = 10.sp)
                    TextButton(onClick = {
                        onPlayMovie(MovieItem("Singularity", "https://commons.wikimedia.org/wiki/Special:FilePath/SINGULARITY_-_Blender_Open_Movie-full_movie.webm", category))
                    }) { Text("پخش داخل برنامه", color = Gold) }
                }
                if (category == "فیلم خارجی" && (search.isBlank() || "Sprite Fright".contains(search, true))) {
                    Text("فیلم کوتاه آزاد · پخش مستقیم", color = Gold, fontWeight = FontWeight.Bold)
                    Text("Sprite Fright (2021) · Blender Studio", color = Pale)
                    Text("CC BY 4.0 · https://creativecommons.org/licenses/by/4.0/ · برای دوبله، دوبله آنلاین را روشن کنید.", color = Muted, fontSize = 10.sp)
                    TextButton(onClick = {
                        onPlayMovie(MovieItem("Sprite Fright", "https://upload.wikimedia.org/wikipedia/commons/7/76/Sprite_Fright_-_Blender_Open_Movie-full_movie.webm", category))
                    }) { Text("پخش داخل برنامه", color = Gold) }
                }
                Text("آرشیو آنلاین قابل پخش · Internet Archive · سقف ۵۰۰۰ نتیجه", color = Gold, fontWeight = FontWeight.Bold)
                Text("فقط رکوردهای دارای مجوز Public Domain Mark یا CC0 و فایل MP4 عمومی نمایش داده می‌شوند. عدد ۵۰۰۰ سقف جست‌وجو است، نه تضمین تعداد فیلم واجد شرایط؛ مجوز و فایل هنگام پخش دوباره بررسی می‌شوند.", color = Muted, fontSize = 8.sp)
                Text(archiveStatus, color = Muted, fontSize = 11.sp)
                archiveFiltered.forEach { (name, id) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF0B5363)).padding(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(
                            model = "https://archive.org/services/img/$id",
                            contentDescription = "پوستر $name",
                            modifier = Modifier.width(48.dp).height(68.dp).clip(RoundedCornerShape(5.dp)),
                            contentScale = ContentScale.Crop
                        )
                        Text(name, color = Pale, modifier = Modifier.weight(1f).padding(horizontal = 6.dp), maxLines = 3, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = {
                            runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://archive.org/details/$id"))) }
                        }) { Text("منبع", color = Muted, fontSize = 10.sp) }
                        TextButton(enabled = !archiveBusy, onClick = {
                            archiveBusy = true
                            archiveStatus = "در حال دریافت لینک پخش…"
                            scope.launch {
                                try {
                                    val uri = withContext(Dispatchers.IO) { archiveVideo(id) }
                                    onPlayMovie(MovieItem(name, uri, category))
                                    archiveStatus = "لینک دریافت شد؛ پخش را بررسی کنید."
                                } catch (e: Exception) { archiveStatus = "لینک قابل پخش پیدا نشد یا اتصال ناموفق بود." }
                                finally { archiveBusy = false }
                            }
                        }) { Text("پخش", color = Gold) }
                    }
                }
                Divider(modifier = Modifier.padding(vertical = 8.dp))
                Divider(color = Crystal.copy(alpha = .4f), modifier = Modifier.padding(vertical = 8.dp))
                Text("فیلم‌ها و لینک‌های اضافه‌شده توسط شما", color = Gold, fontWeight = FontWeight.Bold)
                if (filtered.isEmpty()) Text("هنوز فایل یا لینک پخشی به این بخش اضافه نشده است.", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(8.dp))
                filtered.forEach { item ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(9.dp)).background(Color(0xFF0B5363)).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(item.title, color = Pale, modifier = Modifier.weight(1f), maxLines = 2)
                        TextButton(onClick = { onPlayMovie(item) }) { Text("پخش", color = Gold) }
                        IconButton(onClick = { onDeleteMovie(item) }) { Icon(Icons.Default.Delete, "حذف", tint = Color(0xFFFF8A8A)) }
                    }
                }
            }
            Column(Modifier.weight(80f).fillMaxHeight()) {
                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(Color.Black)) {
                    PlayerSurface(player, Modifier.fillMaxSize())
                    IconButton(onClick = { onPlayerFullscreenChange(true) }, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                        Icon(Icons.Default.Fullscreen, contentDescription = "بزرگ‌نمایی پنجره پخش", tint = Gold)
                    }
                    if (showSubtitles && caption.isNotBlank()) Text(caption, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp).background(Color(0xCC160A2B)).padding(6.dp))
                }

            }
        }
        }
    }
}

@Composable private fun ToolsPanel(
    offline:Boolean, onOffline:(Boolean)->Unit, modifier: Modifier = Modifier,
    onBack:()->Unit, onPickFile:()->Unit, onPickFolder:()->Unit,
    url:String, onUrlChange:(String)->Unit, onImportUrl:()->Unit, loading:Boolean,
    savedPlaylists:List<SavedPlaylist>, onLoadPlaylist:(SavedPlaylist)->Unit, onDeletePlaylist:(SavedPlaylist)->Unit,
    categories:List<String>, selectedCategory:String, onSelectCategory:(String)->Unit,
    onAddCategory:(String)->Unit, onDeleteCategory:(String)->Unit,
    volume:Float, onVolumeChange:(Float)->Unit,
    onlineDubVolume:Float, onOnlineDubVolumeChange:(Float)->Unit,
    playOriginalDuringDub:Boolean, onPlayOriginalDuringDubChange:(Boolean)->Unit,
    onDubbingPlaybackChange:(Boolean)->Unit,
    geminiEnabled:Boolean, onGeminiToggle:(Boolean)->Unit,
    onGeminiStateChange:(Boolean, Boolean, String)->Unit,
    onGeminiTranscript:(String, String)->Unit = { _, _ -> }
) {
    var newCategory by remember { mutableStateOf("") }
    Column(modifier.fillMaxSize().shadow(18.dp, RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp)).background(Brush.linearGradient(listOf(Color(0xEE0A7182), Color(0xEE07576B), Color(0xF0063545))))
        .border(1.5.dp, Color(0xFFFFD978).copy(alpha=.95f), RoundedCornerShape(20.dp)).padding(12.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("ابزارها و تنظیمات", color=Gold, fontSize=19.sp, fontWeight=FontWeight.Bold, modifier=Modifier.weight(1f))
            OutlinedButton(onClick=onBack) { Icon(Icons.Default.ArrowBack, null); Text("بازگشت") }
        }
        Spacer(Modifier.height(6.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(8.dp)) {
            run {
                SafaUpdater()
                Text("مدیریت فهرست‌های M3U", color=Gold, fontWeight=FontWeight.Bold)
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick=onPickFile, modifier=Modifier.weight(1f)) { Text("افزودن فایل M3U") }
                    OutlinedButton(onClick=onPickFolder, modifier=Modifier.weight(1f)) { Text("افزودن پوشه") }
                }
                OutlinedTextField(value=url,onValueChange=onUrlChange,modifier=Modifier.fillMaxWidth(),singleLine=true,
                    placeholder={Text("نشانی اینترنتی M3U / M3U8")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri),colors=fieldColors())
                Button(onClick=onImportUrl,enabled=!loading,modifier=Modifier.fillMaxWidth()) { Text(if(loading) "در حال دریافت…" else "افزودن از نشانی اینترنتی") }
                Text("فهرست‌های ذخیره‌شده", color=Gold, fontWeight=FontWeight.Bold, fontSize=14.sp)
                if (savedPlaylists.isEmpty()) Text("هنوز فهرست M3U ذخیره نشده است.", color=Muted, fontSize=13.sp)
                savedPlaylists.forEach { item ->
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable { onLoadPlaylist(item) }.padding(vertical=3.dp)) {
                            Text(item.name, color=Pale, fontSize=13.sp, maxLines=1)
                            Text(item.address, color=Muted, fontSize=13.sp, maxLines=1)
                        }
                        IconButton(onClick={onLoadPlaylist(item)}) { Icon(Icons.Default.PlayArrow, "بارگذاری", tint=Gold) }
                        IconButton(onClick={onDeletePlaylist(item)}) { Icon(Icons.Default.Delete, "حذف", tint=Gold) }
                    }
                }
                Text("گروه مقصد برای شبکه‌های جدید",color=Gold,fontSize=13.sp)
                Row(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    (listOf("همه")+categories).forEach { group ->
                        FilterChip(selected=selectedCategory==group,onClick={onSelectCategory(group)},label={Text(group,fontSize=13.sp)})
                    }
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    OutlinedTextField(value=newCategory,onValueChange={newCategory=it},modifier=Modifier.weight(1f),singleLine=true,
                        placeholder={Text("نام پوشه جدید مثل آسیا")},colors=fieldColors())
                    Button(onClick={onAddCategory(newCategory);newCategory=""}) { Text("افزودن") }
                }
                categories.forEach { group ->
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("پوشه $group",color=Gold,modifier=Modifier.weight(1f),fontSize=13.sp)
                        IconButton(onClick={onDeleteCategory(group)}) { Icon(Icons.Default.Delete,null,tint=Gold) }
                    }
                }
            }
            run {
                Divider(color=Gold.copy(alpha=.6f))
                Text("اتصال دوبله و زبان",color=Gold,fontWeight=FontWeight.Bold)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("دوبله آفلاین از صدای داخلی شبکه",color=Gold,modifier=Modifier.weight(1f), fontSize=13.sp)
                    Switch(checked=offline,onCheckedChange=onOffline)
                }
                Text("زبان خروجی دوبله: فارسی", color=Gold, fontSize=13.sp)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("پخش صدای اصلی هنگام دوبله",color=Gold,modifier=Modifier.weight(1f),fontSize=13.sp)
                    Switch(checked=playOriginalDuringDub,onCheckedChange=onPlayOriginalDuringDubChange)
                }
                Text("میزان صدای شبکه اصلی (قابل تنظیم هنگام دوبله)",color=Gold,fontSize=13.sp)
                Slider(value=volume,onValueChange=onVolumeChange)
                Text("میزان صدای دوبله فارسی آنلاین",color=Gold,fontSize=13.sp)
                Slider(value=onlineDubVolume,onValueChange=onOnlineDubVolumeChange)
                Text("صدای دوبله آنلاین از الگوی صدای گوینده اصلی پیروی می‌کند؛ انتخاب اجباری مرد/زن در مدل ترجمه زنده با کلید API پشتیبانی نمی‌شود.",color=Gold,fontSize=12.sp)
            }
            run {
                Divider(color=Gold.copy(alpha=.6f))
                Text("موتورهای آفلاین، تشخیص گفتار و دانلود زبان‌ها",color=Gold,fontWeight=FontWeight.Bold)
                OfflineLanguageTools(
                    offlineDub = offline,
                    onOfflineDubChange = onOffline,
                    onDubbingPlaybackChange = onDubbingPlaybackChange,
                    geminiEnabled = geminiEnabled,
                    onGeminiToggle = onGeminiToggle,
                    onGeminiStateChange = onGeminiStateChange,
                    onGeminiTranscript = onGeminiTranscript,
                    onlineDubVolume = onlineDubVolume,
                )
            }
        }
    }
}

private fun readSavedPlaylists(context: android.content.Context): List<SavedPlaylist> {
    return try {
        val raw = context.getSharedPreferences("safa_playlists", android.content.Context.MODE_PRIVATE).getString("items", "[]") ?: "[]"
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index) ?: return@mapNotNull null
            val name = obj.optString("name"); val address = obj.optString("address")
            if (name.isNotBlank() && address.isNotBlank()) SavedPlaylist(name, address) else null
        }
    } catch (_: Exception) { emptyList() }
}

private fun writeSavedPlaylists(context: android.content.Context, items: List<SavedPlaylist>) {
    val array = JSONArray()
    items.forEach { array.put(JSONObject().put("name", it.name).put("address", it.address)) }
    context.getSharedPreferences("safa_playlists", android.content.Context.MODE_PRIVATE)
        .edit().putString("items", array.toString()).apply()
}

private object M3uParser {
    private const val MAX_PLAYLIST_BYTES = 32L * 1024L * 1024L

    fun fromUrl(address: String): List<TvChannel> {
        require(address.startsWith("http://", true) || address.startsWith("https://", true)) {
            "آدرس باید با http یا https شروع شود."
        }
        var last: Exception? = null
        for (attempt in 0 until 3) {
            var connection: HttpURLConnection? = null
            try {
                val c = (URL(address).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 60_000
                    readTimeout = 90_000
                    instanceFollowRedirects = true
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "SAFA-TV/1.3 (Android)")
                    setRequestProperty("Accept", "application/vnd.apple.mpegurl, audio/x-mpegurl, */*")
                    setRequestProperty("Cache-Control", "no-cache")
                }
                connection = c
                c.connect()
                val code = c.responseCode
                if (code !in 200..299) throw IllegalStateException("سرور فهرست پاسخ $code داد")
                val length = c.contentLengthLong
                if (length > MAX_PLAYLIST_BYTES) throw IllegalStateException("حجم فهرست M3U بیش از حد مجاز است.")
                return c.inputStream.bufferedReader(Charsets.UTF_8).use { reader -> parse(reader, address) }
            } catch (e: Exception) {
                last = e
                if (attempt < 2) Thread.sleep(1000L * (attempt + 1))
            } finally { connection?.disconnect() }
        }
        throw IllegalStateException("دریافت M3U پس از ۳ تلاش ناموفق بود: ${last?.localizedMessage ?: "خطای شبکه"}", last)
    }

    fun fromUri(context: android.content.Context, uri: Uri): List<TvChannel> =
        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { parse(it, uri.toString()) }
            ?: throw IllegalStateException("فایل قابل خواندن نیست")

    private fun parse(reader: java.io.BufferedReader, source: String): List<TvChannel> {
        val out = mutableListOf<TvChannel>()
        var name = "شبکه"
        var logo: String? = null
        var lineCount = 0
        while (true) {
            val raw = reader.readLine() ?: break
            lineCount++
            if (lineCount > 500_000) throw IllegalStateException("تعداد خطوط فهرست بیش از حد مجاز است.")
            val line = raw.trim().removePrefix("\uFEFF")
            when {
                line.startsWith("#EXTINF", true) -> {
                    name = line.substringAfterLast(',').trim().ifBlank { "شبکه" }
                    logo = Regex("""tvg-logo="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                }
                line.isNotBlank() && !line.startsWith("#") -> {
                    val stream = if (line.startsWith("http://", true) || line.startsWith("https://", true)) line
                    else try { URL(URL(source), line).toString() } catch (_: Exception) { line }
                    out += TvChannel(name, stream, logo, source)
                    name = "شبکه"; logo = null
                }
            }
        }
        if (out.isEmpty()) throw IllegalStateException("هیچ نشانی شبکه‌ای در فهرست M3U پیدا نشد.")
        return out
    }
}
