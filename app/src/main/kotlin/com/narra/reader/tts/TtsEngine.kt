package com.narra.reader.tts

import android.content.Context
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig

data class Voice(val id: Int, val name: String, val description: String)

/**
 * On-device neural voice (Supertonic 3 running through sherpa-onnx).
 * The model ships inside the app, so nothing is downloaded and nothing leaves the phone.
 * All calls must come from a single thread.
 */
class TtsEngine(private val context: Context) {
    private var tts: OfflineTts? = null

    var sampleRate: Int = 44100
        private set

    fun ensureLoaded() {
        if (tts != null) return
        val dir = "tts"
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                supertonic = OfflineTtsSupertonicModelConfig(
                    durationPredictor = "$dir/duration_predictor.int8.onnx",
                    textEncoder = "$dir/text_encoder.int8.onnx",
                    vectorEstimator = "$dir/vector_estimator.int8.onnx",
                    vocoder = "$dir/vocoder.int8.onnx",
                    ttsJson = "$dir/tts.json",
                    unicodeIndexer = "$dir/unicode_indexer.bin",
                    voiceStyle = "$dir/voice.bin"
                ),
                numThreads = threads,
                debug = false,
                provider = "cpu"
            )
        )
        val engine = OfflineTts(assetManager = context.assets, config = config)
        sampleRate = engine.sampleRate()
        tts = engine
    }

    /** Returns 16-bit mono PCM at [sampleRate]. */
    fun synthesize(text: String, lang: String, voice: Int, speed: Float): ShortArray {
        val engine = tts ?: throw IllegalStateException("Voice engine not loaded")
        val config = GenerationConfig(
            sid = voice.coerceIn(0, VOICES.size - 1),
            speed = speed,
            numSteps = 5,
            extra = mapOf("lang" to lang)
        )
        val audio = engine.generateWithConfig(text, config)
        val samples = audio.samples

        // The model pads each clip with up to ~0.7 s of silence. Trim it so the pauses
        // between sentences are set by the player and stay even.
        val threshold = 0.006f
        var start = 0
        while (start < samples.size && Math.abs(samples[start]) < threshold) start++
        var end = samples.size
        while (end > start && Math.abs(samples[end - 1]) < threshold) end--
        val pad = sampleRate / 25
        start = (start - pad).coerceAtLeast(0)
        end = (end + pad).coerceAtMost(samples.size)

        val pcm = ShortArray(end - start)
        for (i in pcm.indices) {
            val v = (samples[start + i] * GAIN * 32767f).toInt()
            pcm[i] = (if (v > 32767) 32767 else if (v < -32768) -32768 else v).toShort()
        }
        return pcm
    }

    fun release() {
        tts?.release()
        tts = null
    }

    companion object {
        /** The model's output is fairly quiet; lift it without clipping. */
        private const val GAIN = 1.6f

        /** Display names for the ten built-in voice styles (five female, then five male). */
        val VOICES: List<Voice> = listOf(
            Voice(0, "Clara", "Female"),
            Voice(1, "Elena", "Female"),
            Voice(2, "Sofia", "Female"),
            Voice(3, "Lucia", "Female"),
            Voice(4, "Marta", "Female"),
            Voice(5, "Mateo", "Male"),
            Voice(6, "Diego", "Male"),
            Voice(7, "Bruno", "Male"),
            Voice(8, "Leo", "Male"),
            Voice(9, "Hugo", "Male")
        )

        val LANGUAGES: List<Pair<String, String>> = listOf("en" to "English", "es" to "Espa\u00F1ol")
    }
}
