import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

android {
    namespace = "com.tftcoach.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.tftcoach.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 7
        versionName = "1.0.6"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Filter native libraries to arm64-v8a only (matches TFT Mobile 64-bit devices & keeps APK < 25MB)
        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    val localKeystoreProps = Properties().apply {
        val propsFile = rootProject.file("keystore.properties")
        if (propsFile.isFile) {
            propsFile.inputStream().use { load(it) }
        }
    }

    val resolvedKeystorePath = localKeystoreProps.getProperty("storeFile")?.trim().takeUnless { it.isNullOrEmpty() }
        ?: System.getenv("KEYSTORE_PATH")?.trim().takeUnless { it.isNullOrEmpty() }
    val resolvedKeystoreFile = resolvedKeystorePath?.let { path ->
        val candidate = File(path)
        if (candidate.isAbsolute) candidate else rootProject.file(path)
    }
    val resolvedStorePassword = localKeystoreProps.getProperty("storePassword")?.trim().takeUnless { it.isNullOrEmpty() }
        ?: System.getenv("KEYSTORE_PASSWORD")
    val resolvedKeyAlias = localKeystoreProps.getProperty("keyAlias")?.trim().takeUnless { it.isNullOrEmpty() }
        ?: System.getenv("KEY_ALIAS")
    val resolvedKeyPassword = localKeystoreProps.getProperty("keyPassword")?.trim().takeUnless { it.isNullOrEmpty() }
        ?: System.getenv("KEY_PASSWORD")

    val hasLocalReleaseKeystore = resolvedKeystoreFile != null &&
        resolvedKeystoreFile.isFile &&
        !resolvedStorePassword.isNullOrBlank() &&
        !resolvedKeyAlias.isNullOrBlank() &&
        !resolvedKeyPassword.isNullOrBlank()

    signingConfigs {
        create("release") {
            if (hasLocalReleaseKeystore) {
                storeFile = resolvedKeystoreFile
                storePassword = resolvedStorePassword
                keyAlias = resolvedKeyAlias
                keyPassword = resolvedKeyPassword
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasLocalReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                // Fallback signing only when no local keystore.properties is present on a fresh clone.
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "/META-INF/LICENSE*",
                "/META-INF/NOTICE*",
                "/META-INF/*.kotlin_module",
                "DebugProbesKt.bin"
            )
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
            all { test ->
                // Use Google's official Maven Central mirror so Robolectric android-all downloads
                // remain reliable on shared CI runners without Maven Central HTTP 429 rate limits.
                test.systemProperty(
                    "robolectric.dependency.repo.url",
                    "https://maven-central.storage-download.googleapis.com/maven2"
                )
                test.systemProperty(
                    "robolectric.dependency.repo.id",
                    "google-maven-central-mirror"
                )
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.coroutines.FlowPreview"
        )
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    // Core & Lifecycle
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)

    // Jetpack Compose (Material 3)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Room Database (SQLite + WAL + Coroutines/Flow)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Coroutines & Serialization
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.kotlinx.serialization.json)

    // Networking & SSE Streaming
    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    debugImplementation(libs.okhttp.logging)
    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)

    // Security (EncryptedSharedPreferences)
    implementation(libs.androidx.security.crypto)

    // Lightweight OCR (Play Services thin client - NO bundled OCR model, NO OpenCV)
    implementation(libs.play.services.mlkit.text.recognition)

    // Unit & Room Database Tests
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.okhttp.mockwebserver)
}
