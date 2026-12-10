plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.anyapps.anyboard"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.anyapps.anyboard"
        minSdk = 23
        targetSdk = 34
        versionCode = 2
        versionName = "0.2"
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
// No third-party dependencies (only the Kotlin stdlib added by the Kotlin plugin).
