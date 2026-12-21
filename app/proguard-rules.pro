# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# Native JNI Security Bridge (libjrs_core.so)
-keep class com.example.security.NativeSecurityBridge {
    native <methods>;
    *;
}
-keep class com.example.security.** { *; }

# Auth & Session models
-keep class com.example.auth.AuthSession { *; }
-keep class com.example.auth.RemoteRuntimeConfig { *; }
-keep class com.example.auth.DynamicLinks { *; }
-keep class com.example.auth.ForceUpdateInfo { *; }
-keep class com.example.auth.ForceUpdateController { *; }

# Room entities & DAOs (including custom folders)
-keep class com.example.data.db.SoundCardEntity { *; }
-keep class com.example.data.db.SoundFolderEntity { *; }
-keep class com.example.data.db.SoundCardFolderCrossRef { *; }
-keep class * extends androidx.room.RoomDatabase { *; }

# Shizuku / Root privileged processes
-keep class com.example.system.** { *; }
-keep class com.example.audio.RootAudioPolicyProcess { *; }
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }

# Floating Overlay & Custom Folder helpers/models
-keep class com.example.overlay.FloatingOverlayService { *; }
-keep class com.example.data.repository.FolderTabOrderHelper { *; }
-keep class com.example.data.repository.OverlayTabHelper { *; }
-keep class com.example.data.repository.LibraryFilterHelper { *; }
-keep class com.example.backup.PackFolderSpec { *; }
-keep class com.example.backup.PackImportSummary { *; }
-keep class com.example.backup.DuplicateImportMode { *; }
