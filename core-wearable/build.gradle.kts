
// The small part Wear OS shares with the phone (Phase 3, docs/archive/v2-phase3-plan.md): the watch protocol types and the
// AI deep link. No Compose, no AI runtime, so :app-wear does not have to pull :shared. Package names are unchanged
// (com.valoser.futacha.shared.watch / .ai) so the serial names and the Data Layer stay the same.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.detekt)
    id("futacha.detekt")
    id("futacha.android.base")
}

android {
    namespace = "com.valoser.futacha.core.wearable"
    defaultConfig {
        minSdk = 26
    }
    // The fakes of the system parts it owns (FakeNotificationSystem), one for every module's tests, tested here.
    testFixtures {
        enable = true
    }
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    // RefusingNotificationManager: a system that refuses notifications, for the callers' own tests. Compiled against
    // only: the JVM tests that use it bring Robolectric themselves, and the device tests that take these fixtures must
    // not get it (DeviceTestClasspathArchitectureTest).
    testFixturesCompileOnly(libs.robolectric)
    // NeverCalled is a JUnit rule: every module's tests bring JUnit themselves.
    testFixturesCompileOnly(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.junit)
}
