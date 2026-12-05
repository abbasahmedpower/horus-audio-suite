# Precise R8 / ProGuard rules (no blanket package-wide -keep)
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# App entry points declared in AndroidManifest.xml
-keep class com.horus.audiocompanion.HorusApplication { <init>(); }
-keep class com.horus.audiocompanion.MainActivity { <init>(); }
-keep class com.horus.audiocompanion.service.HorusAudioService { <init>(); }
-keep class com.horus.audiocompanion.service.HorusTileService { <init>(); }
-keep class com.horus.audiocompanion.widget.HorusBudsWidgetReceiver { <init>(); }

# Hilt EntryPoint & WorkManager HiltWorker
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
-dontwarn java.lang.invoke.**
