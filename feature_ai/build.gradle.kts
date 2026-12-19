
// 11-8: the ONNX Runtime as a Play feature module. Only a holder: :ai-ort's classes and native libraries. shared finds
// the runtime by name (CpuInferenceBackends), so nothing in the base refers to this module. Debug builds keep :ai-ort
// in the base as well (installDebug and the connected tests install only the base reference app); the copy here is then dropped
// as already in the base. Benchmark builds take it only from here, as release does (11-12).
plugins {
    alias(libs.plugins.android.dynamic.feature)
    id("futacha.android.base")
    // The ONNX Runtime is packaged here in release: its licence is checked and listed as the apps' are.
    alias(libs.plugins.licensee)
    id("futacha.licenses")
}

android {
    namespace = "com.valoser.futacha.feature.ai"
    defaultConfig {
        minSdk = 26
    }
    buildTypes {
        // 12-2: the base's benchmarkRelease (made by the Baseline Profile plugin) needs a feature variant of the same
        // name. Without it the feature fell back to its release variant, built against the release base's R8 names,
        // and AiOrtEntry failed ART verification in a benchmarkRelease bundle (VerifyError: bg4 expected, bka found).
        create("benchmarkRelease") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
        }
    }
}

dependencies {
    implementation(project(":app-android"))
    implementation(project(":ai-ort"))
}
