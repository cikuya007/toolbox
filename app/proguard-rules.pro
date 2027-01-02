# Project-specific R8/ProGuard rules for Toolbox (built via build.sh).

# Preserve JNI classes registered dynamically via FindClass/RegisterNatives.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.cikuya.terminal.Exec {
    native <methods>;
}
-keep class com.cikuya.terminal.TermExec {
    native <methods>;
}
-keep class com.cikuya.terminal.compat.FileCompat$Api8OrEarlier {
    native <methods>;
}

# Preserve custom views & classes referenced from XML layouts/preferences.
-keep class com.cikuya.terminal.TermViewFlipper {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
}
-keep class com.cikuya.terminal.WindowList$CloseButton {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# Preserve Service/Activity/Receiver/Provider subclasses cleanly.
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider

# Preserve reflection-loaded fields/methods used by terminal & framework helpers.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Strip verbose/debug/info logs from release builds (especially embedded terminal).
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Suppress harmless warnings for optional/hidden Android SDK reflection & API 21+ guards.
-dontwarn android.os.ServiceManager
-dontwarn android.view.IWindowManager
-dontwarn android.view.IWindowManager$Stub
-dontwarn com.cikuya.terminal.compat.**
