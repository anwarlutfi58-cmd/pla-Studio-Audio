plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.pla.studioaudio"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.pla.studioaudio"
        minSdk = 26
        targetSdk = 34
        // versionCode naik mengikuti nomor run GitHub Actions supaya
        // update tidak pernah ditolak sebagai penurunan versi.
        val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        versionCode = 1000 + (runNumber ?: 0)
        versionName = if (runNumber != null) "1.0.$runNumber" else "1.0.0"
    }

    // Dua varian unduhan berlabel jelas: 64-bit dan 32-bit. Kode sama,
    // label ABI dibedakan supaya pengguna tidak salah unduh.
    flavorDimensions += "bit"
    productFlavors {
        create("g64") {
            dimension = "bit"
            ndk { abiFilters += "arm64-v8a" }
        }
        create("g32") {
            dimension = "bit"
            ndk { abiFilters += "armeabi-v7a" }
        }
    }

    signingConfigs {
        // Kunci rilis TETAP yang sama dengan semua aplikasi PLA:
        // dibaca dari environment yang diisi workflow dari secret repo.
        create("plaRelease") {
            val keystorePath = System.getenv("PLA_KEYSTORE_FILE")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("PLA_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("PLA_KEY_ALIAS")
                keyPassword = System.getenv("PLA_KEY_PASSWORD")
                    ?: System.getenv("PLA_KEYSTORE_PASSWORD")
            }
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (System.getenv("PLA_KEYSTORE_FILE").isNullOrBlank())
                signingConfigs.getByName("debug")
            else
                signingConfigs.getByName("plaRelease")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
