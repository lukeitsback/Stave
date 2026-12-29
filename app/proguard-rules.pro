# Stave release rules.

# ---- Strip verbose, debug and info logs in release builds ----
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# ---- Kotlin reflection metadata & Retrofit/Gson attributes ----
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# ---- Manifest-registered components instantiated via reflection ----
-keep class com.stavemusic.player.CastOptionsProvider {
    public <init>();
}

# ---- Gson: keep model, network, importer and persisted JSON DTOs ----
-keep class com.stavemusic.player.model.** { *; }
-keepclassmembers class com.stavemusic.player.model.** { <fields>; <init>(...); }
-keep class com.stavemusic.player.network.** { *; }
-keepclassmembers class com.stavemusic.player.network.** { <fields>; <init>(...); }
-keep class com.stavemusic.player.party.** { *; }
-keepclassmembers class com.stavemusic.player.party.** { <fields>; <init>(...); }
-keep class com.stavemusic.player.importer.** { *; }
-keepclassmembers class com.stavemusic.player.importer.** { <fields>; <init>(...); }
-keep class com.stavemusic.player.update.AppUpdateInfo { *; }
-keep class com.stavemusic.player.data.LibrarySnapshot { *; }
-keep class com.stavemusic.player.playback.StreamUrlCache$Entry { *; }
-keep class com.stavemusic.player.playback.PersistedPlaybackState { *; }
-keep class com.stavemusic.player.playback.PersistedMediaItem { *; }

# ---- Room ----
-keep class * extends androidx.room.RoomDatabase
-keep class com.stavemusic.player.data.entities.** { *; }
-dontwarn androidx.room.**

# ---- Google Cast / UPnP / OkHttp (rely on Media3, Coil, and Retrofit consumer rules) ----
-keep class com.google.android.gms.cast.** { *; }
-dontwarn com.google.android.gms.cast.**
-keep class com.yinnho.upnpcast.** { *; }
-dontwarn com.yinnho.upnpcast.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn retrofit2.**

# ---- Kotlin coroutines (R8 8.x strips some continuation frames) ----
-keepclassmembers class kotlinx.coroutines.internal.DispatchedContinuation {
    int clc; volatile int index; volatile boolean isCancelled;
}

# ---- M3 UniFFI + JNA ----
-keep class uniffi.stave_ffi.** { *; }
-keep class com.sun.jna.** { *; }
-dontwarn java.awt.**
