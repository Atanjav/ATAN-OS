plugins {
    id("com.android.application")
    id("com.chaquo.python")
}

val releaseStorePath = System.getenv("ATAN_KEYSTORE_PATH")
val releaseStorePassword = System.getenv("ATAN_KEYSTORE_PASSWORD")
val releaseKeyAlias = System.getenv("ATAN_KEY_ALIAS")
val releaseKeyPassword = System.getenv("ATAN_KEY_PASSWORD")
val hasReleaseSigning = listOf(
    releaseStorePath,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword
).all { !it.isNullOrBlank() }

android {
    namespace = "org.atanos.mobile"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.1"
        }
    }

    defaultConfig {
        applicationId = "org.atanos.system"
        minSdk = 24
        targetSdk = 34
        versionCode = 15
        versionName = "0.8.6-profile-alpha"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseStorePath!!)
                storeType = "PKCS12"
                storePassword = releaseStorePassword!!
                keyAlias = releaseKeyAlias!!
                keyPassword = releaseKeyPassword!!
            }
        }
    }

    buildTypes {
        getByName("debug") {
            // Install beside the existing ATAN OS app; never overwrite its data.
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
        }
        getByName("release") {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Kotlin 1.8+ bundles the JDK 7/8 extension classes in kotlin-stdlib.
// Exclude legacy split artifacts pulled transitively by older AndroidX libraries
// to prevent duplicate classes during Android packaging.
configurations.configureEach {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk7")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-jdk8")
}

dependencies {
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.core:core:1.13.1")
}

chaquopy {
    defaultConfig {
        version = "3.13"
    }
    sourceSets {
        getByName("main") {
            // ATAN-OS-APP/ATAN-SERVER is the canonical API source beside King Control.
            srcDir("../ATAN-SERVER")
        }
    }
}
