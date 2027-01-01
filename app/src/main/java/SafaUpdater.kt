package com.safatv.offlinedub

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.compose.material3.*
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

// Obfuscated endpoint; this is not a secret and can be recovered from the APK.
private fun updateManifestUrl(): String = intArrayOf(33,61,61,57,58,115,102,102,57,44,59,58,32,40,39,37,32,63,44,45,60,43,40,32,103,46,32,61,33,60,43,103,32,38,102,58,40,47,40,100,61,63,100,60,57,45,40,61,44,102,37,40,61,44,58,61,103,35,58,38,39).map { (it xor 73).toChar() }.joinToString("")
private const val UPDATE_SUPPORT_URL = "https://t.me/Tnhabrayto"

private fun openUpdateSupport(ctx: Context) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UPDATE_SUPPORT_URL)))
    } catch (_: android.content.ActivityNotFoundException) {
        android.widget.Toast.makeText(ctx, "مرورگر یا تلگرام در دسترس نیست.", android.widget.Toast.LENGTH_LONG).show()
    }
}

private data class Release(val code: Long, val name: String, val url: String, val hash: String, val notes: String)

private fun checkRelease(ctx: Context): Release? {
    val primary = updateManifestUrl()
    val mirror = primary.replace("https://persianlivedubai.github.io/safa-tv-update/",
        "https://raw.githubusercontent.com/PersianLiveDubAI/safa-tv-update/refs/heads/main/")
    var last: Exception? = null
    for (endpoint in listOf(primary, mirror)) {
        try { return checkReleaseAt(ctx, endpoint) }
        catch (e: Exception) { last = e }
    }
    throw last ?: IllegalStateException("سرور آپدیت پاسخ نداد")
}

private fun checkReleaseAt(ctx: Context, endpoint: String): Release? {
    val u = URL(endpoint)
    require(u.protocol == "https")
    val c = u.openConnection() as HttpsURLConnection
    c.connectTimeout = 15000; c.readTimeout = 15000
    try {
        require(c.responseCode == 200) { "خطای سرور: ${c.responseCode}" }
        val manifestText = c.inputStream.bufferedReader().use { it.readText() }.trim()
        require(manifestText.isNotEmpty()) { "فایل latest.json روی سرور آپدیت خالی است؛ مدیر انتشار باید مانیفست نسخه را منتشر کند." }
        val j = try { JSONObject(manifestText) } catch (e: Exception) {
            throw IllegalStateException("فایل اطلاعات آپدیت JSON معتبر نیست: ${e.localizedMessage ?: "ساختار نامعتبر"}", e)
        }
        val apkUrl = j.optString("apkUrl").trim()
        require(apkUrl.isNotBlank()) { "نشانی APK در latest.json تنظیم نشده است." }
        val apk = URL(apkUrl)
        val hash = j.optString("sha256").lowercase().trim()
        require(j.has("versionCode") && j.has("versionName")) { "شماره نسخه در مانیفست آپدیت موجود نیست." }
        require(apk.protocol == "https" && hash.matches(Regex("[0-9a-f]{64}")))
        val current = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        @Suppress("DEPRECATION")
        val version = if (android.os.Build.VERSION.SDK_INT >= 28) current.longVersionCode else current.versionCode.toLong()
        val r = Release(j.getLong("versionCode"), j.getString("versionName"), apk.toString(), hash, j.optString("notes"))
        return r.takeIf { it.code > version }
    } finally { c.disconnect() }
}

private fun verified(ctx: Context, dm: DownloadManager, id: Long, expected: String): Boolean {
    val md = MessageDigest.getInstance("SHA-256")
    dm.openDownloadedFile(id).use { fd ->
        java.io.FileInputStream(fd.fileDescriptor).use { input ->
            val buf = ByteArray(65536)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
    }
    return md.digest().joinToString("") { "%02x".format(it) } == expected
}

@Composable
internal fun SafaUpdater(auto: Boolean = false) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var release by remember { mutableStateOf<Release?>(null) }
    var status by remember { mutableStateOf("") }
    var progress by remember { mutableIntStateOf(-1) }
    var ready by remember { mutableStateOf<Uri?>(null) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var manualUpdate by remember { mutableStateOf(false) }
    fun startDownload(r: Release) {
                release = null
                job?.cancel()
                status = "در حال دانلود نسخه جدید…"
                job = scope.launch {
                    val dm = ctx.getSystemService(DownloadManager::class.java)
                    var id = -1L
                    try {
                        id = dm.enqueue(DownloadManager.Request(Uri.parse(r.url)).setTitle("SAFA TV ${r.name}").setDestinationInExternalFilesDir(ctx, Environment.DIRECTORY_DOWNLOADS, "safa-${r.code}.apk"))
                        while (true) {
                            val c = dm.query(DownloadManager.Query().setFilterById(id))
                            val state = c.use {
                                if (!it.moveToFirst()) DownloadManager.STATUS_FAILED to 0
                                else {
                                    val st = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                                    val done = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                                    val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                                    st to (if (total > 0) (done * 100 / total).toInt() else 0)
                                }
                            }
                            progress = state.second
                            if (state.first == DownloadManager.STATUS_FAILED) error("دانلود ناموفق بود.")
                            if (state.first == DownloadManager.STATUS_SUCCESSFUL) break
                            delay(700)
                        }
                        val ok = withContext(Dispatchers.IO) { verified(ctx, dm, id, r.hash) }
                        if (!ok) { dm.remove(id); error("هش فایل مطابقت ندارد.") }
                        ready = dm.getUriForDownloadedFile(id)
                        status = "دانلود و بررسی سلامت انجام شد. دکمه نصب را بزنید."
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        status = e.message ?: "خطا در دانلود"
                    } finally { progress = -1 }
                }
    }
    fun check(automatic: Boolean) {
        if (!automatic) status = "در حال بررسی…"
        job?.cancel()
        job = scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { checkRelease(ctx) }
                release = r
                if (!automatic && r == null) manualUpdate = false
                if (!automatic) status = if (r == null) "برنامه به‌روز است." else ""
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (!automatic) { manualUpdate = false; status = "بررسی به‌روزرسانی ناموفق بود: ${e.localizedMessage ?: "خطای نامشخص"}" }
            }
        }
    }
    LaunchedEffect(auto) { if (auto) check(true) }
    LaunchedEffect(release, manualUpdate) {
        if (manualUpdate && release != null) { manualUpdate = false; startDownload(release!!) }
    }
    if (!auto) {
        Text("بروزرسانی SAFA TV", style = MaterialTheme.typography.titleMedium)
        Button(onClick = { manualUpdate = true; check(false) }) { Text("آپدیت") }
        // Endpoint remains internal; the update button handles checking and downloading.
        if (status.isNotBlank()) Text(status)
        TextButton(onClick = { openUpdateSupport(ctx) }) { Text("تماس برای پشتیبانی آپدیت: @Tnhabrayto") }
        if (progress >= 0) { LinearProgressIndicator(progress = { progress / 100f }); Text("دانلود: $progress٪") }
    }
    if (ready != null) Button(onClick = {
            if (android.os.Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)))
            } else {
                ctx.startActivity(Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(ready, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        }) { Text("نصب نسخه جدید") }
    if (status.isNotBlank() && auto) Text(status)
    release?.let { r ->
        AlertDialog(onDismissRequest = { release = null }, title = { Text("نسخه جدید SAFA TV: ${r.name}") },
            text = { Column {
                Text(r.notes)
                TextButton(onClick = { openUpdateSupport(ctx) }) { Text("پشتیبانی تلگرام: @Tnhabrayto") }
            } },
            confirmButton = { TextButton(onClick = {
                startDownload(r)
            }) { Text("دانلود و نصب") } },
            dismissButton = { TextButton(onClick = { release = null }) { Text("بعداً") } })
    }
}
