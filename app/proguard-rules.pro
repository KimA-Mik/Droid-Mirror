# R8 / ProGuard configuration for Droid Mirror.
#
# Library artifacts (Hilt, Room, DataStore, Kotlin coroutines, kotlinx.serialization,
# Ktor, OkHttp and Compose) ship their own consumer rules. The rules below cover
# application-specific reflection, JNI entry points and manual store models.

# Preserve metadata used by serialization, Room, Hilt, navigation and Kotlin reflection.
-keepattributes *Annotation*,AnnotationDefault,Signature,InnerClasses,EnclosingMethod,Exceptions

# JNI resolves native methods by name.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# WebRTC is driven from native code and resolves Java classes/methods by name through JNI.
-keep class org.webrtc.** { *; }
-keep interface org.webrtc.** { *; }
-dontwarn org.webrtc.**

# Custom Java VideoEncoder implementations are called back from WebRTC native code.
-keep class ru.kima.droidmirror.common.network.RateLimitedVideoEncoderFactory { *; }
-keep class ru.kima.droidmirror.common.network.RateLimitedVideoEncoder { *; }

# WebRTC 150 uses JNI Zero; JNI_OnLoad looks up org.jni_zero.JniZero and its natives by name.
-keep class org.jni_zero.** { *; }
-keep interface org.jni_zero.** { *; }
-dontwarn org.jni_zero.**

# Ktor engines and service-loaded server configuration providers.
-keep class io.ktor.client.engine.okhttp.** { *; }
-keep class * implements io.ktor.server.config.ConfigLoader { *; }
-keep class io.ktor.util.reflect.** { *; }
-dontwarn io.ktor.**

# OkHttp optional TLS providers (only used on other JVM platforms).
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.codehaus.mojo.animal_sniffer.**

# kotlinx.serialization generated serializers and companion/object accessors for our models.
-keepclassmembers @kotlinx.serialization.Serializable class ru.kima.droidmirror.** {
    static ** Companion;
    public static ** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class ru.kima.droidmirror.**$$serializer { *; }
-keepclassmembers public class ru.kima.droidmirror.**$$serializer {
    private ** descriptor;
}

# Navigation 3 restores NavKey routes through a reflection-based serializer on Android.
-keep class ru.kima.droidmirror.ConnectRoute { *; }
-keep class ru.kima.droidmirror.HostRoute { *; }
-keep class ru.kima.droidmirror.SettingsRoute { *; }
-keep class ru.kima.droidmirror.ViewerRoute { *; }
-keep,includedescriptorclasses class ru.kima.droidmirror.*Route$$serializer { *; }

# Keep ViewModel constructors reachable for generated ViewModel factories.
-keepclassmembers class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}

# Remove verbose/debug logging from release builds.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
