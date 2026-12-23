# ===========================================================================
# JRS FF Voice v2.1.2 (Build 4) — R8 / ProGuard Hardening Rules
# ===========================================================================

# Keep minimal line-number info only when needed; rename source filenames to prevent path leaks
-renamesourcefileattribute SourceFile
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

# ---------------------------------------------------------------------------
# Strip verbose/debug Android log calls in release builds
# ---------------------------------------------------------------------------
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
}

# ---------------------------------------------------------------------------
# Native JNI Security Bridge (libjrs_core.so)
# Preserve exact class, enum, method signatures, and native entry points.
# ---------------------------------------------------------------------------
-keep class com.example.security.NativeSecurityBridge { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.example.security.SecurityCoreOps { *; }
-keep class com.example.security.NativeKeyStatus { *; }
-keep class com.example.security.NativeGateStatus { *; }
-keep class com.example.security.NativeEnforcementStatus { *; }
-keep class com.example.security.NativeIntegrityStatus { *; }
-keep class com.example.security.NativeKeyEval { *; }
-keep class com.example.security.NativeProtectedConfigEval { *; }
-keep enum com.example.security.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep Android APIs queried from C++ via JNI reflection (package name & signing certs)
-keepclassmembers class android.content.Context {
    public java.lang.String getPackageName();
    public android.content.pm.PackageManager getPackageManager();
}
-keepclassmembers class android.content.pm.PackageManager {
    public android.content.pm.PackageInfo getPackageInfo(java.lang.String, int);
}
-keepclassmembers class android.content.pm.PackageInfo {
    public android.content.pm.SigningInfo signingInfo;
    public android.content.pm.Signature[] signatures;
}
-keepclassmembers class android.content.pm.SigningInfo {
    public android.content.pm.Signature[] getApkContentsSigners();
    public android.content.pm.Signature[] getSigningCertificateHistory();
    public boolean hasMultipleSigners();
}
-keepclassmembers class android.content.pm.Signature {
    public byte[] toByteArray();
}

# ---------------------------------------------------------------------------
# Jetpack Compose, Coroutines & AndroidX Lifecycle
# ---------------------------------------------------------------------------
-dontwarn androidx.compose.**
-keep class androidx.compose.runtime.** { *; }
-keepclassmembers class androidx.lifecycle.ViewModel {
    <init>(...);
}
-keep class kotlinx.coroutines.android.AndroidDispatcherFactory { *; }
-keep class kotlinx.coroutines.internal.MainDispatcherFactory { *; }

# ---------------------------------------------------------------------------
# Serialization, JSON & Auth/Session Models
# ---------------------------------------------------------------------------
-keep class com.example.auth.AuthGuard { *; }
-keep class com.example.auth.SessionManager { *; }
-keep class com.example.auth.AuthApiClient { *; }
-keep class com.example.auth.KeyVerifyMapper { *; }
-keep class com.example.auth.KeyVerifyResult { *; }
-keep class com.example.auth.KeyVerifyResult$* { *; }
-keep class com.example.auth.KeyVerifyMessages { *; }
-keep class com.example.auth.AuthSession { *; }
-keep class com.example.auth.RemoteRuntimeConfig { *; }
-keep class com.example.auth.DynamicLinks { *; }
-keep class com.example.auth.DynamicLinkParser { *; }
-keep class com.example.auth.ForceUpdateInfo { *; }
-keep class com.example.auth.ForceUpdateParser { *; }
-keep class com.example.auth.ForceUpdateController { *; }
-keep class com.example.auth.AppVersionPayloadHelper { *; }
-keep class com.example.auth.AppVersionComparator { *; }
-keep class com.example.auth.DeviceFingerprint { *; }
-keep class com.example.auth.SessionExpiryDisplay { *; }
-keep class com.example.auth.SessionExpiryState { *; }
-keep class com.example.auth.** { *; }

# App HTTP client models & interceptors (and defensive Retrofit/OkHttp rules if referenced)
-keep class com.example.network.** { *; }
-keepattributes *Annotation*,Signature,Exceptions
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-keepclasseswithmembers interface * {
    @retrofit2.http.* <methods>;
}
-keep class retrofit2.** { *; }
-keep class okhttp3.** { *; }
-dontwarn retrofit2.**
-dontwarn okhttp3.**
-dontwarn okio.**

# Keep kotlinx.serialization companions/serializers if transitively referenced
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn kotlinx.serialization.**

# ---------------------------------------------------------------------------
# Room Entities, CrossRefs & Database
# ---------------------------------------------------------------------------
-keep class com.example.data.db.SoundCardEntity { *; }
-keep class com.example.data.db.SoundFolderEntity { *; }
-keep class com.example.data.db.SoundCardFolderCrossRef { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-dontwarn androidx.room.paging.**

# ---------------------------------------------------------------------------
# Shizuku / Root Privileged Processes & Reflection Targets
# ---------------------------------------------------------------------------
-keep class com.example.system.** { *; }
-keep class com.example.audio.RootAudioPolicyProcess { *; }
-keep class com.example.audio.RootAudioPolicyProcess$* { *; }
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**

# ---------------------------------------------------------------------------
# Floating Overlay, Voice Packs (.jrsff) & TTS Models
# ---------------------------------------------------------------------------
-keep class com.example.overlay.FloatingOverlayService { *; }
-keep class com.example.data.repository.FolderTabOrderHelper { *; }
-keep class com.example.data.repository.OverlayTabHelper { *; }
-keep class com.example.data.repository.LibraryFilterHelper { *; }
-keep class com.example.backup.PackFolderSpec { *; }
-keep class com.example.backup.PackImportSummary { *; }
-keep class com.example.backup.DuplicateImportMode { *; }
-keep class com.example.tts.TtsVoiceProfile { *; }
-keep class com.example.tts.TtsKeyTestState { *; }
-keep class com.example.tts.VoiceGender { *; }

# Keep AndroidX Security Crypto / Tink reflection classes
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite {
    <fields>;
}
