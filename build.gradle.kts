plugins {
    // AGP 8.13 is the newest 8.x line; it supports up to API 36 and needs Gradle 8.13 or newer (the workflow uses 8.13).
    id("com.android.application") version "8.13.2" apply false
    // Kotlin 2.2.x works with Gradle 8.13 and AGP 8.13 (R8 in AGP 8.13.2 reads Kotlin 2.x metadata).
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
}
