// Mustache OS Parent Controls: the grown-up's phone app that controls a Mustache OS player.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.eviandalestudios.mustache.parent"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.eviandalestudios.mustacheosparentcontrols" // permanent after the first Play upload
        minSdk = 26
        targetSdk = 36
        // Every upload to Google Play needs a higher code.
        versionCode = 1
        versionName = "0.1.0"
    }
    // Google Play gets a bundle signed with the studio's upload key, named only by environment
    // variables. Without them the release build is unsigned.
    val uploadKey = System.getenv("PLAY_UPLOAD_KEYSTORE")
    if (uploadKey != null) {
        signingConfigs.create("upload") {
            storeFile = file(uploadKey)
            storePassword = System.getenv("PLAY_UPLOAD_PASSWORD")
            keyAlias = System.getenv("PLAY_UPLOAD_ALIAS") ?: "upload"
            keyPassword = System.getenv("PLAY_UPLOAD_PASSWORD")
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("upload")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":link"))
    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // Reads the QR code on the phone itself. Google's scanner would send usage data to Google.
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
}
