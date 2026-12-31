import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    sourceSets.getByName("main").kotlin.directories.add("../shared/src/main/java")
    namespace = "app.bippic.tv"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.bippic.tv"
        minSdk = 28          // Fire OS 7 (Android 9) on the living-room TV
        targetSdk = 35
        versionCode = rootProject.extra["bipBuild"] as Int
        versionName = rootProject.extra["bipVersion"] as String
        // No built-in server address: the app asks for the user's own server on first launch.
        buildConfigField("String", "SERVER_URL", "\"\"")
        buildConfigField("String", "LAN_URL", "\"\"")
        buildConfigField("String", "LAN_ADDRESS", "\"\"")
    }

    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    fun secret(name: String): String? = System.getenv(name) ?: keystoreProps.getProperty(name)
    val hasReleaseKey = secret("BIPPIC_KEYSTORE") != null
    signingConfigs {
        if (hasReleaseKey) create("release") {
            storeFile = rootProject.file(secret("BIPPIC_KEYSTORE")!!)
            storePassword = secret("BIPPIC_KEYSTORE_PASSWORD")
            keyAlias = secret("BIPPIC_KEY_ALIAS")
            keyPassword = secret("BIPPIC_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (providers.gradleProperty("bip.publicUnsigned").orNull == "true") null
            else if (hasReleaseKey) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }   // buildConfig: empty server addresses
    lint { abortOnError = false; checkReleaseBuilds = false }

    // Plain JVM unit tests of pure functions (connect links, certificate pins).
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all { it.useJUnitPlatform() }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.coil.compose)
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.zxing.core)      // the "link a phone" QR code
    implementation(libs.media3.exoplayer)  // videos, streamed through the family server
    implementation(libs.media3.ui)
    implementation(libs.media3.okhttp)     // same HTTPS client (home-network address, certificate checks)
}

// Unit tests: ./gradlew :tv:testOpenDebugUnitTest
dependencies {
    testImplementation(platform("org.junit:junit-bom:5.14.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
