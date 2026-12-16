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
        // OWNER REQUIREMENT [R19] (README, "Protected requirements"): the app must work from Android 6.0 (API 23) up to the newest Android.
        // Do not raise minSdk, and do not call an Android function that is newer than API 23 without an `if (Build.VERSION.SDK_INT >= n)`
        // guard (the lint step of the workflow reports every such call). Ask the owner first.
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
    // ADDED [16 Dec 2026, "works from Android 6 to the newest"]: Android Lint, part of the Android Gradle plugin (a build tool on the build
    // machine, NOT a library inside the app, so the "no extra libraries" rule is kept). The GitHub workflow runs `gradle lintDebug` after the
    // build and uploads the report. Only the API-level checks are on: NewApi = a call that exists only on an Android newer than minSdk 23 and is
    // not inside an `if (Build.VERSION.SDK_INT >= n)`; InlinedApi = the same for constants; ObsoleteSdkInt = a version test that minSdk 23 already
    // makes pointless. abortOnError = false: a finding never stops the APK build, it is only reported. The code cannot be run on an old phone
    // here, so this report is the machine check of every API level between 23 and 36.
    lint {
        abortOnError = false
        checkOnly += setOf("NewApi", "InlinedApi", "ObsoleteSdkInt")
        htmlReport = true
        xmlReport = true
        textReport = false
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
