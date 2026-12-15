package com.horus.audiocompanion.audio.boost

import com.horus.audiocompanion.audio.SessionBrainUiState
import java.util.Locale

enum class BoostPrimaryPath {
    HORUS_PCM,
    SESSION_EFFECT,
    GLOBAL_PROBE,
    IDLE,
    BLOCKED,
}

data class BoostDisplayStatus(
    val primaryPath: BoostPrimaryPath,
    val requestedDb: Float,
    val effectiveDb: Float,
    val headlineAr: String,
    val headlineEn: String,
    val secondaryDetail: String,
    val secondaryDetailEn: String = secondaryDetail,
    val failureReason: TruthProbeFailureReason = TruthProbeFailureReason.NONE,
) {
    fun headlineFor(isRtl: Boolean): String = if (isRtl) headlineAr else headlineEn
    fun detailFor(isRtl: Boolean): String = if (isRtl) secondaryDetail else secondaryDetailEn
}

/**
 * HORUS Status Mapper:
 * - Implements clean EN/AR status mapping with zero mixed-language sentences (R-09).
 * - Surfaces structured [TruthProbeFailureReason] instead of generic "Waiting" whenever a known
 *   probe/route failure occurred (WP1.3).
 * - Distinguishes Requested vs Configured vs Verified Active; never claims active at 0 dB.
 * - NEVER returns a bare UNSUPPORTED token.
 */
object HorusBoostStatusMapper {
    fun deriveEffectStatus(brain: SessionBrainUiState): AudioEffectStatus = when {
        brain.perAppResults.any { it.outcome == PerAppBoostOutcome.APPLIED } -> AudioEffectStatus.ENABLED
        brain.tier3GlobalMixEnabled && brain.engineActiveStatus == AudioEffectStatus.ENABLED -> AudioEffectStatus.ENABLED
        brain.engineActiveStatus == AudioEffectStatus.CREATION_FAILED ||
            brain.engineActiveStatus == AudioEffectStatus.UPDATE_FAILED ||
            brain.engineActiveStatus == AudioEffectStatus.CONTROL_NOT_GRANTED ||
            brain.engineActiveStatus == AudioEffectStatus.UNSUPPORTED -> brain.engineActiveStatus
        brain.perAppResults.any { it.outcome == PerAppBoostOutcome.REFUSED } -> AudioEffectStatus.CONTROL_NOT_GRANTED
        brain.perAppResults.any { it.outcome == PerAppBoostOutcome.UNSUPPORTED } -> AudioEffectStatus.UNSUPPORTED
        else -> AudioEffectStatus.DISABLED
    }

    fun map(
        boostEnabled: Boolean,
        requestedGainDb: Float,
        horusPcmActive: Boolean,
        effectStatus: AudioEffectStatus,
        hasActiveThirdPartySession: Boolean,
        globalProbeActive: Boolean = false,
        probeFailureReason: TruthProbeFailureReason = TruthProbeFailureReason.NONE,
        isCalibrating: Boolean = false,
        measuredGlobalDeltaDb: Float? = null,
    ): BoostDisplayStatus {
        val safeReq = if (requestedGainDb.isFinite()) requestedGainDb.coerceIn(0f, HorusBoostPolicy.HARD_CEILING_DB) else 0f
        if (!boostEnabled) {
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.IDLE,
                requestedDb = safeReq,
                effectiveDb = 0.0f,
                headlineAr = "متوقف — جاهز لمشغّل حورس",
                headlineEn = "Off — Ready for HORUS Player",
                secondaryDetail = "التضخيم متوقف حالياً (+0.0 dB فعلي)",
                secondaryDetailEn = "Boost is currently off (+0.0 dB configured)",
            )
        }

        if (safeReq <= 0.05f) {
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.IDLE,
                requestedDb = 0.0f,
                effectiveDb = 0.0f,
                headlineAr = "مطلوب (+0.0 dB) — في وضع الاستعداد",
                headlineEn = "Requested (+0.0 dB) — Standby",
                secondaryDetail = "حرّك المنزلق أعلى من +0.0 dB لتطبيق التعزيز",
                secondaryDetailEn = "Raise the slider above +0.0 dB to apply gain",
            )
        }

        if (horusPcmActive) {
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.HORUS_PCM,
                requestedDb = safeReq,
                effectiveDb = safeReq,
                headlineAr = "معالجة حورس نشطة (+${"%.1f".format(safeReq)} dB)",
                headlineEn = "HORUS DSP Active (+${"%.1f".format(safeReq)} dB)",
                secondaryDetail = "المسار الداخلي PCM نشط مع محدّد الحماية -1.0 dBTP",
                secondaryDetailEn = "Internal PCM path active with -1.0 dBTP true-peak limiter",
            )
        }

        if (hasActiveThirdPartySession && effectStatus == AudioEffectStatus.ENABLED) {
            val capped = HorusBoostPolicy.clampGainDbFor(safeReq, BoostPolicyTier.LAB, AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER).db
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.SESSION_EFFECT,
                requestedDb = safeReq,
                effectiveDb = capped,
                headlineAr = "مُفعّل على الجلسة الخارجية (+${"%.1f".format(capped)} dB)",
                headlineEn = "External session active (+${"%.1f".format(capped)} dB)",
                secondaryDetail = "تم ربط مؤثر الصوت بجلسة التطبيق الخارجي وتفعيله",
                secondaryDetailEn = "AudioEffect initialized and enabled on external playback session",
            )
        }

        if (globalProbeActive && effectStatus == AudioEffectStatus.ENABLED) {
            val cappedS0 = HorusBoostPolicy.clampGainDbFor(safeReq, BoostPolicyTier.LAB, AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO).db
            val measSuffixAr = measuredGlobalDeltaDb?.let { " • المقاس +${"%.2f".format(it)} dB" }.orEmpty()
            val measSuffixEn = measuredGlobalDeltaDb?.let { " • measured +${"%.2f".format(it)} dB" }.orEmpty()
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.GLOBAL_PROBE,
                requestedDb = safeReq,
                effectiveDb = cappedS0,
                headlineAr = "مُفعّل على المزج العام (+${"%.1f".format(cappedS0)} dB)",
                headlineEn = "Verified Session-0 initialized (+${"%.1f".format(cappedS0)} dB)",
                secondaryDetail = "مؤثر الجلسة 0 مفعّل وموثّق على هذا المسار$measSuffixAr",
                secondaryDetailEn = "Calibrated Session-0 LoudnessEnhancer active on this route$measSuffixEn",
            )
        }

        if (isCalibrating || probeFailureReason == TruthProbeFailureReason.ROUTE_CHANGED_RECALIBRATING) {
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.IDLE,
                requestedDb = safeReq,
                effectiveDb = 0.0f,
                headlineAr = "جاري معايرة مسار الصوت تلقائياً",
                headlineEn = "Initializing — Calibrating audio route",
                secondaryDetail = "يتم فحص مسار الإخراج الجديد لتفعيل التضخيم الموثّق",
                secondaryDetailEn = "Probing the active output route to verify external boost",
                failureReason = TruthProbeFailureReason.ROUTE_CHANGED_RECALIBRATING,
            )
        }

        if (probeFailureReason != TruthProbeFailureReason.NONE) {
            val (headAr, headEn, detAr, detEn) = mapFailureReasonText(probeFailureReason)
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.BLOCKED,
                requestedDb = safeReq,
                effectiveDb = 0.0f,
                headlineAr = headAr,
                headlineEn = headEn,
                secondaryDetail = detAr,
                secondaryDetailEn = detEn,
                failureReason = probeFailureReason,
            )
        }

        if (effectStatus == AudioEffectStatus.UNSUPPORTED ||
            effectStatus == AudioEffectStatus.CONTROL_NOT_GRANTED ||
            effectStatus == AudioEffectStatus.CREATION_FAILED ||
            effectStatus == AudioEffectStatus.UPDATE_FAILED
        ) {
            if (hasActiveThirdPartySession || globalProbeActive) {
                val failure = if (effectStatus == AudioEffectStatus.CREATION_FAILED) {
                    TruthProbeFailureReason.EFFECT_CREATION_FAILED
                } else {
                    TruthProbeFailureReason.EFFECT_NOT_ATTACHED_TO_OUTPUT_THREAD
                }
                return BoostDisplayStatus(
                    primaryPath = BoostPrimaryPath.BLOCKED,
                    requestedDb = safeReq,
                    effectiveDb = 0.0f,
                    headlineAr = "النظام رفض مؤثر الصوت",
                    headlineEn = "Failed — System refused AudioEffect",
                    secondaryDetail = "لا يُطبَّق على التطبيق الخارجي على هذا المسار؛ شغّل الوسائط داخل حورس للمسار الداخلي",
                    secondaryDetailEn = "OEM HAL refused external effect ($effectStatus); play inside HORUS for Tier-1 PCM",
                    failureReason = failure,
                )
            }
        }

        return BoostDisplayStatus(
            primaryPath = BoostPrimaryPath.IDLE,
            requestedDb = safeReq,
            effectiveDb = 0.0f,
            headlineAr = "مطلوب (+${"%.1f".format(safeReq)} dB) — بانتظار جلسة صوت",
            headlineEn = "Requested (+${"%.1f".format(safeReq)} dB) — Waiting for target",
            secondaryDetail = "جاهز لمشغّل حورس الداخلي؛ لم يتم ربط جلسة خارجية نشطة بعد",
            secondaryDetailEn = "Ready for HORUS player; no external playback target active yet",
        )
    }

    private data class Quad(val hAr: String, val hEn: String, val dAr: String, val dEn: String)

    private fun mapFailureReasonText(reason: TruthProbeFailureReason): Quad = when (reason) {
        TruthProbeFailureReason.CONSENT_REQUIRED -> Quad(
            "مطلوب موافقة المعايرة",
            "Calibration consent required",
            "وافق على نغمة المعايرة القصيرة لتفعيل تعزيز التطبيقات الخارجية على هذا المسار",
            "Accept the short calibration tone to verify external-app boost on this route",
        )
        TruthProbeFailureReason.PERMISSION_RECORD_AUDIO_MISSING -> Quad(
            "مطلوب إذن الميكروفون للقياس",
            "RECORD_AUDIO permission missing",
            "امنح إذن الميكروفون لقياس الزيادة الرقمية الفعلية عبر Visualizer",
            "Grant RECORD_AUDIO permission so Visualizer can measure real digital gain delta",
        )
        TruthProbeFailureReason.EFFECT_NOT_ATTACHED_TO_OUTPUT_THREAD -> Quad(
            "المؤثر غير مربوط بخيط الإخراج",
            "Effect not attached to output thread",
            "النظام أنشأ المؤثر دون تفعيله على خيط الإخراج الصوتي الحالي",
            "Effect was created but not enabled/controlled on the active mixer thread",
        )
        TruthProbeFailureReason.OFFLOAD_OR_DIRECT_OUTPUT -> Quad(
            "مسار الإخراج مفرّغ عتادياً (Offload)",
            "Offload or direct output unsupported",
            "هذا المسار يستخدم إخراجاً مباشراً أو offload لا يقبل مؤثر الجلسة 0",
            "Current route uses offload or direct output where Session-0 effects are unsupported",
        )
        TruthProbeFailureReason.EFFECT_CREATION_FAILED -> Quad(
            "فشل إنشاء مؤثر الصوت",
            "AudioEffect creation failed",
            "رفض نظام التشغيل إنشاء LoudnessEnhancer على هذا المسار",
            "Android Audio HAL rejected LoudnessEnhancer creation on this route",
        )
        TruthProbeFailureReason.DELTA_BELOW_THRESHOLD -> Quad(
            "لم تُقَس زيادة صوتية فعلية",
            "Measured gain delta below threshold",
            "المؤثر مفعّل لكن الزيادة الرقمية المقاسة أقل من +1.5 dB على هذا المسار",
            "Effect reported enabled, but measured digital RMS delta was below +1.5 dB",
        )
        TruthProbeFailureReason.NO_AUDIO_PLAYING -> Quad(
            "لا يوجد صوت مُكتشف أثناء القياس",
            "No audio signal detected during probe",
            "التقط القياس صمتاً؛ أعد المعايرة مع مستوى صوت غير مكتوم",
            "Visualizer captured silence; retry calibration with media volume unmuted",
        )
        TruthProbeFailureReason.ROUTE_CHANGED_RECALIBRATING -> Quad(
            "تغيّر مسار الصوت — جاري إعادة المعايرة",
            "Output route changed — recalibrating",
            "تم إيقاف التعزيز مؤقتاً للأمان وتُجدوَل معايرة المسار الجديد",
            "Boost safely paused and automatic recalibration is scheduled for the new route",
        )
        TruthProbeFailureReason.NONE -> Quad("", "", "", "")
    }

    /**
     * Maps a per-app external session entry into the strict 5-state [PerAppExternalBoostUiModel]:
     * NOT_ANNOUNCED / PENDING / APPLIED(+dB measured) / REFUSED(reason) / UNSUPPORTED(reason).
     * Never emits bare "UNSUPPORTED".
     */
    fun mapPerAppStatus(
        packageName: String,
        audioSessionId: Int?,
        announced: Boolean,
        pending: Boolean,
        effectStatus: AudioEffectStatus?,
        configuredGainDb: Float,
        measuredDeltaDb: Float?,
        discoverySource: SessionDiscoverySource,
        rawReason: String,
        updatedAtMs: Long = System.currentTimeMillis(),
    ): PerAppExternalBoostUiModel {
        val cleanReason = rawReason.trim().takeIf { it.isNotEmpty() && it != "UNSUPPORTED" }
        if (!announced) {
            return PerAppExternalBoostUiModel(
                packageName = packageName,
                audioSessionId = null,
                outcome = PerAppBoostOutcome.NOT_ANNOUNCED,
                configuredGainDb = 0.0f,
                measuredDeltaDb = null,
                discoverySource = SessionDiscoverySource.MEDIA_NOTIFICATION_ONLY,
                reason = cleanReason
                    ?: "Playback detected, but app did not announce ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION",
                updatedAtMs = updatedAtMs,
            )
        }
        if (pending) {
            return PerAppExternalBoostUiModel(
                packageName = packageName,
                audioSessionId = audioSessionId,
                outcome = PerAppBoostOutcome.PENDING,
                configuredGainDb = 0.0f,
                measuredDeltaDb = null,
                discoverySource = discoverySource,
                reason = cleanReason ?: "Creating and verifying AudioEffect on session $audioSessionId",
                updatedAtMs = updatedAtMs,
            )
        }
        return when (effectStatus) {
            AudioEffectStatus.ENABLED -> PerAppExternalBoostUiModel(
                packageName = packageName,
                audioSessionId = audioSessionId,
                outcome = PerAppBoostOutcome.APPLIED,
                configuredGainDb = configuredGainDb,
                measuredDeltaDb = measuredDeltaDb,
                discoverySource = discoverySource,
                reason = cleanReason ?: "Effect enabled via ${discoverySource.name}",
                updatedAtMs = updatedAtMs,
            )
            AudioEffectStatus.CONTROL_NOT_GRANTED,
            AudioEffectStatus.CREATION_FAILED,
            AudioEffectStatus.UPDATE_FAILED,
            AudioEffectStatus.SESSION_INVALID,
            -> PerAppExternalBoostUiModel(
                packageName = packageName,
                audioSessionId = audioSessionId,
                outcome = PerAppBoostOutcome.REFUSED,
                configuredGainDb = 0.0f,
                measuredDeltaDb = null,
                discoverySource = discoverySource,
                reason = cleanReason ?: "OEM Audio HAL refused or revoked effect control ($effectStatus)",
                updatedAtMs = updatedAtMs,
            )
            AudioEffectStatus.UNSUPPORTED -> PerAppExternalBoostUiModel(
                packageName = packageName,
                audioSessionId = audioSessionId,
                outcome = PerAppBoostOutcome.UNSUPPORTED,
                configuredGainDb = 0.0f,
                measuredDeltaDb = null,
                discoverySource = discoverySource,
                reason = cleanReason ?: "AudioEffect backend unavailable for this session on current ROM/route",
                updatedAtMs = updatedAtMs,
            )
            else -> PerAppExternalBoostUiModel(
                packageName = packageName,
                audioSessionId = audioSessionId,
                outcome = PerAppBoostOutcome.PENDING,
                configuredGainDb = 0.0f,
                measuredDeltaDb = null,
                discoverySource = discoverySource,
                reason = cleanReason ?: "Attached in standby (+0.0 dB)",
                updatedAtMs = updatedAtMs,
            )
        }
    }

    /**
     * WP3.3 (fixes C5): Single canonical boost readout shared across QuickPanel, Hero & MiniPlayer.
     * - Always shows "+X.X dB" first, never "100%" for unity gain.
     * - At 0 dB or disabled: "No boost (+0.0 dB)" / "لا تضخيم (+0.0 dB)".
     * - When a Truth Probe measured delta exists: appends "(actual +Y.Y dB)" / "(الفعلي +Y.Y dB)".
     */
    fun formatPrimaryBoostLabel(
        boostEnabled: Boolean,
        requestedDb: Float,
        effectiveDb: Float,
        measuredDeltaDb: Float?,
        isRtl: Boolean,
    ): String {
        val safeEff = if (boostEnabled && effectiveDb.isFinite()) effectiveDb.coerceAtLeast(0f) else 0f
        val safeReq = if (boostEnabled && requestedDb.isFinite()) requestedDb.coerceAtLeast(0f) else 0f
        if (!boostEnabled || (safeEff <= 0.05f && safeReq <= 0.05f)) {
            return if (isRtl) "لا تضخيم (+0.0 dB)" else "No boost (+0.0 dB)"
        }
        val mainDb = if (safeEff > 0.05f) safeEff else safeReq
        val base = String.format(Locale.US, "+%.1f dB", mainDb)
        val meas = measuredDeltaDb?.takeIf { it.isFinite() && it > 0.05f }
        return if (meas != null) {
            if (isRtl) {
                String.format(Locale.US, "%s (الفعلي +%.1f dB)", base, meas)
            } else {
                String.format(Locale.US, "%s (actual +%.1f dB)", base, meas)
            }
        } else {
            base
        }
    }
}
