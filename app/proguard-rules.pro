# Keep Car App Library, WebRTC, and CommaAuto components intact under R8 full mode
-keepattributes Signature,InnerClasses,EnclosingMethod

-keep class androidx.car.app.** { *; }
-keep class org.webrtc.** { *; }

-keep class ai.comma.auto.CommaAutoApp { *; }
-keep class ai.comma.auto.car.** { *; }
-keep class ai.comma.auto.service.CommaForegroundService { *; }
-keep class ai.comma.auto.ui.** { *; }

# Optional runtime dependencies referenced by OkHttp / Chromium / Guava annotations
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn com.google.errorprone.annotations.**

# The SSH library finds its ciphers and login methods by class name
-keep class com.jcraft.jsch.* { *; }
-keep class com.jcraft.jsch.jce.** { *; }
# Optional parts of it that this app does not use
-dontwarn com.jcraft.jsch.**
-dontwarn com.sun.jna.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.ietf.jgss.**
-dontwarn org.newsclub.net.unix.**
-dontwarn org.slf4j.**
