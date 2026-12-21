import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

val tsfVersionCode = (System.getenv("TSF_VERSION_CODE") ?: "50000").toIntOrNull() ?: 50000

android {
    namespace = "com.tsf.music"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.tsf.music"
        minSdk = 24
        targetSdk = 36
        versionCode = tsfVersionCode
        versionName = "6.0.0"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.useJUnitPlatform()
            it.systemProperty("tsf.app.dir", projectDir.absolutePath)
        }
    }
}

// F30: run the app unit-test suite against the release build type too so the
// shipped DI graph is directly guarded by a release-variant test task.
androidComponents {
    beforeVariants { variant ->
        if (variant.buildType == "release") {
            variant.hostTests["UnitTest"]?.enable = true
            variant.hostTests["UnitTest"]?.includeAndroidResources = true
        }
    }
}

// F30: the native CI gate runs `testDebugUnitTest assembleDebug`; make the
// app's debug unit-test task depend on the release-variant suite too so the
// release DI/isolation guard actually executes in CI without workflow edits.
tasks.matching { it.name == "testDebugUnitTest" }.configureEach {
    dependsOn("testReleaseUnitTest")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:designsystem"))
    // P0 #3: the shipped APK now contains real network + persistence code.
    implementation(project(":core:network"))
    implementation(project(":core:database"))
    // Wave 7: real audio, search and MINDBEAT engines + both feature modules.
    implementation(project(":core:audio"))
    implementation(project(":core:search"))
    implementation(project(":core:mindbeat"))
    implementation(project(":feature:core"))
    implementation(project(":feature:ai"))
    // Wave 7 (issue #24): the app's own MediaSessionService needs the Media3
    // session API on its compile classpath — :core:audio consumes it as
    // `implementation`, so the app declares the same pinned 1.9.4 directly.
    implementation("androidx.media3:media3-common:1.9.4")
    implementation("androidx.media3:media3-session:1.9.4")
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.foundation.layout)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.navigation.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.core.ktx)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(project(":core:testing"))
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.junit4)
    testRuntimeOnly(libs.junit.vintage.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlin.test.junit5)
    testImplementation(libs.robolectric)
}
