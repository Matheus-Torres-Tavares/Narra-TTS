package com.narra.reader.tts

import android.content.Context
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import java.io.File

data class Voice(val id: Int, val name: String, val description: String)

/**
 * On-device neural voices running through sherpa-onnx. Two engines ship inside the app:
 *  - Kokoro: the most natural sounding, but heavier on the phone's processor.
 *  - Supertonic: lighter and faster, for phones where Kokoro cannot keep up.
 * Nothing is downloaded and nothing leaves the phone. All calls must come from one thread.
 */
class TtsEngine(private val context: Context) {
    private var tts: OfflineTts? = null
    private var loadedKey: String? = null
    private var loadedEngine: String = KOKORO

    var sampleRate: Int = 24000
        private set

    fun ensureLoaded(engine: String, lang: String) {
        // Kokoro's pronunciation front end is set up per language; Supertonic handles both.
        val key = if (engine == SUPERTONIC) SUPERTONIC else "$KOKORO-$lang"
        if (tts != null && loadedKey == key) return
        release()
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val model = if (engine == SUPERTONIC) {
            val dir = "tts"
            OfflineTtsModelConfig(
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
        } else {
            val dir = "kokoro"
            val dataDir = prepareEspeakData()
            OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = "$dir/model.onnx",
                    voices = "$dir/voices.bin",
                    tokens = "$dir/tokens.txt",
                    dataDir = dataDir,
                    lexicon = if (lang == "en") "$dir/lexicon-us-en.txt" else "",
                    lang = lang
                ),
                numThreads = threads,
                debug = false,
                provider = "cpu"
            )
        }
        val engineInstance = OfflineTts(assetManager = context.assets, config = OfflineTtsConfig(model = model))
        sampleRate = engineInstance.sampleRate()
        tts = engineInstance
        loadedKey = key
        loadedEngine = engine
    }

    /**
     * The pronunciation data has to live in real files, so it is unpacked from the app once.
     * Returns the absolute folder path.
     */
    private fun prepareEspeakData(): String {
        val target = File(context.filesDir, "kokoro/espeak-ng-data")
        val marker = File(target, ".ready-$ESPEAK_DATA_VERSION")
        if (!marker.exists()) {
            target.deleteRecursively()
            copyAssetDir("kokoro/espeak-ng-data", target)
            marker.writeText("ok")
        }
        return target.absolutePath
    }

    private fun copyAssetDir(assetPath: String, target: File) {
        val children = context.assets.list(assetPath) ?: emptyArray()
        if (children.isEmpty()) {
            // A file (or an empty folder, which has nothing to copy).
            try {
                context.assets.open(assetPath).use { input ->
                    target.parentFile?.mkdirs()
                    target.outputStream().use { output -> input.copyTo(output) }
                }
            } catch (e: java.io.IOException) {
                // Not a readable file: ignore.
            }
            return
        }
        target.mkdirs()
        for (child in children) copyAssetDir("$assetPath/$child", File(target, child))
    }

    /** Returns 16-bit mono PCM at [sampleRate], with leading and trailing silence removed. */
    fun synthesize(text: String, lang: String, voice: Int, speed: Float): ShortArray {
        val engine = tts ?: throw IllegalStateException("Voice engine not loaded")
        val audio = if (loadedEngine == SUPERTONIC) {
            engine.generateWithConfig(
                text,
                GenerationConfig(sid = voice, speed = speed, numSteps = 5, extra = mapOf("lang" to lang))
            )
        } else {
            val speakers = engine.numSpeakers()
            engine.generate(text, if (voice in 0 until speakers) voice else 0, speed)
        }
        val samples = audio.samples
        if (samples.isEmpty()) return ShortArray(0)

        // Find where speech starts and ends by loudness in 10 ms windows, so the pauses
        // between sentences are set by the player and stay even.
        val window = (sampleRate / 100).coerceAtLeast(1)
        val windows = samples.size / window
        if (windows < 3) return toPcm(samples, 0, samples.size)
        val energy = FloatArray(windows)
        var loudest = 0f
        var peak = 0f
        for (w in 0 until windows) {
            var sum = 0f
            val base = w * window
            for (i in 0 until window) {
                val v = samples[base + i]
                sum += v * v
                val a = if (v < 0) -v else v
                if (a > peak) peak = a
            }
            val rms = Math.sqrt((sum / window).toDouble()).toFloat()
            energy[w] = rms
            if (rms > loudest) loudest = rms
        }
        val threshold = maxOf(0.004f, loudest * 0.05f)
        var first = 0
        while (first < windows && energy[first] < threshold) first++
        if (first == windows) return ShortArray(0)
        var last = windows - 1
        while (last > first && energy[last] < threshold) last--
        val pad = sampleRate * 40 / 1000
        val start = (first * window - pad).coerceAtLeast(0)
        val end = ((last + 1) * window + pad).coerceAtMost(samples.size)
        return toPcm(samples, start, end, peak)
    }

    private fun toPcm(samples: FloatArray, start: Int, end: Int, peak: Float = 0f): ShortArray {
        // The models are fairly quiet; lift them, but never into clipping.
        val gain = if (peak > 0f) minOf(MAX_GAIN, 0.95f / peak) else 1f
        val pcm = ShortArray(end - start)
        for (i in pcm.indices) {
            val v = (samples[start + i] * gain * 32767f).toInt()
            pcm[i] = (if (v > 32767) 32767 else if (v < -32768) -32768 else v).toShort()
        }
        return pcm
    }

    fun release() {
        try {
            tts?.release()
        } catch (e: Throwable) {
            // Nothing useful to do.
        }
        tts = null
        loadedKey = null
    }

    companion object {
        const val KOKORO = "kokoro"
        const val SUPERTONIC = "supertonic"
        private const val MAX_GAIN = 1.6f
        private const val ESPEAK_DATA_VERSION = 1

        val ENGINES: List<Pair<String, String>> = listOf(KOKORO to "Natural", SUPERTONIC to "Fast")
        val LANGUAGES: List<Pair<String, String>> = listOf("en" to "English", "es" to "Espa\u00F1ol")

        private val KOKORO_ENGLISH = listOf(
            Voice(3, "Heart", "Female"),
            Voice(2, "Bella", "Female"),
            Voice(6, "Nicole", "Female"),
            Voice(1, "Aoede", "Female"),
            Voice(9, "Sarah", "Female"),
            Voice(16, "Michael", "Male"),
            Voice(14, "Fenrir", "Male"),
            Voice(18, "Puck", "Male")
        )
        private val KOKORO_SPANISH = listOf(
            Voice(28, "Dora", "Female"),
            Voice(29, "Alex", "Male"),
            Voice(53, "Santa", "Male")
        )
        private val SUPERTONIC_VOICES = listOf(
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

        fun voices(engine: String, lang: String): List<Voice> = when {
            engine == SUPERTONIC -> SUPERTONIC_VOICES
            lang == "es" -> KOKORO_SPANISH
            else -> KOKORO_ENGLISH
        }

        fun voiceName(engine: String, lang: String, id: Int): String =
            voices(engine, lang).firstOrNull { it.id == id }?.name ?: "Voice"
    }
}
