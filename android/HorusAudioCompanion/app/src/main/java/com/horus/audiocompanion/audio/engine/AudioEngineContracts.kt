package com.horus.audiocompanion.audio.engine

/**
 * Modular HORUS Audio Engine Foundation Interfaces.
 * Existing SoftwarePcmProcessor / HorusPcmPlayer remain active until any replacement
 * passes full regression & oversampled true-peak validation.
 */

interface AudioDecoder {
    fun openSource(uriOrAsset: String): Boolean
    fun readStereoFloatBlock(outInterleaved: FloatArray): Int
    fun sampleRateHz(): Int
    fun close()
}

interface AudioOutput {
    fun start(sampleRateHz: Int): Int // returns real AudioSession ID
    fun writeStereoFloatBlock(buffer: FloatArray, count: Int): Int
    fun stop()
}

interface ParametricEQ {
    fun setBand(index: Int, freqHz: Double, gainDb: Double, q: Double)
    fun processInPlace(stereoInterleaved: FloatArray)
}

interface DynamicEQ {
    fun isEnabled(): Boolean
    fun processInPlace(stereoInterleaved: FloatArray)
}

interface HeadroomManager {
    fun computeRequiredPreampDb(bandsDb: FloatArray, digitalGainDb: Float, marginDb: Float): Float
}

interface SamplePeakLimiter {
    fun ceilingDbfs(): Float
    fun processInPlace(stereoInterleaved: FloatArray): Float // returns max gain reduction dB
}

/**
 * True-Peak Limiter contract.
 * Must NOT be reported as implemented/verified until oversampling (4x+) and
 * inter-sample peak validation pass.
 */
interface TruePeakLimiter {
    val isOversampledImplemented: Boolean
        get() = false
    fun oversamplingFactor(): Int
    fun processInPlace(stereoInterleaved: FloatArray): Float
}

data class AudioMetrics(
    val inputPeakDbfs: Float,
    val outputPeakDbfs: Float,
    val samplePeakLimited: Boolean,
    val truePeakValidated: Boolean = false,
    val gainReductionDb: Float,
    val dspBlockProcessingMs: Double,
)

interface AudioProcessingGraph {
    fun processBlock(stereoInterleaved: FloatArray): AudioMetrics
}

interface DSPProfileRepository {
    fun listProfiles(): List<String>
    fun loadProfileBandsDb(name: String): FloatArray?
}
