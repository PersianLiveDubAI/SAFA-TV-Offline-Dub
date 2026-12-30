package com.safatv.offlinedub

import android.content.Context
import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Fully local speaker turn segmentation. Models are downloaded once and then
 * inference runs on-device. Gender is an acoustic pitch estimate, not identity
 * or a guaranteed biological classification; ambiguous voices remain UNKNOWN.
 */
internal class SpeakerDiarizationEngine(context: Context) {
    data class SpeakerTurn(
        val speakerId: Int,
        val startSeconds: Float,
        val endSeconds: Float,
        val confidence: Float,
        val voiceClass: VoiceClass
    )
    enum class VoiceClass { MALE, FEMALE, UNKNOWN }

    private val root = File(context.filesDir, MODEL_DIR)
    private val segmentation = File(root, "segmentation/model.onnx")
    private val embedding = File(root, "speaker-embedding.onnx")

    fun isInstalled(): Boolean = segmentation.length() > 1_000_000 && embedding.length() > 10_000_000

    fun process(samples: FloatArray, sampleRate: Int = 16_000): List<SpeakerTurn> {
        check(isInstalled()) { "مدل تشخیص هویت گوینده نصب نشده است." }
        require(sampleRate == 16_000) { "موتور تشخیص گوینده به صدای ۱۶ کیلوهرتز نیاز دارد." }
        require(samples.size >= sampleRate * 2) { "برای تشخیص گوینده حداقل دو ثانیه گفتار لازم است." }

        val pyannote = OfflineSpeakerSegmentationPyannoteModelConfig.builder()
            .setModel(segmentation.absolutePath)
            .setWindowShiftRatio(0.1f)
            .build()
        val segmentationConfig = OfflineSpeakerSegmentationModelConfig.builder()
            .setPyannote(pyannote)
            .setDebug(false)
            .build()
        val embeddingConfig = SpeakerEmbeddingExtractorConfig.builder()
            .setModel(embedding.absolutePath)
            .setDebug(false)
            .build()
        val clustering = FastClusteringConfig.builder()
            .setNumClusters(-1)
            .setThreshold(0.5f)
            .setComputeConfidence(true)
            .build()
        val config = OfflineSpeakerDiarizationConfig.builder()
            .setSegmentation(segmentationConfig)
            .setEmbedding(embeddingConfig)
            .setClustering(clustering)
            .setMinDurationOn(0.2f)
            .setMinDurationOff(0.35f)
            .build()

        val diarizer = OfflineSpeakerDiarization(config)
        try {
            check(diarizer.sampleRate == sampleRate) { "نرخ نمونه‌برداری مدل تشخیص گوینده با صدای ورودی هماهنگ نیست." }
            return diarizer.process(samples).map { segment ->
                val start = segment.start
                val end = segment.end
                val from = (start * sampleRate).toInt().coerceIn(0, samples.size)
                val to = (end * sampleRate).toInt().coerceIn(from, samples.size)
                SpeakerTurn(
                    speakerId = segment.speaker,
                    startSeconds = start,
                    endSeconds = end,
                    confidence = segment.confidence,
                    voiceClass = estimateVoiceClass(samples, from, to, sampleRate)
                )
            }
        } finally {
            diarizer.release()
        }
    }

    companion object {
        const val MODEL_DIR = "safa-speaker-diarization-v1"
        const val SEGMENTATION_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-segmentation-models/sherpa-onnx-pyannote-segmentation-3-0.tar.bz2"
        const val EMBEDDING_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx"

        /** Median-of-frames autocorrelation; deliberately conservative. */
        fun estimateVoiceClass(audio: FloatArray, from: Int, to: Int, sampleRate: Int): VoiceClass {
            if (to - from < sampleRate / 2) return VoiceClass.UNKNOWN
            val estimates = ArrayList<Float>()
            val frame = (sampleRate * 0.04f).toInt()
            val hop = (sampleRate * 0.02f).toInt()
            var offset = from
            while (offset + frame < to && estimates.size < 120) {
                val f0 = estimateF0(audio, offset, frame, sampleRate)
                if (f0 in 65f..350f) estimates += f0
                offset += hop
            }
            if (estimates.size < 5) return VoiceClass.UNKNOWN
            estimates.sort()
            val median = estimates[estimates.size / 2]
            return when {
                median < 145f -> VoiceClass.MALE
                median > 185f -> VoiceClass.FEMALE
                else -> VoiceClass.UNKNOWN
            }
        }

        private fun estimateF0(audio: FloatArray, offset: Int, size: Int, sampleRate: Int): Float {
            val minLag = (sampleRate / 350f).toInt().coerceAtLeast(1)
            val maxLag = (sampleRate / 65f).toInt().coerceAtMost(size / 2)
            var bestLag = 0
            var best = 0.0
            for (lag in minLag..maxLag) {
                var correlation = 0.0
                var energyA = 0.0
                var energyB = 0.0
                val limit = size - lag
                var i = 0
                while (i < limit) {
                    val a = audio[offset + i].toDouble()
                    val b = audio[offset + i + lag].toDouble()
                    correlation += a * b
                    energyA += a * a
                    energyB += b * b
                    i += 2
                }
                val normalized = correlation / sqrt((energyA * energyB).coerceAtLeast(1e-12))
                if (normalized > best) { best = normalized; bestLag = lag }
            }
            return if (best > 0.30 && bestLag > 0) sampleRate.toFloat() / bestLag else 0f
        }
    }
}
