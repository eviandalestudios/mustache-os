plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// CI / tools pass -PversionCode=N so every sideloaded build upgrades in place.
val appVersionCode = (providers.gradleProperty("versionCode").orNull ?: "1").toInt()

android {
    namespace = "com.uskali.spotkiosk"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.uskali.spotkiosk"
        minSdk = 28          // HiFi Walker G7 actually ships Android 9 (API 28)
        targetSdk = 36
        versionCode = appVersionCode
        // The human version comes from the VERSION file (e.g. 0.2.0); release.ps1 bumps versionCode.
        versionName = rootProject.file("VERSION").takeIf { it.exists() }?.readText()?.trim()?.ifEmpty { null }
            ?: "0.1.$appVersionCode"
        // Where "Update Mustache OS" looks. Only tests override it (tools/update-test.py).
        val updateUrl = providers.gradleProperty("updateUrl").orNull
            ?: "https://api.github.com/repos/eviandalestudios/mustache-os/releases/latest"
        buildConfigField("String", "UPDATE_URL", "\"$updateUrl\"")
        manifestPlaceholders["cleartext"] = updateUrl.startsWith("http://").toString()
    }
    // One stable key for debug AND release: a device owner can only be updated by an APK
    // signed with the same key, so per-machine debug keys would brick updates.
    // Make your own key once (see README "Signing key") and keep it safe. The passwords come
    // from ~/.gradle/gradle.properties (MOS_STORE_PASSWORD, MOS_KEY_PASSWORD), never from this file.
    val keystore = rootProject.file(providers.gradleProperty("MOS_KEYSTORE").orNull ?: "keystore/mustacheos.jks")
    val storePw = providers.gradleProperty("MOS_STORE_PASSWORD").orNull
    val keyPw = providers.gradleProperty("MOS_KEY_PASSWORD").orNull ?: storePw
    val haveKey = keystore.exists() && storePw != null
    if (!haveKey) logger.warn("MustacheOS: no signing key set up; using the throwaway Android debug key. " +
        "A device provisioned with this build cannot be updated with a build signed by another key.")
    signingConfigs {
        if (haveKey) create("mustache") {
            storeFile = keystore
            storePassword = storePw
            keyAlias = providers.gradleProperty("MOS_KEY_ALIAS").orNull ?: "mustacheos"
            keyPassword = keyPw
        }
    }
    buildTypes {
        debug {
            if (haveKey) signingConfig = signingConfigs.getByName("mustache")
        }
        release {
            isMinifyEnabled = false
            signingConfig = if (haveKey) signingConfigs.getByName("mustache") else signingConfigs.getByName("debug")
        }
    }
    buildFeatures {
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":link"))
    implementation("com.google.zxing:core:3.5.4") // draws the pairing QR code
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
