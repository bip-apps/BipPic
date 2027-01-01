import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    sourceSets.getByName("main").kotlin.directories.add("../shared/src/main/java")
    namespace = "app.bippic"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.bippic"
        minSdk = 29          // Android 10+
        targetSdk = 35
        // Set in VERSION (see gradle/bippic-version.gradle.kts); never by hand here.
        versionCode = rootProject.extra["bipBuild"] as Int
        versionName = rootProject.extra["bipVersion"] as String
        // No built-in server address: the app asks for the user's own server on first launch.
        buildConfigField("boolean", "CIRCLES", "true")
        buildConfigField("String", "SERVER_URL", "\"\"")
        buildConfigField("String", "PRIVATE_URL", "\"\"")
    }

    // Own release key from CI secrets or keystore.properties; the debug key otherwise.
    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    fun secret(name: String): String? = System.getenv(name) ?: keystoreProps.getProperty(name)
    val hasReleaseKey = secret("BIPPIC_KEYSTORE") != null

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = rootProject.file(secret("BIPPIC_KEYSTORE")!!)
                storePassword = secret("BIPPIC_KEYSTORE_PASSWORD")
                keyAlias = secret("BIPPIC_KEY_ALIAS")
                keyPassword = secret("BIPPIC_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            versionNameSuffix = "-preview"
            // Same permanent key as the release when available, so the preview can be updated in
            // place (CI's throwaway debug key changes on every build).
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
        }
        release {
            isMinifyEnabled = false
            signingConfig = if (providers.gradleProperty("bip.publicUnsigned").orNull == "true") null
            else if (hasReleaseKey) signingConfigs.getByName("release")
            else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true   // empty server addresses (asked on first launch)
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    // Plain JVM unit tests of pure functions (connect links, certificate pins).
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all { it.useJUnitPlatform() }
    }

    packaging {
        resources {
            excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.kotlin_module")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // Phone-only SSH provisioning transport (never included in the TV app).
    implementation("com.github.mwiede:jsch:2.28.9")
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.work)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.browser)
    implementation(libs.maplibre)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.datasource)
    implementation(libs.media3.okhttp)     // videos through the same HTTPS client (pinned certificate for a home-only server)
    implementation(libs.coil.compose)
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    // QR scanner for pairing with the home server (no Google services).
    implementation(libs.zxing.embedded)
    implementation(libs.zxing.core)
    // libsodium, the only crypto library allowed (AGENTS.md). The @aar forms carry the native
    // libraries; lazysodium-android's README asks for exactly these two lines.
    implementation("com.goterl:lazysodium-android:${libs.versions.lazysodium.get()}@aar")
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
}

// Unit tests: ./gradlew :app:testOpenDebugUnitTest
dependencies {
    testImplementation(platform("org.junit:junit-bom:5.14.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
