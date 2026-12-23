
// 11-7: the ONNX Runtime behind shared's CpuInferenceBackend, so that 11-8 can deliver it as a feature. shared sees only
// the interface; the runtime registers itself when CpuInferenceBackends first looks it up by name (AiOrtEntry).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.detekt)
    id("futacha.detekt")
    id("futacha.android.base")
}

android {
    namespace = "com.valoser.futacha.aiort"
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.onnxruntime.android)
    implementation(libs.kotlinx.coroutines.core)
}
