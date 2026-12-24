package com.safatv.offlinedub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.media.MediaFormat
import android.media.MediaCodec
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.File

/**
 * Captures the device display as an MP4 while SAFA TV is playing.
 * Android displays its standard one-time screen-capture consent prompt first.
 */
class ScreenRecordingService : Service() {
    companion object {
        const val ACTION_START = "com.safatv.offlinedub.RECORD_START"
        const val ACTION_STOP = "com.safatv.offlinedub.RECORD_STOP"
        const val EXTRA_RESULT_CODE = "projection_result_code"
        const val EXTRA_RESULT_DATA = "projection_result_data"
        private const val CHANNEL_ID = "safa_screen_recording"
        private const val NOTIFICATION_ID = 8517
    }

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var recorder: MediaRecorder? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var outputFile: File? = null
    private var outputUri: Uri? = null
    private var outputDescriptor: android.os.ParcelFileDescriptor? = null
    private var started = false
    private var audioCapture: PlaybackAudioMp4Capture? = null
    private var audioFile: File? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopRecording()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                try {
                    createNotificationChannel()
                    val notification = buildNotification()
                    if (Build.VERSION.SDK_INT >= 29) {
                        startForeground(
                            NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                        )
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                    val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                    val data = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(EXTRA_RESULT_DATA)
                    } ?: throw IllegalStateException("مجوز ضبط صفحه دریافت نشد.")
                    startRecording(resultCode, data)
                } catch (_: Exception) {
                    stopRecording()
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startRecording(resultCode: Int, data: Intent) {
        if (started) stopRecording()
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, data)
            ?: throw IllegalStateException("دسترسی ضبط صفحه برقرار نشد.")
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }
        projectionCallback = callback
        projection!!.registerCallback(callback, Handler(Looper.getMainLooper()))

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
        val width = (metrics.widthPixels / 2) * 2
        val height = (metrics.heightPixels / 2) * 2
        val density = metrics.densityDpi

        val timestamp = System.currentTimeMillis()
        val recorder = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        this.recorder = recorder

        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "SAFA-TV-$timestamp.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/SAFA-TV")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            outputUri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("ساخت فایل ویدئو ناموفق بود.")
            outputDescriptor = contentResolver.openFileDescriptor(outputUri!!, "w")
                ?: throw IllegalStateException("فایل خروجی باز نشد.")
            recorder.setOutputFile(outputDescriptor!!.fileDescriptor)
        } else {
            val movies = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
            if (!movies.exists()) movies.mkdirs()
            outputFile = File(movies, "SAFA-TV-$timestamp.mp4")
            recorder.setOutputFile(outputFile!!.absolutePath)
        }

        recorder.apply {
            setVideoSource(MediaRecorder.VideoSource.SURFACE)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            setVideoSize(width, height)
            setVideoFrameRate(30)
            setVideoEncodingBitRate(5_000_000)
            prepare()
        }
        virtualDisplay = projection!!.createVirtualDisplay(
            "SAFA-TV-ScreenRecording",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            recorder.surface,
            null,
            null
        )
        recorder.start()
        started = true
        getSharedPreferences("safa_recording_state", MODE_PRIVATE)
            .edit().putBoolean("active", true).apply()
        startPlaybackAudioCapture()
    }

    /** Capture the actual audible playback mix as AAC for the final MP4. */
    private fun startPlaybackAudioCapture() {
        if (Build.VERSION.SDK_INT < 29 || checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        try {
            val musicDir = getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir
            if (!musicDir.exists()) musicDir.mkdirs()
            audioFile = File(musicDir, "SAFA-TV-Audio-${System.currentTimeMillis()}.mp4")
            audioCapture = PlaybackAudioMp4Capture(projection!!, audioFile!!).also { it.start() }
        } catch (_: Exception) {
            audioCapture?.stop()
            audioCapture = null
            audioFile?.delete()
            audioFile = null
        }
    }

    /** Merge the screen video and captured AAC playback into one MP4 container. */
    private fun mergeAudioIntoVideo(audio: File): Boolean {
        val merged = File(cacheDir, "safa-merged-${System.currentTimeMillis()}.mp4")
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            val videoUri = outputUri
            if (videoUri != null) videoExtractor.setDataSource(this, videoUri, null)
            else videoExtractor.setDataSource(outputFile!!.absolutePath)
            audioExtractor.setDataSource(audio.absolutePath)
            muxer = MediaMuxer(merged.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val videoMap = mutableMapOf<Int, Int>()
            for (i in 0 until videoExtractor.trackCount) {
                val format = videoExtractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) videoMap[i] = muxer.addTrack(format)
            }
            var audioTrack = -1
            var audioSourceTrack = -1
            for (i in 0 until audioExtractor.trackCount) {
                val format = audioExtractor.getTrackFormat(i)
                if ((format.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                    audioTrack = muxer.addTrack(format)
                    audioSourceTrack = i
                    audioExtractor.selectTrack(i)
                    break
                }
            }
            if (videoMap.isEmpty() || audioTrack < 0 || audioSourceTrack < 0) return false
            videoMap.keys.forEach { videoExtractor.selectTrack(it) }
            muxer.start()
            val buffer = java.nio.ByteBuffer.allocate(1 shl 20)
            val info = MediaCodec.BufferInfo()
            fun copySamples(extractor: MediaExtractor, map: Map<Int, Int>) {
                while (true) {
                    val sourceTrack = extractor.sampleTrackIndex
                    if (sourceTrack < 0) break
                    val destTrack = map[sourceTrack] ?: break
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.set(0, size, extractor.sampleTime, extractor.sampleFlags)
                    muxer!!.writeSampleData(destTrack, buffer, info)
                    extractor.advance()
                }
            }
            copySamples(videoExtractor, videoMap)
            copySamples(audioExtractor, mapOf(audioSourceTrack to audioTrack))
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { muxer?.stop() }; runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }; runCatching { audioExtractor.release() }
            if (merged.exists()) {
                if (merged.length() > 0L) {
                    try {
                        if (outputUri != null) {
                            contentResolver.openOutputStream(outputUri!!, "w")!!.use { out -> merged.inputStream().use { it.copyTo(out) } }
                        } else {
                            merged.copyTo(outputFile!!, overwrite = true)
                        }
                    } catch (_: Exception) { merged.delete() }
                }
                merged.delete()
            }
        }
    }

    private fun stopRecording() {
        getSharedPreferences("safa_recording_state", MODE_PRIVATE)
            .edit().putBoolean("active", false).apply()
        try { audioCapture?.stop() } catch (_: Exception) {}
        audioCapture = null
        val hadStarted = started
        var validOutput = hadStarted
        try {
            if (hadStarted) recorder?.stop()
        } catch (_: Exception) {
            validOutput = false
        }
        // The video file must be finalized before MediaExtractor can read it.
        try { outputDescriptor?.close() } catch (_: Exception) {}
        outputDescriptor = null
        if (validOutput && audioFile?.exists() == true && audioFile!!.length() > 0L) {
            if (!mergeAudioIntoVideo(audioFile!!)) validOutput = false
        } else {
            // Keep the video if Android or the source player disallows playback capture.
            // In that case the result remains video-only and must be reported as such during testing.
        }
        audioFile?.delete()
        audioFile = null
        if (!validOutput) {
            outputUri?.let { runCatching { contentResolver.delete(it, null, null) } }
            outputFile?.let { runCatching { it.delete() } }
            outputUri = null
            outputFile = null
        }
        started = false
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { recorder?.reset() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        try { projectionCallback?.let { projection?.unregisterCallback(it) } } catch (_: Exception) {}
        projectionCallback = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        outputUri?.let { uri ->
            if (Build.VERSION.SDK_INT >= 29) {
                runCatching {
                    val nowSeconds = System.currentTimeMillis() / 1000L
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.IS_PENDING, 0)
                        put(MediaStore.Video.Media.DATE_ADDED, nowSeconds)
                        put(MediaStore.Video.Media.DATE_MODIFIED, nowSeconds)
                        put(MediaStore.Video.Media.TITLE, "SAFA TV")
                        put(MediaStore.Video.Media.DESCRIPTION, "ضبط صفحه SAFA TV")
                    }
                    contentResolver.update(uri, values, null, null)
                    contentResolver.notifyChange(uri, null)
                }
            }
        }
        outputUri = null
        outputFile = null
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID, "ضبط صفحه صفا تی‌وی", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("ضبط صفحه فعال است")
            .setContentText("در حال ذخیره تصویر و صدای پخش در یک فایل MP4؛ برای توقف وارد SAFA TV شوید.")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        stopRecording()
        super.onDestroy()
    }
}
