# ── R8 full-mode rules ────────────────────────────────────────────────────────
# R8 full mode aggressively strips reflection-based code. These rules keep
# everything the app reaches via reflection: Hilt DI, DataStore, Media3/ExoPlayer,
# CameraX, kotlinx.coroutines, and the hand-written MAVLink codec.

# ── Hilt / Dagger ─────────────────────────────────────────────────────────────
-keep class dagger.** { *; }
-keep class javax.inject.** { *; }
-keep @interface dagger.* { *; }
-keep class * extends dagger.hilt.android.internal.managers.ComponentSupplier { *; }
-keep class * extends dagger.hilt.android.internal.managers.ActivityComponentManager { *; }
-keep class * extends dagger.hilt.android.internal.managers.ServiceComponentManager { *; }
-keep class * extends dagger.hilt.android.internal.managers.ViewComponentManager { *; }
-keep class * extends dagger.hilt.internal.GeneratedComponent { *; }
-keep class * extends dagger.hilt.android.HiltAndroidApp { *; }
-keep class * extends dagger.hilt.android.AndroidEntryPoint { *; }
-keep class * extends dagger.hilt.android.lifecycle.HiltViewModel { *; }
-dontwarn dagger.internal.codegen.**
-dontwarn dagger.hilt.**

# ── MAVLink (hand-written codec, no external lib) ─────────────────────────────
-keep class com.dronegcs.app.data.mavlink.** { *; }
-keep class com.dronegcs.app.domain.protocol.** { *; }
-dontwarn org.mavlink.**

# ── kotlinx.coroutines ────────────────────────────────────────────────────────
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory { *; }
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler { *; }
-keepclassmembers class kotlinx.coroutines.** { volatile <fields>; }
-keepclassmembers class kotlin.coroutines.SafeContinuation { *; }

# ── Timber ────────────────────────────────────────────────────────────────────
-dontwarn timber.log.**

# ── DataStore Preferences (reflection) ────────────────────────────────────────
-keep class androidx.datastore.** { *; }
-keep class * extends androidx.datastore.core.DataStoreFactory { *; }
-dontwarn androidx.datastore.**

# ── CameraX (reflection-heavy) ────────────────────────────────────────────────
-keep class androidx.camera.** { *; }
-dontwarn androidx.camera.**

# ── Media3 / ExoPlayer / RTSP ────────────────────────────────────────────────
-keep class androidx.media3.** { *; }
-keep class com.google.android.exoplayer2.** { *; }
-dontwarn androidx.media3.**
-dontwarn com.google.android.exoplayer2.**

# ── Compose (R8 full mode strips some runtime classes) ────────────────────────
-dontwarn androidx.compose.**
-keep class androidx.compose.runtime.** { *; }
-keep class androidx.compose.ui.platform.** { *; }

# ── Kotlin serialization (if ever added) ──────────────────────────────────────
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keep,includedescriptorclasses class com.dronegcs.app.**$$serializer { *; }
-keepclassmembers class com.dronegcs.app.** { *** Companion; }
-keepclasseswithmembers class com.dronegcs.app.** { kotlinx.serialization.KSerializer serializer(...); }

# ── Generic signatures (R8 full mode strips these) ────────────────────────────
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
