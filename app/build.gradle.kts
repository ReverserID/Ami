import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing: look for the keystore at <repo>/keystore/ami-release.keystore
// + read passwords from keystore/ami-release.passwords (never committed).
// Falls back to the debug key when the keystore file is not present (CI / fresh clone).
val repoRoot = rootProject.projectDir
val releaseKeystore = repoRoot.resolve("keystore/ami-release.keystore")
val releasePasswords = repoRoot.resolve("keystore/ami-release.passwords")
val releaseSigningAvailable = releaseKeystore.exists() && releasePasswords.exists()
val releaseKeystoreProps = Properties().apply {
    if (releaseSigningAvailable) FileInputStream(releasePasswords).use { load(it) }
}

android {
    namespace = "io.github.reverserid.ami"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "io.github.reverserid.ami"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        ndk {
            abiFilters += setOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++20"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    ndkVersion = "30.0.16248370"

    if (releaseSigningAvailable) {
        signingConfigs {
            create("release") {
                storeFile = releaseKeystore
                storePassword = releaseKeystoreProps.getProperty("storePassword")
                keyAlias = "ami"
                keyPassword = releaseKeystoreProps.getProperty("storePassword") // PKCS12 ignores separate key password
            }
        }
    }

    buildTypes {
        release {
            // Engine/entry classes are referenced reflectively by LSPosed — no shrinking/renaming in v1.
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (releaseSigningAvailable) signingConfigs["release"] else signingConfigs["debug"]
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            merges += "META-INF/xposed/*"
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    compileOnly(libs.libxposed.api)
    implementation(libs.libxposed.service)
    implementation(libs.miuix.ui.android)
    implementation(libs.miuix.preference.android)
    implementation(libs.miuix.icons.symbol.android)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.rhino)
}
