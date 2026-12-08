package com.horus.audiocompanion.audio.boost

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
)

/**
 * HORUS 9.0.0 Status Mapper:
 * Implements the exact required EN/AR status mapping and NEVER returns a bare UNSUPPORTED token.
 */
object HorusBoostStatusMapper {
    fun map(
        boostEnabled: Boolean,
        requestedGainDb: Float,
        horusPcmActive: Boolean,
        effectStatus: AudioEffectStatus,
        hasActiveThirdPartySession: Boolean,
        globalProbeActive: Boolean = false,
    ): BoostDisplayStatus {
        val safeReq = if (requestedGainDb.isFinite()) requestedGainDb.coerceIn(0f, HorusBoostPolicy.HARD_CEILING_DB) else 0f
        if (!boostEnabled) {
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.IDLE,
                requestedDb = safeReq,
                effectiveDb = 0.0f,
                headlineAr = "جاهز لمشغّل حورس",
                headlineEn = "Ready for HORUS Player",
                secondaryDetail = "لا يُطبَّق على التطبيقات الخارجية — +0.0 dB فعلي",
            )
        }

        if (horusPcmActive) {
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.HORUS_PCM,
                requestedDb = safeReq,
                effectiveDb = safeReq,
                headlineAr = "محرك حورس نشط (+${"%.1f".format(safeReq)} dB)",
                headlineEn = "HORUS DSP Active (+${"%.1f".format(safeReq)} dB)",
                secondaryDetail = "المسار A (PCM) نشط مع محدد -1.0 dBTP",
            )
        }

        if (hasActiveThirdPartySession && effectStatus == AudioEffectStatus.ENABLED) {
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.SESSION_EFFECT,
                requestedDb = safeReq,
                effectiveDb = safeReq,
                headlineAr = "تعزيز جلسة خارجية يعمل",
                headlineEn = "External session boost on",
                secondaryDetail = "تم ربط AudioEffect بجلسة تطبيق خارجي (+${"%.1f".format(safeReq)} dB)",
            )
        }

        if (globalProbeActive && effectStatus == AudioEffectStatus.ENABLED) {
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.GLOBAL_PROBE,
                requestedDb = safeReq,
                effectiveDb = safeReq,
                headlineAr = "مسبار المزج العام نشط (يعتمد على الجهاز)",
                headlineEn = "Global mix probe active (OEM-dependent)",
                secondaryDetail = "نتيجة الجلسة 0 تعتمد على الشركة المصنعة للهاتف",
            )
        }

        if (hasActiveThirdPartySession &&
            (effectStatus == AudioEffectStatus.UNSUPPORTED || effectStatus == AudioEffectStatus.CONTROL_NOT_GRANTED)
        ) {
            return BoostDisplayStatus(
                primaryPath = BoostPrimaryPath.BLOCKED,
                requestedDb = safeReq,
                effectiveDb = 0.0f,
                headlineAr = "النظام رفض تأثير الصوت",
                headlineEn = "System refused AudioEffect",
                secondaryDetail = "لا يُطبَّق على التطبيقات الخارجية (Spotify, YouTube, …)؛ شغّل داخل حورس للمسار A",
            )
        }

        return BoostDisplayStatus(
            primaryPath = BoostPrimaryPath.IDLE,
            requestedDb = safeReq,
            effectiveDb = 0.0f,
            headlineAr = "بانتظار جلسة صوت خارجية",
            headlineEn = "Waiting for external audio session",
            secondaryDetail = "جاهز لمشغّل حورس — لا يُطبَّق على التطبيقات الخارجية بدون جلسة مدعومة",
        )
    }
}
