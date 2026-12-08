// Phase 13 (owner 2026-12-07): the convention plugins every module shares (build-logic). Included from the root
// settings' pluginManagement, so a module applies them by id like any other plugin.
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "build-logic"
include(":convention")
