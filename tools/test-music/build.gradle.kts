// A stand-in music app for tools/parent-test.py. It plays a tone, also with the screen off, and
// stops when it loses the sound, like a real one. It has Yoto's package name to get a tile on the
// home screen. Only built with -PtestMusic; never shipped.
plugins { id("com.android.application") }
android {
    namespace = "com.yotoplay.yoto"
    compileSdk = 36
    defaultConfig { minSdk = 28; targetSdk = 34; versionCode = 1; versionName = "test" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
