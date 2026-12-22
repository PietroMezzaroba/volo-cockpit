import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The upload key for Google Play stays outside the project; without it the release build is simply left unsigned.
val signing = Properties().apply {
    File(System.getProperty("user.home"), ".config/officina-icaro/firma.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "com.pietro.cockpit"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.pietro.cockpit.rust"
        minSdk = 24
        targetSdk = 36
        versionCode = 5
        versionName = "2.0.1"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    if (!signing.isEmpty) signingConfigs.create("play") {
        storeFile = file(signing.getProperty("storeFile"))
        storePassword = signing.getProperty("storePassword")
        keyAlias = signing.getProperty("keyAlias")
        keyPassword = signing.getProperty("keyPassword")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("play")
        }
        // -PvoloFoto: a separate copy for the pictures, so the installed app and its flights stay out of them
        debug { if (providers.gradleProperty("voloFoto").isPresent) applicationIdSuffix = ".foto" }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.graphics:graphics-shapes:1.1.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")

    // UniFFI Kotlin runtime (JNA 5.17+ AAR with 16 KB page-size alignment for Android 15/16)
    implementation("net.java.dev.jna:jna:5.17.0@aar")

    // OpenStreetMap offline/online dark map for Cellular Tower & Trail view
    implementation("org.osmdroid:osmdroid-android:6.1.20")
}
