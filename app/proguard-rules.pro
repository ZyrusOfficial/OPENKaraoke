# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.kts.
#
# For more details, see
#   https://developer.android.com/studio/build/shrink-code.html

# Keep YouTube API model classes
-keep class com.openkaraoke.model.** { *; }

# Keep Compose
-keep class androidx.compose.** { *; }

# Keep zxing
-keep class com.google.zxing.** { *; }
