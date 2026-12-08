package com.jarvis.assistant.audio

import android.content.Context
import org.json.JSONArray
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lightweight 100% offline speaker voiceprint extractor & verifier.
 * Computes an L2-normalized 20-D acoustic embedding (16 log-spectral formant bands
 * + 4 pitch/spectral-shape features) over voiced frames at 16 kHz.
 */
object SpeakerVoiceprint {

    private const val PREFS = "jarvis_voiceprint"
    private const val KEY_VECTOR = "owner_embedding"
    private const val SAMPLE_RATE = 16000
    private const val FRAME_SIZE = 256
    private const val HOP_SIZE = 128
    private const val NUM_BANDS = 16
    private const val DIM = NUM_BANDS + 4

    // Center frequencies (Hz) spanning human fundamental + formants F1..F3
    private val BAND_FREQS = doubleArrayOf(
        130.0, 200.0, 280.0, 380.0,
        500.0, 650.0, 820.0, 1020.0,
        1250.0, 1520.0, 1820.0, 2150.0,
        2500.0, 2900.0, 3350.0, 3850.0
    )

    fun isEnrolled(context: Context): Boolean = load(context) != null

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_VECTOR).apply()
    }

    fun save(context: Context, embedding: FloatArray) {
        val arr = JSONArray()
        embedding.forEach { arr.put(it.toDouble()) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_VECTOR, arr.toString())
            .apply()
    }

    fun load(context: Context): FloatArray? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_VECTOR, null) ?: return null
        return try {
            val arr = JSONArray(raw)
            if (arr.length() != DIM) return null
            FloatArray(DIM) { i -> arr.getDouble(i).toFloat() }
        } catch (_: Exception) {
            null
        }
    }

    fun enrollFromSamples(context: Context, samples: List<ShortArray>): Boolean {
        val embeddings = samples.mapNotNull { extractEmbedding(it) }
        if (embeddings.isEmpty()) return false
        val mean = FloatArray(DIM)
        for (emb in embeddings) {
            for (i in 0 until DIM) mean[i] += emb[i]
        }
        val norm = normalize(mean) ?: return false
        save(context, norm)
        return true
    }

    fun matchesOwner(context: Context, audioClip: ShortArray, threshold: Float = 0.84f): Pair<Boolean, Float> {
        val owner = load(context) ?: return true to 1.0f
        val candidate = extractEmbedding(audioClip) ?: return false to 0f
        val sim = cosineSimilarity(owner, candidate)
        return (sim >= threshold) to sim
    }

    fun extractEmbedding(pcm: ShortArray): FloatArray? {
        if (pcm.size < FRAME_SIZE * 2) return null

        val accum = DoubleArray(DIM)
        var voicedFrames = 0

        var start = 0
        while (start + FRAME_SIZE <= pcm.size) {
            val rms = frameRms(pcm, start, FRAME_SIZE)
            if (rms > 420.0) {
                voicedFrames++
                // 16 Goertzel band log-energies
                for (b in 0 until NUM_BANDS) {
                    val mag = goertzelMagnitude(pcm, start, FRAME_SIZE, BAND_FREQS[b])
                    accum[b] += ln(1.0 + mag)
                }
                // Pitch / voicing / spectral shape
                accum[NUM_BANDS] += estimatePitchNorm(pcm, start, FRAME_SIZE)
                accum[NUM_BANDS + 1] += zeroCrossingRate(pcm, start, FRAME_SIZE)
                accum[NUM_BANDS + 2] += ln(1.0 + rms)
                accum[NUM_BANDS + 3] += highLowRatio(pcm, start, FRAME_SIZE)
            }
            start += HOP_SIZE
        }

        if (voicedFrames < 4) return null

        val out = FloatArray(DIM) { i -> (accum[i] / voicedFrames).toFloat() }
        // Mean-center the spectral bands to focus on vocal tract timbre rather than mic volume
        var bandMean = 0f
        for (i in 0 until NUM_BANDS) bandMean += out[i]
        bandMean /= NUM_BANDS
        for (i in 0 until NUM_BANDS) out[i] -= bandMean

        return normalize(out)
    }

    private fun frameRms(pcm: ShortArray, offset: Int, len: Int): Double {
        var sum = 0.0
        for (i in 0 until len) {
            val s = pcm[offset + i].toDouble()
            sum += s * s
        }
        return sqrt(sum / len)
    }

    private fun goertzelMagnitude(pcm: ShortArray, offset: Int, len: Int, targetFreq: Double): Double {
        val k = (0.5 + (len * targetFreq) / SAMPLE_RATE).toInt()
        val omega = (2.0 * PI * k) / len
        val coeff = 2.0 * cos(omega)
        var q0 = 0.0
        var q1 = 0.0
        var q2 = 0.0
        for (i in 0 until len) {
            val hann = 0.5 * (1.0 - cos((2.0 * PI * i) / (len - 1)))
            val sample = (pcm[offset + i] / 32768.0) * hann
            q0 = coeff * q1 - q2 + sample
            q2 = q1
            q1 = q0
        }
        val real = q1 - q2 * cos(omega)
        val imag = q2 * sin(omega)
        return sqrt(max(0.0, real * real + imag * imag))
    }

    private fun estimatePitchNorm(pcm: ShortArray, offset: Int, len: Int): Double {
        // Autocorrelation lag for F0 in 80Hz..320Hz => lag 50..200 at 16kHz
        var bestLag = 100
        var bestCorr = -1.0
        for (lag in 50..180 step 2) {
            var num = 0.0
            var den = 0.0
            for (i in 0 until len - lag) {
                val a = pcm[offset + i].toDouble()
                val b = pcm[offset + i + lag].toDouble()
                num += a * b
                den += a * a
            }
            val corr = if (den > 0.0) num / den else 0.0
            if (corr > bestCorr) {
                bestCorr = corr
                bestLag = lag
            }
        }
        val f0 = SAMPLE_RATE.toDouble() / bestLag
        return (f0 - 80.0) / 240.0
    }

    private fun zeroCrossingRate(pcm: ShortArray, offset: Int, len: Int): Double {
        var crossings = 0
        for (i in 1 until len) {
            val prev = pcm[offset + i - 1]
            val cur = pcm[offset + i]
            if ((prev >= 0 && cur < 0) || (prev < 0 && cur >= 0)) crossings++
        }
        return crossings.toDouble() / len
    }

    private fun highLowRatio(pcm: ShortArray, offset: Int, len: Int): Double {
        val low = goertzelMagnitude(pcm, offset, len, 350.0) + 1e-4
        val high = goertzelMagnitude(pcm, offset, len, 2200.0) + 1e-4
        return ln(high / low)
    }

    private fun normalize(v: FloatArray): FloatArray? {
        var normSq = 0.0
        for (x in v) normSq += x * x
        val norm = sqrt(normSq)
        if (norm < 1e-6) return null
        return FloatArray(v.size) { i -> (v[i] / norm).toFloat() }
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        var dot = 0.0
        for (i in a.indices) dot += a[i] * b[i]
        return dot.toFloat().coerceIn(-1f, 1f)
    }
}
