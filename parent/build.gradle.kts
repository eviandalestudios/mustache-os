// Mustache Parent: the grown-up's phone app that controls a Mustache OS player.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.eviandalestudios.mustache.parent"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.eviandalestudios.mustacheparent" // permanent after the first Play upload
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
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
    // Google's scanner screen: reads the QR code without this app needing the camera permission.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
}
