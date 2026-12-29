plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kover)
}

android {
    namespace = "dev.vic41148.somn.core.audio"
    compileSdk = 36

    defaultConfig {
        minSdk = 26

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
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
    implementation(project(":core:domain"))
    implementation(project(":core:data"))

    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.jtransforms)
    // LiteRT 1.0.1 has no Play dependency. Our YAMNet model is fetched over HTTPS by core:data's
    // YamnetModelRepository (checksum-verified) and loaded straight into
    // org.tensorflow.lite.Interpreter from a File (YamnetAudioClassifier.kt).
    implementation(libs.tensorflow.lite)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}

kover {
    reports {
        filters {
            excludes {
                classes("*_Factory*", "*_MembersInjector*", "*Hilt_*", "*.BuildConfig")
            }
        }
        verify {
            rule("core:audio coverage floor") {
                bound {
                    minValue.set(67)
                    coverageUnits.set(kotlinx.kover.gradle.plugin.dsl.CoverageUnit.LINE)
                }
                bound {
                    minValue.set(57)
                    coverageUnits.set(kotlinx.kover.gradle.plugin.dsl.CoverageUnit.BRANCH)
                }
            }
        }
    }
}
