# JRS FF Voice — Release R8 Obfuscation & Keep Rules (v2.2.0 / Build 4)

# Flatten & harden package structure while removing revealing metadata
-repackageclasses ''
-allowaccessmodification
-renamesourcefileattribute SourceFile
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Strip debug/verbose logs from release bytecode
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Native C++ JNI Bridge (MUST stay unrenamed for JNI_OnLoad RegisterNatives)
-keep class com.example.security.NativeSecurityBridge {
    native <methods>;
    public static <fields>;
    public static final <fields>;
}
-keepclasseswithmembernames class com.example.security.NativeSecurityBridge {
    native <methods>;
}

# Privileged app_process entrypoints invoked explicitly by class name via Root / Shizuku
-keep class com.example.audio.RootAudioPolicyProcess { *; }
-keep class com.example.audio.ShizukuAudioPolicyProcess { *; }

# Shizuku IPC & AIDL binder interfaces
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-keep class * implements android.os.IInterface { *; }
-keep class * extends android.os.Binder { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**

# Room Database entities, DAOs, and generated implementations
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep class * implements androidx.room.RoomDatabaseConstructor { *; }
-keep class **_Impl { *; }

# AndroidX Security Crypto / Tink
-keep class androidx.security.crypto.** { *; }
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**

# Kotlin Coroutines & metadata safety
-keepclassmembers class kotlinx.coroutines.** { volatile <fields>; }
-dontwarn kotlinx.coroutines.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Enum values()/valueOf() safety
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Parcelable CREATORs
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# Compose & Activity/Service constructors referenced by AndroidManifest
-keep public class * extends android.app.Application
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider
