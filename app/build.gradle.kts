plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// OWNER CHOICE [15 Dec 2026]: the release signing system is switched off for now (no keystore, no secrets). The old code is kept
// below as comments; remove the "// " in front of it (and the matching blocks in .github/workflows/build.yml) to switch it on again.
// // ---- Release signing -------------------------------------------------------------------------------------------------
// // The signing data is NEVER stored in the repository. GitHub Actions decodes the keystore secret into a temporary file and
// // passes these four values as environment variables. If any is missing (for example a local build) the release build is signed
// // with the debug key instead, so the build still succeeds and the APK still installs.
// val envKeystoreFile: String? = System.getenv("ANDROID_KEYSTORE_FILE")
// val envKeystorePassword: String? = System.getenv("ANDROID_KEYSTORE_PASSWORD")
// val envKeyAlias: String? = System.getenv("ANDROID_KEY_ALIAS")
// val envKeyPassword: String? = System.getenv("ANDROID_KEY_PASSWORD")
// val hasReleaseSigning: Boolean = !envKeystoreFile.isNullOrBlank() && file(envKeystoreFile).exists() &&
//     !envKeystorePassword.isNullOrBlank() && !envKeyAlias.isNullOrBlank() && !envKeyPassword.isNullOrBlank()

// versionCode must rise on every build: GitHub's run number does that. A local build keeps the old fixed value.
val buildRunNumber: Int? = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()

android {
    namespace = "com.anyapps.anyboard"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.anyapps.anyboard"
        minSdk = 23
        targetSdk = 36
        versionCode = buildRunNumber ?: 3
        versionName = "0.3"
    }
    // signingConfigs {
    //     if (hasReleaseSigning) {
    //         create("release") {
    //             storeFile = file(envKeystoreFile!!)
    //             storePassword = envKeystorePassword
    //             keyAlias = envKeyAlias
    //             keyPassword = envKeyPassword
    //         }
    //     }
    // }
    buildTypes {
        release {
            isMinifyEnabled = false
            // OLD (signing off): signingConfig = if (hasReleaseSigning) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
            signingConfig = signingConfigs.getByName("debug")   // a local release build is signed with the debug key; no secret anywhere
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
// Kotlin 2.2 removed the old kotlinOptions { } block; this is its replacement.
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
// DEPENDENCIES [14 Dec 2026, owner rule: no extra libraries]: there is deliberately NO dependencies { } block in this project.
// The only library inside the app is Kotlin's own standard library, which the Kotlin plugin adds by itself and which was already
// there before (it is what lets any Kotlin code run). The plugin versions in the root build.gradle.kts, Gradle and the GitHub
// Actions steps are BUILD TOOLS on the build machine; none of them is packed into the APK / AAB.
