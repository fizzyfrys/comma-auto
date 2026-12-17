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
