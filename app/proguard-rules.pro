# Keep GeckoView & JNI bridge classes
-keep class org.mozilla.geckoview.** { *; }
-keep class org.mozilla.gecko.** { *; }
-dontwarn org.mozilla.geckoview.**
-dontwarn org.mozilla.gecko.**

# Keep Media3 ExoPlayer & UI
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Keep OkHttp / Okio / transitive SnakeYAML
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn java.beans.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
