package com.horus.audiocompanion.data

import com.horus.audiocompanion.audio.guards.GuardId
import com.horus.audiocompanion.media.iptv.HorusMiniJson
import com.horus.audiocompanion.ui.theme.AppLanguage
import com.horus.audiocompanion.ui.theme.ThemeMode

data class HorusSettingsSnapshot(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val appLanguage: AppLanguage = AppLanguage.SYSTEM,
    val maxBoostLimitDb: Float = 64.0f,
    val boostWarningThresholdDb: Float = 20.0f,
    val extremeBoostUnlocked: Boolean = false,
    val enabledGuards: Set<GuardId> = GuardId.entries.toSet(),
    val sessionLaunchCount: Int = 0,
    val ratingPromptDismissed: Boolean = false,
) {
    val shouldShowRatingPrompt: Boolean
        get() = sessionLaunchCount >= RATING_PROMPT_MIN_SESSIONS && !ratingPromptDismissed

    companion object {
        const val RATING_PROMPT_MIN_SESSIONS = 5
        const val BACKUP_SCHEMA_VERSION = 1
    }
}

/**
 * Pure JVM-testable JSON backup/restore codec for HORUS user settings (no credentials/secrets included).
 */
object HorusSettingsBackupCodec {
    fun exportToJson(snapshot: HorusSettingsSnapshot): String {
        val guardsJson = snapshot.enabledGuards
            .sortedBy { it.ordinal }
            .joinToString(",") { "\"${it.name}\"" }
        return """
            {
              "schema_version": ${HorusSettingsSnapshot.BACKUP_SCHEMA_VERSION},
              "theme_mode": "${snapshot.themeMode.name}",
              "app_language": "${snapshot.appLanguage.name}",
              "max_boost_limit_db": ${snapshot.maxBoostLimitDb.coerceIn(6.0f, 120.0f)},
              "boost_warning_threshold_db": ${snapshot.boostWarningThresholdDb.coerceIn(6.0f, 64.0f)},
              "extreme_boost_unlocked": ${snapshot.extremeBoostUnlocked},
              "enabled_guards": [$guardsJson]
            }
        """.trimIndent()
    }

    fun importFromJson(rawJson: String): Result<HorusSettingsSnapshot> = runCatching {
        val root = HorusMiniJson.parse(rawJson) as? Map<*, *>
            ?: throw IllegalArgumentException("Invalid JSON object")
        val schema = (root["schema_version"] as? Number)?.toInt()
            ?: throw IllegalArgumentException("Missing schema_version")
        require(schema == HorusSettingsSnapshot.BACKUP_SCHEMA_VERSION) {
            "Unsupported backup schema_version=$schema"
        }

        val theme = root["theme_mode"]?.toString()
            ?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
            ?: ThemeMode.DARK
        val lang = root["app_language"]?.toString()
            ?.let { runCatching { AppLanguage.valueOf(it) }.getOrNull() }
            ?: AppLanguage.SYSTEM
        val maxBoost = ((root["max_boost_limit_db"] as? Number)?.toFloat() ?: 64.0f)
            .takeIf { it.isFinite() }?.coerceIn(6.0f, 120.0f) ?: 64.0f
        val warnDb = ((root["boost_warning_threshold_db"] as? Number)?.toFloat() ?: 20.0f)
            .takeIf { it.isFinite() }?.coerceIn(6.0f, 64.0f) ?: 20.0f
        val extremeUnlocked = (root["extreme_boost_unlocked"] as? Boolean) ?: (maxBoost > 64.0f)

        val rawGuards = root["enabled_guards"] as? List<*>
        val parsedGuards = if (rawGuards == null) {
            GuardId.entries.toSet()
        } else {
            rawGuards.mapNotNull { g ->
                g?.toString()?.let { name -> runCatching { GuardId.valueOf(name) }.getOrNull() }
            }.toSet()
        }

        HorusSettingsSnapshot(
            themeMode = theme,
            appLanguage = lang,
            maxBoostLimitDb = maxBoost,
            boostWarningThresholdDb = warnDb,
            extremeBoostUnlocked = extremeUnlocked,
            enabledGuards = parsedGuards,
        )
    }
}
