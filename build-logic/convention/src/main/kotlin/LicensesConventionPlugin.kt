import app.cash.licensee.LicenseeExtension
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Phase 14 11-B5: the licences an app module may package (licensee fails its licenseeAndroid* task on any other).
 * Nothing is added to the reference app (bundleAndroidAsset stays off): the in-app notices are the hand-written list, and
 * verifyLicenseNotices (futacha.quality) checks that every packaged library is accounted for in it. Apply after
 * app.cash.licensee.
 */
class LicensesConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        target.extensions.configure(LicenseeExtension::class.java) {
            allow("Apache-2.0")
            // Protocol Buffers (protobuf-javalite and the AndroidX copies of it).
            allow("BSD-3-Clause")
            // Google's own SDKs (Play services, Firebase, ML Kit, Play Core, Billing): the terms the notices list.
            allowUrl("https://developer.android.com/studio/terms.html")
            allowUrl("https://developers.google.com/ml-kit/terms")
            allowUrl("https://developer.android.com/guide/playcore/license")
            // ONNX Runtime (MIT): in the debug APK itself, in release through the Play feature module; its notice is
            // shipped in the app's licence files (onnxruntime-ThirdPartyNotices.txt). Only this library, not MIT at large.
            allowDependency("com.microsoft.onnxruntime", "onnxruntime-android", "1.32.0") {
                because("MIT; its notice is shipped with the app")
            }
            bundleAndroidAsset.set(false)
        }
    }
}
