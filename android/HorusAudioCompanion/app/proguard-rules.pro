# HORUS Audio Suite — Precise R8 / ProGuard Hardening Rules (Phase 11)
# No blanket package-wide -keep; every rule protects a verified runtime contract.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

# ------------------------------------------------------------------------------
# 1. AndroidManifest.xml Entry Points (Activities, Services, Receivers)
# ------------------------------------------------------------------------------
-keep class com.horus.audiocompanion.HorusApplication { <init>(); }
-keep class com.horus.audiocompanion.QuickPanelActivity { <init>(); }
-keep class com.horus.audiocompanion.MainActivity { <init>(); }
-keep class com.horus.audiocompanion.ExternalPlayerActivity { <init>(); }
-keep class com.horus.audiocompanion.service.HorusAudioService { <init>(); }
-keep class com.horus.audiocompanion.service.HorusBoosterForegroundService { <init>(); }
-keep class com.horus.audiocompanion.service.HorusPlaybackService { <init>(); }
-keep class com.horus.audiocompanion.service.QuickBoostOverlayService { <init>(); }
-keep class com.horus.audiocompanion.service.HorusMediaNotificationListener { <init>(); }
-keep class com.horus.audiocompanion.service.HorusTileService { <init>(); }
-keep class com.horus.audiocompanion.widget.HorusBudsWidgetReceiver { <init>(); }

# ------------------------------------------------------------------------------
# 2. JNI / Rust FFI Rules (`libhorus_dsp.so` — horus-dsp crate)
#    Preserves native method descriptors, C-ABI bridge classes, and UniFFI/JNA
#    callback/struct signatures for:
#      horus_dsp_percent_to_millibels
#      horus_dsp_bridge_create
#      horus_dsp_bridge_destroy
#      horus_dsp_bridge_set_params
#      horus_dsp_bridge_process_f32
# ------------------------------------------------------------------------------
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.horus.audiocompanion.audio.HorusNativeDsp** { *; }
-keep class com.horus.audiocompanion.audio.ProcessTelemetry** { *; }
-keep class uniffi.horus_dsp.** { *; }
-keepclassmembers class com.horus.audiocompanion.audio.** {
    native <methods>;
    *** horus_dsp_*(...);
}

# ------------------------------------------------------------------------------
# 3. Room Database Entities, DAOs & DataStore / EncryptedSharedPreferences
# ------------------------------------------------------------------------------
-keep class com.horus.audiocompanion.media.iptv.HorusIptvDatabase* { *; }
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keepclassmembers class * extends androidx.security.crypto.EncryptedSharedPreferences { *; }

# ------------------------------------------------------------------------------
# 4. Hilt DI, WorkManager, Glance Widget, Quick Settings Tile
# ------------------------------------------------------------------------------
-keep interface com.horus.audiocompanion.widget.HorusWidgetEntryPoint { *; }
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.glance.appwidget.GlanceAppWidgetReceiver {
    public <init>();
}
-keep class * extends android.service.quicksettings.TileService {
    public <init>();
}
-keepclassmembers class * {
    @javax.inject.Inject *;
}

# Suppress benign JDK/optional library warnings during R8 shrinking
-dontwarn java.lang.invoke.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**
