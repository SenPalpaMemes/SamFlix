-keep class androidx.media3.decoder.ffmpeg.** { *; }
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# JNI bridge to libdovi (native/dovi): the native methods are found by name.
-keep class tv.plexflix.app.player.dovi.Dovi { *; }
