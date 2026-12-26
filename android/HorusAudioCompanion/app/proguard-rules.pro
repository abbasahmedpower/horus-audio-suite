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
# 2. Standard Native Method Descriptor Preservation
#    (Phase 6 JNI NO-GO: stale pre-S3 libhorus_dsp.so & dead horus_dsp keep rules removed)
# ------------------------------------------------------------------------------
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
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

# ------------------------------------------------------------------------------
# 5. Media3 AudioProcessor, Android AudioEffect HAL, Shizuku & DTOs (R8 Parity)
# ------------------------------------------------------------------------------
-keep class com.horus.audiocompanion.audio.HorusMedia3AudioProcessor { *; }
-keep class * implements androidx.media3.common.audio.AudioProcessor { *; }
-keep class androidx.media3.exoplayer.hls.HlsMediaSource$Factory { *; }
-keep class androidx.media3.exoplayer.dash.DashMediaSource$Factory { *; }
-keep class android.media.audiofx.** { *; }
-keep class rikka.shizuku.** { *; }
-keepclassmembers class com.horus.audiocompanion.data.HorusSettingsSnapshot { *; }
-keepclassmembers class com.horus.audiocompanion.bluetooth.PerDeviceAudioProfile { *; }
-keepclassmembers class com.horus.audiocompanion.media.iptv.** { *; }
-keepclassmembers class com.horus.audiocompanion.multipoint.** { *; }
-keepclassmembers enum com.horus.audiocompanion.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ------------------------------------------------------------------------------
# 6. On-Device AI Runtimes — Verified ONNX Runtime (1.19.2) & LiteRT (1.4.2) JNI Contracts
#    (Backed by symbol audit of libonnxruntime4j_jni.so and litert-1.4.2.aar)
# ------------------------------------------------------------------------------
-keep class ai.onnxruntime.OnnxRuntime { *; }
-keep class ai.onnxruntime.OrtEnvironment { *; }
-keep class ai.onnxruntime.OrtSession { *; }
-keep class ai.onnxruntime.OrtSession$SessionOptions { *; }
-keep class ai.onnxruntime.OrtSession$Result { *; }
-keep class ai.onnxruntime.OnnxTensor { *; }
-keep class ai.onnxruntime.OnnxValue { *; }
-keep class ai.onnxruntime.ValueInfo { *; }
-keep class ai.onnxruntime.TensorInfo { *; }
-keep class ai.onnxruntime.NodeInfo { *; }
-keep class ai.onnxruntime.MapInfo { *; }
-keep class ai.onnxruntime.SequenceInfo { *; }
-keep class ai.onnxruntime.OnnxMap { *; }
-keep class ai.onnxruntime.OnnxSequence { *; }
-keep class ai.onnxruntime.OnnxSparseTensor { *; }
-keep class ai.onnxruntime.OnnxModelMetadata { *; }
-keep class ai.onnxruntime.OrtException { *; }
-keep class ai.onnxruntime.OnnxJavaType { *; }
-keep class ai.onnxruntime.OrtLoggingLevel { *; }
-keep class ai.onnxruntime.OrtProvider { *; }
-keepclassmembers class ai.onnxruntime.** {
    native <methods>;
    <init>(...);
}
# com.google.ai.edge.litert:litert:1.4.2 packages runtime classes under org.tensorflow.lite.*
-keep class org.tensorflow.lite.TensorFlowLite { *; }
-keep class org.tensorflow.lite.NativeInterpreterWrapper { *; }
-keep class org.tensorflow.lite.TensorImpl { *; }
-keep class org.tensorflow.lite.InterpreterFactoryImpl { *; }
-keep class org.tensorflow.lite.Interpreter { *; }
-keep class org.tensorflow.lite.Interpreter$Options { *; }
-keep class org.tensorflow.lite.InterpreterApi { *; }
-keep class org.tensorflow.lite.Tensor { *; }
-keep class org.tensorflow.lite.DataType { *; }
-keepclassmembers class org.tensorflow.lite.** {
    native <methods>;
    <init>(...);
}

# Suppress benign JDK/optional library warnings during R8 shrinking
-dontwarn java.lang.invoke.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**
