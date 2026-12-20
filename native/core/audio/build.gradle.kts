import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    // D29/D30/D31 queue payload (@Serializable PersistedQueue) lives in this module.
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.tsf.music.core.audio"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 24
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.useJUnitPlatform() }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Wave 5 — the Android audio core. Pure lock-test cores (queue, crossfade,
// DSP math, persistence, timers, haptics, prewarm, karaoke) run as plain
// JUnit 5 tests; the Media3 service, DSP AudioProcessors, cache and hidden
// PO-token WebView are real Android components compiled into the APK.
val media3Version = "1.9.4"

dependencies {
    api(project(":core:model"))
    api(project(":core:network"))
    api(project(":core:database"))
    implementation(project(":core:mindbeat"))
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation("androidx.media3:media3-common:$media3Version")
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version")
    implementation("androidx.media3:media3-datasource:$media3Version")
    implementation("androidx.media3:media3-datasource-okhttp:$media3Version")
    implementation("androidx.media3:media3-database:$media3Version")
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlin.test.junit5)
    testImplementation(libs.junit4)
    testRuntimeOnly(libs.junit.vintage.engine)
    testImplementation(libs.robolectric)
}
