// The project's own Android Lint checks (2026-12-15): the rules that need to know a value's type, which the text rules of
// the structural tests (app-android/src/test/.../architecture) cannot see. :shared and :app-android run them in lintDebug,
// which the quality gate runs. Lint loads the classes itself, so they are compiled for the Kotlin and the JVM Lint runs on.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.detekt)
    id("futacha.detekt")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        // Lint runs the checks with the Kotlin library it brings (2.2 with Lint 32.5), older than the project's compiler.
        apiVersion.set(KotlinVersion.KOTLIN_2_2)
        languageVersion.set(KotlinVersion.KOTLIN_2_2)
    }
}

dependencies {
    compileOnly(libs.lint.api)
    compileOnly(libs.lint.checks)
    testImplementation(libs.lint.api)
    testImplementation(libs.lint.checks)
    testImplementation(libs.lint.tests)
    testImplementation(libs.junit)
}
