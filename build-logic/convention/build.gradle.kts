plugins {
    `kotlin-dsl`
}

// The plugins themselves come from the module that applies a convention (its plugins block, the versions in
// gradle/libs.versions.toml); here they are only compiled against, as in the Android samples' build-logic.
dependencies {
    compileOnly(libs.android.gradle.api)
    compileOnly(libs.kotlin.gradle.plugin.api)
    compileOnly(libs.detekt.gradle.plugin)
}

gradlePlugin {
    plugins {
        register("androidBase") {
            id = "futacha.android.base"
            implementationClass = "AndroidBaseConventionPlugin"
        }
        register("detekt") {
            id = "futacha.detekt"
            implementationClass = "DetektConventionPlugin"
        }
    }
}
