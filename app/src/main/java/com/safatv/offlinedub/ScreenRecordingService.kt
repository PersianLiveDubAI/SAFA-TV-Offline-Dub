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
import android.media.AudioRecord
import android.media.AudioFormat
import android.media.AudioAttributes
import android.media.AudioPlaybackCaptureConfiguration
import java.io.FileOutputStream
import com.naman14.androidlame.AndroidLame
import com.naman14.androidlame.LameBuilder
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
    @Volatile private var audioCaptureRunning = false
    private var audioRecord: AudioRecord? = null
    private var audioThread: Thread? = null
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

    /**
     * Captures the audible app playback mix (TV + dubbed speech where Android permits
     * playback capture) and encodes it as a genuine MPEG Layer III file using LAME.
     * Android's playback-capture restrictions still apply to protected/excluded audio.
     */
    private fun startPlaybackAudioCapture() {
        if (Build.VERSION.SDK_INT < 29 || checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        try {
            val config = AudioPlaybackCaptureConfiguration.Builder(projection!!)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .addMatchingUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(48_000)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val minSize = AudioRecord.getMinBufferSize(
                48_000, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(16_384)
            val record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minSize * 2)
                .setAudioPlaybackCaptureConfig(config)
                .build()
            val musicDir = getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir
            if (!musicDir.exists()) musicDir.mkdirs()
            audioFile = File(musicDir, "SAFA-TV-Audio-${System.currentTimeMillis()}.mp3")
            val encoder = LameBuilder()
                .setInSampleRate(48_000)
                .setOutSampleRate(48_000)
                .setOutChannels(2)
                .setOutBitrate(128)
                .setQuality(5)
                .build()
            audioRecord = record
            audioCaptureRunning = true
            record.startRecording()
            audioThread = Thread({
                var successful = false
                try {
                    FileOutputStream(audioFile!!).use { out ->
                        val pcmBytes = ByteArray(minSize)
                        val mp3Bytes = ByteArray(32_768)
                        while (audioCaptureRunning) {
                            val count = record.read(pcmBytes, 0, pcmBytes.size)
                            if (count > 0) {
                                val evenCount = count - (count % 4) // complete 16-bit stereo frames only
                                val pcm = ShortArray(evenCount / 2)
                                var j = 0
                                var i = 0
                                while (i < evenCount) {
                                    val lo = pcmBytes[i].toInt() and 0xff
                                    val hi = pcmBytes[i + 1].toInt()
                                    pcm[j++] = ((hi shl 8) or lo).toShort()
                                    i += 2
                                }
                                val samplesPerChannel = pcm.size / 2
                                if (samplesPerChannel > 0) {
                                    val leftChannel = ShortArray(samplesPerChannel)
                                    val rightChannel = ShortArray(samplesPerChannel)

                                    for (sample in 0 until samplesPerChannel) {
                                        leftChannel[sample] = pcm[sample * 2]
                                        rightChannel[sample] = pcm[sample * 2 + 1]
                                    }

                                    val encoded = encoder.encode(
                                        leftChannel,
                                        rightChannel,
                                        samplesPerChannel,
                                        mp3Bytes
                                    )

                                    if (encoded > 0) {
                                        out.write(mp3Bytes, 0, encoded)
                                    }
                                }
                            } else if (count < 0) {
                                if (audioCaptureRunning) throw IllegalStateException("خطای دریافت صدای پخش: $count")
                                break
                            }
                        }
                        val flushed = encoder.flush(mp3Bytes)
                        if (flushed > 0) out.write(mp3Bytes, 0, flushed)
                        out.flush()
                    }
                    successful = audioFile?.length()?.let { it > 0L } == true
                } catch (_: Exception) {
                    runCatching { audioFile?.delete() }
                } finally {
                    runCatching { encoder.close() }
                    if (!successful) runCatching { audioFile?.delete() }
                }
            }, "Safa-MP3-Capture").apply { isDaemon = true; start() }
        } catch (_: Exception) {
            audioCaptureRunning = false
            runCatching { audioRecord?.release() }
            audioRecord = null
            runCatching { audioFile?.delete() }
            audioFile = null
        }
    }

    private fun stopRecording() {
        getSharedPreferences("safa_recording_state", MODE_PRIVATE)
            .edit().putBoolean("active", false).apply()
        audioCaptureRunning = false
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioThread?.join(1500) } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
        audioThread = null
        val hadStarted = started
        var validOutput = hadStarted
        try {
            if (hadStarted) recorder?.stop()
        } catch (_: Exception) {
            validOutput = false
        }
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
        try { outputDescriptor?.close() } catch (_: Exception) {}
        outputDescriptor = null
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
            .setContentText("در حال ذخیره ویدئوی MP4 و صدای پخش MP3؛ برای توقف وارد SAFA TV شوید.")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        stopRecording()
        super.onDestroy()
    }
}
