package com.horus.audiocompanion.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

enum class OemBatteryProfile {
    XIAOMI_HYPEROS_MIUI,
    VIVO_ORIGIN_FUNTOUCH,
    ONEPLUS_OPPO_REALME,
    SAMSUNG_ONEUI,
    GOOGLE_PIXEL,
    HONOR_HUAWEI,
    GENERIC_ANDROID,
}

data class OemBatteryChecklist(
    val profile: OemBatteryProfile,
    val manufacturerLabel: String,
    val ignoringBatteryOptimizations: Boolean,
    val titleEn: String,
    val titleAr: String,
    val stepsEn: List<String>,
    val stepsAr: List<String>,
)

/**
 * Pure JVM-testable cross-OEM Android background-survival guidance:
 * Provides vendor-neutral and OEM-specific steps across Samsung, Pixel, Xiaomi,
 * OnePlus/OPPO/realme, vivo/iQOO, Honor/Huawei, and generic Android devices without
 * fake keep-alive hacks.
 */
object OemBatteryGuidance {
    fun detectProfile(manufacturer: String = Build.MANUFACTURER.orEmpty()): OemBatteryProfile {
        val m = manufacturer.trim().lowercase()
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> OemBatteryProfile.XIAOMI_HYPEROS_MIUI
            m.contains("vivo") || m.contains("iqoo") -> OemBatteryProfile.VIVO_ORIGIN_FUNTOUCH
            m.contains("oneplus") || m.contains("oppo") || m.contains("realme") -> OemBatteryProfile.ONEPLUS_OPPO_REALME
            m.contains("samsung") -> OemBatteryProfile.SAMSUNG_ONEUI
            m.contains("google") || m.contains("pixel") -> OemBatteryProfile.GOOGLE_PIXEL
            m.contains("honor") || m.contains("huawei") -> OemBatteryProfile.HONOR_HUAWEI
            else -> OemBatteryProfile.GENERIC_ANDROID
        }
    }

    fun buildChecklist(
        manufacturer: String,
        ignoringBatteryOptimizations: Boolean,
    ): OemBatteryChecklist {
        val profile = detectProfile(manufacturer)
        return when (profile) {
            OemBatteryProfile.XIAOMI_HYPEROS_MIUI -> OemBatteryChecklist(
                profile = profile,
                manufacturerLabel = manufacturer.ifBlank { "Xiaomi / Redmi" },
                ignoringBatteryOptimizations = ignoringBatteryOptimizations,
                titleEn = "Xiaomi HyperOS / MIUI Background Protection",
                titleAr = "حماية التشغيل بالخلفية (Xiaomi HyperOS / MIUI)",
                stepsEn = listOf(
                    "Open App Info -> Battery Saver -> select 'No restrictions'.",
                    "Enable 'Background Autostart' in Security -> Permissions -> Background autostart.",
                    "Lock HORUS in Recents if HyperOS still kills the mediaPlayback service.",
                ),
                stepsAr = listOf(
                    "افتح معلومات التطبيق ← موفّر البطارية ← اختر «بدون قيود».",
                    "فعّل «التشغيل التلقائي في الخلفية» من تطبيق الحماية ← الأذونات.",
                    "ثبّت تطبيق حورس في قائمة التطبيقات الحديثة إذا استمر HyperOS في إغلاق الخدمة.",
                ),
            )
            OemBatteryProfile.VIVO_ORIGIN_FUNTOUCH -> OemBatteryChecklist(
                profile = profile,
                manufacturerLabel = manufacturer.ifBlank { "vivo / iQOO" },
                ignoringBatteryOptimizations = ignoringBatteryOptimizations,
                titleEn = "vivo FuntouchOS / OriginOS Background Protection",
                titleAr = "حماية التشغيل بالخلفية (vivo FuntouchOS / OriginOS)",
                stepsEn = listOf(
                    "Open Settings -> Battery -> Background power consumption management -> allow 'High background power usage' for HORUS.",
                    "Enable 'Autostart' in iManager -> App Manager -> Autostart.",
                    "Disable 'Battery optimization' for HORUS so AudioEffect receivers stay registered.",
                ),
                stepsAr = listOf(
                    "افتح الإعدادات ← البطارية ← إدارة استهلاك الطاقة بالخلفية ← اسمح بـ«استهلاك طاقة مرتفع بالخلفية» لحورس.",
                    "فعّل «التشغيل التلقائي» من iManager ← إدارة التطبيقات.",
                    "أوقف تحسين البطارية لحورس لضمان بقاء مستقبلات جلسات الصوت نشطة.",
                ),
            )
            OemBatteryProfile.ONEPLUS_OPPO_REALME -> OemBatteryChecklist(
                profile = profile,
                manufacturerLabel = manufacturer.ifBlank { "OnePlus / OPPO" },
                ignoringBatteryOptimizations = ignoringBatteryOptimizations,
                titleEn = "OxygenOS / ColorOS Background Protection",
                titleAr = "حماية التشغيل بالخلفية (OxygenOS / ColorOS)",
                stepsEn = listOf(
                    "App Info -> Battery usage -> Allow background activity and Allow auto-launch.",
                    "Disable 'Optimize battery use' for HORUS.",
                ),
                stepsAr = listOf(
                    "معلومات التطبيق ← استخدام البطارية ← اسمح بالنشاط في الخلفية والتشغيل التلقائي.",
                    "أوقف تحسين البطارية لحورس.",
                ),
            )
            OemBatteryProfile.SAMSUNG_ONEUI -> OemBatteryChecklist(
                profile = profile,
                manufacturerLabel = manufacturer.ifBlank { "Samsung" },
                ignoringBatteryOptimizations = ignoringBatteryOptimizations,
                titleEn = "Samsung One UI Battery Protection",
                titleAr = "حماية البطارية (Samsung One UI)",
                stepsEn = listOf(
                    "App Info -> Battery -> select 'Unrestricted'.",
                    "Remove HORUS from Sleeping / Deep Sleeping apps in Device Care.",
                ),
                stepsAr = listOf(
                    "معلومات التطبيق ← البطارية ← اختر «غير مقيد».",
                    "أزل حورس من قائمة التطبيقات النائمة في العناية بالجهاز.",
                ),
            )
            OemBatteryProfile.GOOGLE_PIXEL -> OemBatteryChecklist(
                profile = profile,
                manufacturerLabel = manufacturer.ifBlank { "Google Pixel" },
                ignoringBatteryOptimizations = ignoringBatteryOptimizations,
                titleEn = "Google Pixel Battery Protection",
                titleAr = "حماية البطارية (Google Pixel)",
                stepsEn = listOf(
                    "Open App Info -> App battery usage -> allow background usage and select 'Unrestricted'.",
                    "Keep Adaptive Battery from restricting HORUS while audio boost is active.",
                ),
                stepsAr = listOf(
                    "افتح معلومات التطبيق ← استخدام بطارية التطبيق ← اسمح بالعمل في الخلفية واختر «غير مقيد».",
                    "تجنّب تقييد البطارية التكيفية لتطبيق حورس أثناء تفعيل تعزيز الصوت.",
                ),
            )
            OemBatteryProfile.HONOR_HUAWEI -> OemBatteryChecklist(
                profile = profile,
                manufacturerLabel = manufacturer.ifBlank { "Honor / Huawei" },
                ignoringBatteryOptimizations = ignoringBatteryOptimizations,
                titleEn = "Honor MagicOS / Huawei EMUI Battery Protection",
                titleAr = "حماية البطارية (Honor MagicOS / Huawei EMUI)",
                stepsEn = listOf(
                    "Open Settings -> Battery -> App launch -> switch HORUS to 'Manage manually'.",
                    "Enable Auto-launch, Secondary launch, and Run in background for HORUS.",
                ),
                stepsAr = listOf(
                    "افتح الإعدادات ← البطارية ← تشغيل التطبيقات ← حوّل حورس إلى «إدارة يدوياً».",
                    "فعّل التشغيل التلقائي والتشغيل الثانوي والتشغيل في الخلفية لتطبيق حورس.",
                ),
            )
            OemBatteryProfile.GENERIC_ANDROID -> OemBatteryChecklist(
                profile = profile,
                manufacturerLabel = manufacturer.ifBlank { "Android" },
                ignoringBatteryOptimizations = ignoringBatteryOptimizations,
                titleEn = "Android Background Service Guidance",
                titleAr = "إعدادات بقاء الخدمة في الخلفية",
                stepsEn = listOf(
                    "App Info -> Battery -> select 'Unrestricted' so Android preserves the Booster Foreground Service.",
                ),
                stepsAr = listOf(
                    "معلومات التطبيق ← البطارية ← اختر «غير مقيد» للحفاظ على خدمة التعزيز نشطة.",
                ),
            )
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean = runCatching {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)

    fun buildChecklistForContext(context: Context): OemBatteryChecklist =
        buildChecklist(Build.MANUFACTURER.orEmpty(), isIgnoringBatteryOptimizations(context))

    /**
     * Opens OEM-specific Autostart / Battery settings when available, falling back cleanly
     * to standard Android Battery Optimization Settings or App Details.
     */
    fun openOemBatterySettings(context: Context): Boolean {
        val candidates = mutableListOf<Intent>()
        when (detectProfile()) {
            OemBatteryProfile.XIAOMI_HYPEROS_MIUI -> {
                candidates += Intent().setComponent(
                    ComponentName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity",
                    ),
                )
                candidates += Intent().setComponent(
                    ComponentName(
                        "com.miui.powerkeeper",
                        "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                    ),
                ).putExtra("package_name", context.packageName)
            }
            OemBatteryProfile.VIVO_ORIGIN_FUNTOUCH -> {
                candidates += Intent().setComponent(
                    ComponentName(
                        "com.iqoo.secure",
                        "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager",
                    ),
                )
                candidates += Intent().setComponent(
                    ComponentName(
                        "com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
                    ),
                )
            }
            else -> Unit
        }
        candidates += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        candidates += Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        )

        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolved = runCatching { context.startActivity(intent); true }.getOrDefault(false)
            if (resolved) return true
        }
        return false
    }
}
