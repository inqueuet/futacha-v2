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

# Firebase Analytics can optionally query the advertising ID. The app deliberately
# excludes that dependency in every module (root build.gradle.kts) and removes the AD_ID
# permission, so these classes are absent; tools/verify-android-release.py fails a release
# artifact that contains them.
-dontwarn com.google.android.gms.ads.identifier.AdvertisingIdClient
-dontwarn com.google.android.gms.ads.identifier.AdvertisingIdClient$Info

# These facades live in the KMP shared Android artifact but are invoked from
# the application module during Application.onCreate(). Keep their binary
# names and implementations stable across the shared artifact and R8. This
# also prevents a partially cached/incremental artifact from leaving the app
# with a caller that references a facade absent from the final DEX.
-keep class com.valoser.futacha.shared.analytics.AnalyticsTracker { *; }
-keep class com.valoser.futacha.shared.analytics.AnalyticsTrackerKt { *; }
-keep class com.valoser.futacha.shared.analytics.PerformanceTracker { *; }
-keep class com.valoser.futacha.shared.analytics.CrashReporter { *; }
-keep class com.valoser.futacha.shared.analytics.PlatformAnalytics { *; }
-keep class com.valoser.futacha.shared.analytics.PlatformPerformance { *; }
-keep class com.valoser.futacha.shared.analytics.PlatformPerformanceTrace { *; }
-keep class com.valoser.futacha.shared.analytics.PlatformCrashReporter { *; }
-keep class com.valoser.futacha.shared.media.analysis.TrackingNative { *; }

# analyticsFailureCategory(), the Crashlytics "type=" message and Performance
# "error_type" read Throwable::class.simpleName (e.g. "timeout"/"cancel"/"parse"
# in OkHttp/coroutines/app exception names). Keep exception class names only;
# shrinking and optimisation still apply, so unused exceptions are removed.
-keepnames class * extends java.lang.Throwable

# Phase 14 (design 1-3, 2026-12-09): the keep for FutaberThreadKt.FutaberThreadScreen (R8 9.5.0-dev, 13.0/220:
# invalid register types at dex PC 0xB2, and a static merge into Utf8$Processor's superclass) is gone. Without it,
# release and benchmarkRelease built with R8 9.5.34 pass tools/verify-android-release.py, which initializes the
# screen's owner and exercises protobuf's UTF-8 processor under -Xverify:all. That check stays on every release.
# VOICEVOX's small JNI surface is resolved by the native exported method names.
-keep class com.valoser.futacha.shared.audio.voicevox.VoicevoxNative { *; }
