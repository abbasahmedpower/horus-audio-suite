package com.horus.audiocompanion.audio.boost

enum class BoostPrimaryPath {
    HORUS_PCM,
    SESSION_EFFECT,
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
)

/**
 * Fix 2: Never show bare raw enum names like "UNSUPPORTED" to the user.
 * Always produces honest dual-path Arabic/English status strings.
 */
object HorusBoostStatusMapper {
    fun map(
        boostEnabled: Boolean,
        requestedGainDb: Float,
        horusPcmActive: Boolean,
        effectStatus: AudioEffectStatus,
        hasActiveThirdPartySession: Boolean,
    ): BoostDisplayStatus {
        val safeReq = if (requestedGainDb.isFinite()) requestedGainDb.coerceAtLeast(0f) else 0f
        if (!boostEnabled) {
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.IDLE,
                requestedDb = safeReq,
                effectiveDb = 0.0f,
                headlineAr = "التعزيز متوقف (+0.0 dB فعلي)",
                headlineEn = "Boost OFF (+0.0 dB effective)",
                secondaryDetail = "جاهز لمشغل حورس عند التشغيل",
            )
        }

        if (horusPcmActive) {
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.HORUS_PCM,
                requestedDb = safeReq,
                effectiveDb = safeReq,
                headlineAr = "محرك حورس نشط (+${"%.1f".format(safeReq)} dB)",
                headlineEn = "HORUS DSP Active (+${"%.1f".format(safeReq)} dB)",
                secondaryDetail = "معالجة PCM حقيقية مع محدد -1.0 dBTP",
            )
        }

        if (hasActiveThirdPartySession && effectStatus == AudioEffectStatus.ENABLED) {
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.SESSION_EFFECT,
                requestedDb = safeReq,
                effectiveDb = safeReq,
                headlineAr = "تأثير الجلسة نشط (+${"%.1f".format(safeReq)} dB)",
                headlineEn = "Session effect ON (+${"%.1f".format(safeReq)} dB)",
                secondaryDetail = "تم ربط AudioEffect بتطبيق خارجي",
            )
        }

        if (hasActiveThirdPartySession &&
            (effectStatus == AudioEffectStatus.UNSUPPORTED || effectStatus == AudioEffectStatus.CONTROL_NOT_GRANTED)
        ) {
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.BLOCKED,
                requestedDb = safeReq,
                effectiveDb = 0.0f,
                headlineAr = "غير مطبق على التطبيق الخارجي",
                headlineEn = "Not applied to external app",
                secondaryDetail = "النظام رفض AudioEffect على هذه الجلسة؛ شغّل الموسيقى أو الفيديو داخل حورس",
            )
        }

        return BoostDisplayStatus(
            primaryPath = BoostPrimaryPath.IDLE,
            requestedDb = safeReq,
            effectiveDb = 0.0f,
            headlineAr = "في انتظار جلسة صوت (+0.0 dB فعلي)",
            headlineEn = "Waiting for audio session",
            secondaryDetail = "شغّل موسيقى داخل حورس أو تطبيق يدعم جلسة الصوت",
        )
    }
}
