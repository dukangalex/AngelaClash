import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.chainbox.clash"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "io.chainbox.clash"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "0.2.1-concept"
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=none"
            }
        }
    }

    // Original repository signing path, unchanged: release.keystore +
    // signing.properties at repo root, injected by CI from secrets
    // (SIGNING_KEYSTORE_BASE64 etc.). Never create a new keystore.
    signingConfigs {
        val signingProps = rootProject.file("signing.properties")
        if (signingProps.exists()) {
            create("release") {
                val prop = Properties().apply {
                    signingProps.inputStream().use(this::load)
                }
                storeFile = rootProject.file("release.keystore")
                storePassword = prop.getProperty("keystore.password")
                keyAlias = prop.getProperty("key.alias")
                keyPassword = prop.getProperty("key.password")
                if (storePassword.isNullOrBlank() || keyAlias.isNullOrBlank() ||
                    keyPassword.isNullOrBlank()) {
                    throw GradleException(
                        "signing.properties must set keystore.password, key.alias, and key.password")
                }
                if (storeFile?.isFile != true) {
                    throw GradleException(
                        "release.keystore is missing. Release builds do not use the debug key.")
                }
            }
        }
    }

    buildTypes {
        debug {
            // Concept build installs beside the production app, never over it.
            applicationIdSuffix = ".concept"
            versionNameSuffix = "-concept"
            // Pin the concept debug key so trial builds upgrade in place
            // instead of failing with a signature mismatch when the build
            // machine's default ~/.android/debug.keystore changes.
            // concept-debug.keystore is gitignored (*.keystore) and is NOT
            // the release key; release signing stays on the original path.
            val conceptDebugKey = rootProject.file("concept-debug.keystore")
            if (conceptDebugKey.isFile) {
                signingConfig = signingConfigs.create("conceptDebug") {
                    storeFile = conceptDebugKey
                    storePassword = "android"
                    keyAlias = "androiddebugkey"
                    keyPassword = "android"
                }
            }
        }
        release {
            isMinifyEnabled = false
            val releaseSigning = signingConfigs.findByName("release")
            val wantsRelease = gradle.startParameter.taskNames.any {
                it.contains("Release", ignoreCase = true)
            }
            if (wantsRelease && releaseSigning == null) {
                throw GradleException(
                    "Release builds require signing.properties and release.keystore. " +
                        "Refusing to sign AngelaClash with the debug certificate.")
            }
            signingConfig = releaseSigning ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
