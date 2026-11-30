buildscript {
    dependencies {
        // AGP 9 has Kotlin built in; this pins the Kotlin version it uses.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

apply(from = "gradle/bippic-version.gradle.kts")
