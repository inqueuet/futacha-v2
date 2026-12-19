pluginManagement {
    // Phase 13: the convention plugins (futacha.android.base, futacha.detekt).
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        maven("https://maven.pkg.jetbrains.space/public/p/compose/dev")
        gradlePluginPortal()
    }
}
// 12-4: R8 pinned past the one AGP 9.5.1 and 9.5.3 bundle (9.5.29). 9.5.29 put an int and an object in one register of compat
// mode's catalog composable (CompatibilityAppKt, "copy-reference v11<-v264 type=BooleanConstant"), and ART rejected
// the class on the device (VerifyError when compat mode opens; benchmarkRelease of 2026-12-04, release not then).
// On the settings classpath so the plugins of every project see the same R8.
buildscript {
    repositories {
        google {
            content { includeGroup("com.android.tools") }
        }
    }
    dependencies {
        classpath("com.android.tools:r8:9.5.34")
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://maven.pkg.jetbrains.space/public/p/compose/dev")
    }
}

rootProject.name = "futacha"
include(":app-android")
include(":app-wear")
include(":baselineprofile")
include(":shared")
include(":core-wearable")
include(":ai-ort")
include(":feature_ai")
// The project's own Android Lint checks: rules that need the types, which the text rules of the structural tests cannot see.
include(":lint-rules")

