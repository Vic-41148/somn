plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kover)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.ksp)
}

android {
    namespace = "dev.vic41148.somn.feature.settings"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        // Robolectric tests resolve this module's strings (import warnings), so the
        // merged resources must be on the unit-test classpath.
        unitTests.isIncludeAndroidResources = true
    }

    flavorDimensions += "channel"
    productFlavors {
        create("standalone") {
            dimension = "channel"
        }
        create("store") {
            dimension = "channel"
        }
    }
}

dependencies {
    implementation(project(":core:audio"))
    implementation(project(":core:data"))
    implementation(project(":core:domain"))
    implementation(project(":core:notifications"))
    implementation(project(":core:ui"))
    // Restore guard (1.10): SettingsViewModel reads SleepTrackingService.trackingState
    // so a restore can refuse while tracking could still write epochs.
    implementation(project(":feature:tracking"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.core.ktx)
    implementation(libs.appcompat)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.coroutines.android)
    implementation(libs.datastore.preferences)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    // CameraX for QR setup
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)

    // QR decoding for NAS/alarm setup (zxing-cpp — no Google Play Services)
    implementation(libs.zxingcpp)

    // WorkManager for NAS sync triggers
    implementation(libs.work.runtime)

    // zxcvbn strength gate for user-chosen backup passphrases
    implementation(libs.zxcvbn)

    // Credential capability check before enabling App Lock
    implementation(libs.biometric)

    // Tests — guardedCollect flow-failure guard (collectInto's exception-proofing)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // Robolectric wipe/backup-lock tests drive the real SettingsViewModel.
    testImplementation(libs.truth)
    testImplementation(libs.robolectric)
    testImplementation(libs.room.runtime)
    testImplementation(libs.room.ktx)
    testImplementation(libs.androidx.test.core)
    testImplementation(project(":core:health"))
    testImplementation(libs.work.testing)
}
