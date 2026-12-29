# ==============================================================================
# R8 / ProGuard Rules for TFT AI Voice Coach
# Target: Release APK < 25MB with full optimization and zero runtime crashes
# ==============================================================================

-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Strip verbose and debug logs in Release builds for zero frame-time overhead
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# ------------------------------------------------------------------------------
# Kotlinx Serialization
# ------------------------------------------------------------------------------
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class com.tftcoach.app.**$$serializer { *; }
-keepclassmembers class com.tftcoach.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.tftcoach.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep serializable models & enums intact under R8 full mode
-keep @kotlinx.serialization.Serializable class com.tftcoach.app.** { *; }
-keepclassmembers enum com.tftcoach.app.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ------------------------------------------------------------------------------
# Room Database
# ------------------------------------------------------------------------------
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class com.tftcoach.app.data.local.entity.** { *; }
-keep @androidx.room.Dao interface com.tftcoach.app.data.local.dao.** { *; }
-keep class com.tftcoach.app.data.local.**_Impl { *; }
-keep class com.tftcoach.app.data.local.model.** { *; }

# ------------------------------------------------------------------------------
# Retrofit + OkHttp3 + SSE
# ------------------------------------------------------------------------------
-keepattributes Signature, Exceptions, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn kotlin.Unit
-dontwarn retrofit2.KotlinExtensions
-dontwarn retrofit2.KotlinExtensions$*

# ------------------------------------------------------------------------------
# AndroidX Security Crypto & Google Tink (EncryptedSharedPreferences)
# Prevents R8 full-mode stripping of Tink protobuf key templates at runtime
# ------------------------------------------------------------------------------
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite {
    <fields>;
}
-keep class com.google.crypto.tink.proto.** { *; }
-dontwarn com.google.crypto.tink.**

# ------------------------------------------------------------------------------
# Google Play Services ML Kit OCR
# ------------------------------------------------------------------------------
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

# ------------------------------------------------------------------------------
# Kotlin Coroutines
# ------------------------------------------------------------------------------
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-assumenosideeffects class kotlinx.coroutines.DebugKt {
    boolean getASSERTIONS_ENABLED() return false;
    boolean getDEBUG() return false;
    boolean getRECOVER_STACK_TRACES() return false;
}
