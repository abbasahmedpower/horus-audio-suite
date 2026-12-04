-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class com.horus.audiocompanion.HorusApplication { *; }
-keep class com.horus.audiocompanion.audio.** { *; }
-keep class com.horus.audiocompanion.bluetooth.** { *; }
-keep class com.horus.audiocompanion.multipoint.** { *; }
-keep class com.horus.audiocompanion.viewmodel.** { *; }
-keep class com.horus.audiocompanion.widget.** { *; }
-keep class com.horus.audiocompanion.service.** { *; }
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.glance.appwidget.GlanceAppWidgetReceiver { *; }
-keep class * extends android.service.quicksettings.TileService { *; }
-keepclassmembers class * {
    @javax.inject.Inject *;
}
-dontwarn java.lang.invoke.**
