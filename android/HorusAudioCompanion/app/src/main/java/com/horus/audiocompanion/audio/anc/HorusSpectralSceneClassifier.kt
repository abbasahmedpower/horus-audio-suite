package com.horus.audiocompanion.audio.anc

import kotlin.math.pow

/**
 * P2 — Deterministic, rule-based spectral band-energy scene classes.
 *
 * Scientific Honesty Contract:
 * - Strictly deterministic FFT band-energy profiling (NOT ML speech recognition, NOT AI VAD).
 * - All levels are digital `dBFS`; absolute acoustic `dB SPL` is always `UNVERIFIED`.
 */
enum class SpectralScene(val honestLabel: String) {
    QUIET_OR_IDLE("Quiet / Idle (Rule-Based Band-Energy Scene)"),
    LOW_BAND_RUMBLE("Low-Band Rumble 20–250 Hz (Rule-Based Band-Energy Scene)"),
    MID_SPEECH_BAND("Mid-Band Energy 250–2000 Hz (Rule-Based Band-Energy — NOT Speech Recognition)"),
    HIGH_BAND_HISS("High-Band Presence/Hiss 2–8 kHz (Rule-Based Band-Energy Scene)"),
    ULTRA_HIGH_HISS("Ultra-High Hiss/Air 8–20 kHz (Rule-Based Band-Energy Scene)"),
    BROADBAND_BALANCED("Broadband Balanced Spectrum (Rule-Based Band-Energy Scene)"),
}

/**
 * Deterministic temporal stability state of [OffThreadSpectralSceneClassifier].
 */
enum class SceneStabilityState {
    INSUFFICIENT_SIGNAL,
    TRANSITIONING,
    STABLE,
    CLIPPED_OR_INVALID,
}

data class NormalizedBandShares(
    val lowShare: Float = 0.0f,
    val midShare: Float = 0.0f,
    val highShare: Float = 0.0f,
    val ultraHighShare: Float = 0.0f,
)

data class SpectralSceneDecision(
    val scene: SpectralScene = SpectralScene.QUIET_OR_IDLE,
    val candidateScene: SpectralScene = SpectralScene.QUIET_OR_IDLE,
    val stabilityState: SceneStabilityState = SceneStabilityState.INSUFFICIENT_SIGNAL,
    /** Deterministic rule-margin confidence in [0.0, 1.0]. NOT calibrated ML probability. */
    val confidence: Float = 0.0f,
    val dwellCount: Int = 0,
    val requiredDwellCount: Int = OffThreadSpectralSceneClassifier.DEFAULT_DWELL_FRAMES,
    val dominantMarginDb: Float = 0.0f,
    val bandShares: NormalizedBandShares = NormalizedBandShares(),
    val absoluteSplStatus: String = "UNVERIFIED",
    val ruleModelVersion: String = OffThreadSpectralSceneClassifier.RULE_MODEL_VERSION,
)

/**
 * P2 — Deterministic Off-Thread Spectral Scene Classifier with Enter/Exit Hysteresis & Dwell Hold.
 *
 * Threading Contract:
 * - Consumes immutable [EnvironmentBandSnapshot] frames produced by [OffThreadEnvironmentAnalyzer].
 * - NEVER called from the real-time audio callback thread.
 * - Thread-safe via internal off-thread lock for [classify], [reset], and [teardown].
 *
 * Hysteresis & Dwell Rules:
 * - Quiet enter threshold: `totalDbfs < -65.0 dBFS`; Quiet exit threshold: `totalDbfs >= -60.0 dBFS`
 *   (`5.0 dB` deadband prevents quiet/active chatter).
 * - Dominant-band enter margin: `topBandDb - secondBandDb >= 6.0 dB`;
 *   Dominant-band exit margin: `topBandDb - secondBandDb < 3.5 dB` (`2.5 dB` deadband).
 * - Minimum consecutive snapshot hold (`requiredDwellFrames`, default `3`):
 *   a new candidate must persist for `requiredDwellFrames` consecutive valid snapshots before
 *   promoting to `STABLE` and switching [SpectralSceneDecision.scene].
 */
class OffThreadSpectralSceneClassifier(
    val requiredDwellFrames: Int = DEFAULT_DWELL_FRAMES,
    val quietEnterDbfs: Float = QUIET_ENTER_DBFS,
    val quietExitDbfs: Float = QUIET_EXIT_DBFS,
    val dominanceEnterMarginDb: Float = DOMINANCE_ENTER_MARGIN_DB,
    val dominanceExitMarginDb: Float = DOMINANCE_EXIT_MARGIN_DB,
) {
    companion object {
        const val RULE_MODEL_VERSION = "horus-spectral-rules-p2-v1"
        const val DEFAULT_DWELL_FRAMES = 3
        const val QUIET_ENTER_DBFS = -65.0f
        const val QUIET_EXIT_DBFS = -60.0f
        const val DOMINANCE_ENTER_MARGIN_DB = 6.0f
        const val DOMINANCE_EXIT_MARGIN_DB = 3.5f
        const val CLIPPING_TOTAL_DBFS_CEILING = -0.05f
    }

    init {
        require(requiredDwellFrames >= 1) { "requiredDwellFrames must be >= 1" }
        require(quietExitDbfs >= quietEnterDbfs) { "quietExitDbfs must be >= quietEnterDbfs" }
        require(dominanceEnterMarginDb >= dominanceExitMarginDb) {
            "dominanceEnterMarginDb must be >= dominanceExitMarginDb"
        }
    }

    private val lock = Any()
    private var initialized = false
    private var stableScene: SpectralScene = SpectralScene.QUIET_OR_IDLE
    private var pendingCandidate: SpectralScene? = null
    private var pendingDwellCount: Int = 0
    private var lastDecision: SpectralSceneDecision = SpectralSceneDecision(
        requiredDwellCount = requiredDwellFrames,
    )

    fun currentDecision(): SpectralSceneDecision = synchronized(lock) { lastDecision }

    fun classify(snapshot: EnvironmentBandSnapshot): SpectralSceneDecision = synchronized(lock) {
        if (!isSnapshotFiniteAndValid(snapshot)) {
            pendingCandidate = null
            pendingDwellCount = 0
            val invalid = SpectralSceneDecision(
                scene = stableScene,
                candidateScene = stableScene,
                stabilityState = SceneStabilityState.CLIPPED_OR_INVALID,
                confidence = 0.0f,
                dwellCount = 0,
                requiredDwellCount = requiredDwellFrames,
                dominantMarginDb = 0.0f,
                bandShares = NormalizedBandShares(),
                absoluteSplStatus = "UNVERIFIED",
            )
            lastDecision = invalid
            return invalid
        }

        if (snapshot.framesProcessed <= 0L) {
            pendingCandidate = null
            pendingDwellCount = 0
            val insuff = SpectralSceneDecision(
                scene = stableScene,
                candidateScene = stableScene,
                stabilityState = SceneStabilityState.INSUFFICIENT_SIGNAL,
                confidence = 0.0f,
                dwellCount = 0,
                requiredDwellCount = requiredDwellFrames,
                dominantMarginDb = 0.0f,
                bandShares = computeBandShares(snapshot),
                absoluteSplStatus = "UNVERIFIED",
            )
            lastDecision = insuff
            return insuff
        }

        val shares = computeBandShares(snapshot)
        val (candidate, marginDb, rawConfidence) = evaluateCandidateWithHysteresis(snapshot)

        val decision = if (!initialized) {
            if (pendingCandidate == candidate) {
                pendingDwellCount++
            } else {
                pendingCandidate = candidate
                pendingDwellCount = 1
            }
            if (pendingDwellCount >= requiredDwellFrames) {
                initialized = true
                stableScene = candidate
                SpectralSceneDecision(
                    scene = stableScene,
                    candidateScene = candidate,
                    stabilityState = SceneStabilityState.STABLE,
                    confidence = rawConfidence,
                    dwellCount = pendingDwellCount,
                    requiredDwellCount = requiredDwellFrames,
                    dominantMarginDb = marginDb,
                    bandShares = shares,
                    absoluteSplStatus = "UNVERIFIED",
                )
            } else {
                SpectralSceneDecision(
                    scene = candidate,
                    candidateScene = candidate,
                    stabilityState = SceneStabilityState.TRANSITIONING,
                    confidence = (rawConfidence * (pendingDwellCount.toFloat() / requiredDwellFrames.toFloat()))
                        .coerceIn(0.0f, 1.0f),
                    dwellCount = pendingDwellCount,
                    requiredDwellCount = requiredDwellFrames,
                    dominantMarginDb = marginDb,
                    bandShares = shares,
                    absoluteSplStatus = "UNVERIFIED",
                )
            }
        } else if (candidate == stableScene) {
            pendingCandidate = candidate
            pendingDwellCount = requiredDwellFrames
            SpectralSceneDecision(
                scene = stableScene,
                candidateScene = candidate,
                stabilityState = SceneStabilityState.STABLE,
                confidence = rawConfidence,
                dwellCount = requiredDwellFrames,
                requiredDwellCount = requiredDwellFrames,
                dominantMarginDb = marginDb,
                bandShares = shares,
                absoluteSplStatus = "UNVERIFIED",
            )
        } else {
            if (pendingCandidate == candidate) {
                pendingDwellCount++
            } else {
                pendingCandidate = candidate
                pendingDwellCount = 1
            }
            if (pendingDwellCount >= requiredDwellFrames) {
                stableScene = candidate
                SpectralSceneDecision(
                    scene = stableScene,
                    candidateScene = candidate,
                    stabilityState = SceneStabilityState.STABLE,
                    confidence = rawConfidence,
                    dwellCount = pendingDwellCount,
                    requiredDwellCount = requiredDwellFrames,
                    dominantMarginDb = marginDb,
                    bandShares = shares,
                    absoluteSplStatus = "UNVERIFIED",
                )
            } else {
                SpectralSceneDecision(
                    scene = stableScene,
                    candidateScene = candidate,
                    stabilityState = SceneStabilityState.TRANSITIONING,
                    confidence = (rawConfidence * 0.5f).coerceIn(0.0f, 1.0f),
                    dwellCount = pendingDwellCount,
                    requiredDwellCount = requiredDwellFrames,
                    dominantMarginDb = marginDb,
                    bandShares = shares,
                    absoluteSplStatus = "UNVERIFIED",
                )
            }
        }

        lastDecision = decision
        return decision
    }

    /** Deterministically clears all hysteresis and dwell state (zero state leak across restarts). */
    fun reset() = synchronized(lock) {
        initialized = false
        stableScene = SpectralScene.QUIET_OR_IDLE
        pendingCandidate = null
        pendingDwellCount = 0
        lastDecision = SpectralSceneDecision(requiredDwellCount = requiredDwellFrames)
    }

    /** Idempotent teardown alias for lifecycle cleanup. */
    fun teardown() = reset()

    private fun isSnapshotFiniteAndValid(s: EnvironmentBandSnapshot): Boolean {
        if (s.sampleRateHz < 8_000) return false
        if (s.clippingDetected || s.clippedSampleCount > 0) return false
        val fieldsFinite = s.lowBandDbfs.isFinite() &&
            s.midBandDbfs.isFinite() &&
            s.highBandDbfs.isFinite() &&
            s.ultraHighBandDbfs.isFinite() &&
            s.totalDbfs.isFinite() &&
            s.estimatedNoiseFloorDbfs.isFinite() &&
            s.dominantBinHz.isFinite()
        if (!fieldsFinite) return false
        if (s.totalDbfs >= CLIPPING_TOTAL_DBFS_CEILING) return false
        return true
    }

    private fun computeBandShares(s: EnvironmentBandSnapshot): NormalizedBandShares {
        val pLow = dbfsToLinearPower(s.lowBandDbfs)
        val pMid = dbfsToLinearPower(s.midBandDbfs)
        val pHigh = dbfsToLinearPower(s.highBandDbfs)
        val pUltra = dbfsToLinearPower(s.ultraHighBandDbfs)
        val sum = pLow + pMid + pHigh + pUltra
        if (sum <= 1e-12) return NormalizedBandShares()
        return NormalizedBandShares(
            lowShare = (pLow / sum).toFloat().coerceIn(0.0f, 1.0f),
            midShare = (pMid / sum).toFloat().coerceIn(0.0f, 1.0f),
            highShare = (pHigh / sum).toFloat().coerceIn(0.0f, 1.0f),
            ultraHighShare = (pUltra / sum).toFloat().coerceIn(0.0f, 1.0f),
        )
    }

    private fun dbfsToLinearPower(dbfs: Float): Double {
        if (!dbfs.isFinite() || dbfs <= EnvironmentBandAnalyzer.FLOOR_DBFS + 0.1f) return 0.0
        return 10.0.pow(dbfs.toDouble() / 10.0)
    }

    private data class CandidateEval(
        val scene: SpectralScene,
        val marginDb: Float,
        val confidence: Float,
    )

    private fun evaluateCandidateWithHysteresis(s: EnvironmentBandSnapshot): CandidateEval {
        // 1. Quiet hysteresis: enter below quietEnterDbfs (-65), stay quiet until >= quietExitDbfs (-60)
        val isQuiet = if (initialized && stableScene == SpectralScene.QUIET_OR_IDLE) {
            s.totalDbfs < quietExitDbfs
        } else {
            s.totalDbfs < quietEnterDbfs
        }
        if (isQuiet) {
            val quietMargin = (quietExitDbfs - s.totalDbfs).coerceAtLeast(0.0f)
            val conf = (0.65f + (quietMargin / 40.0f)).coerceIn(0.0f, 1.0f)
            return CandidateEval(SpectralScene.QUIET_OR_IDLE, quietMargin, conf)
        }

        // 2. Rank the 4 spectral bands without allocating collections
        val bands = arrayOf(
            SpectralScene.LOW_BAND_RUMBLE to s.lowBandDbfs,
            SpectralScene.MID_SPEECH_BAND to s.midBandDbfs,
            SpectralScene.HIGH_BAND_HISS to s.highBandDbfs,
            SpectralScene.ULTRA_HIGH_HISS to s.ultraHighBandDbfs,
        )
        var topScene = bands[0].first
        var topDb = bands[0].second
        var secondDb = EnvironmentBandAnalyzer.FLOOR_DBFS
        for (i in 1 until bands.size) {
            val (sc, db) = bands[i]
            if (db > topDb) {
                secondDb = topDb
                topDb = db
                topScene = sc
            } else if (db > secondDb) {
                secondDb = db
            }
        }
        val marginDb = (topDb - secondDb).coerceAtLeast(0.0f)

        // 3. Band-dominance hysteresis: exit threshold (3.5 dB) if already in topScene, else enter (6.0 dB)
        val requiredMargin = if (initialized && stableScene == topScene) {
            dominanceExitMarginDb
        } else {
            dominanceEnterMarginDb
        }

        return if (marginDb >= requiredMargin) {
            val conf = (0.55f + ((marginDb - requiredMargin) / 24.0f)).coerceIn(0.0f, 1.0f)
            CandidateEval(topScene, marginDb, conf)
        } else {
            val balanceScore = (1.0f - (marginDb / dominanceEnterMarginDb).coerceIn(0.0f, 1.0f))
            val conf = (0.55f + 0.35f * balanceScore).coerceIn(0.0f, 1.0f)
            CandidateEval(SpectralScene.BROADBAND_BALANCED, marginDb, conf)
        }
    }
}
