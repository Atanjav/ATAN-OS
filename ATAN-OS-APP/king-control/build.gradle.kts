plugins {
    id("com.android.application")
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
    namespace = "org.atanos.controlcenter"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.atanos.controlcenter"
        minSdk = 24
        targetSdk = 34
        versionCode = 9
        versionName = "1.0.2-alpha09"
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

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        getByName("debug") {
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
}

dependencies {
    implementation("androidx.core:core:1.13.1")
}
