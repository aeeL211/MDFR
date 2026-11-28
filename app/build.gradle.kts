plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "aeeL.MDFR"
    compileSdk = 36

    defaultConfig {
        applicationId = "aeeL.MDFR"
        minSdk = 23
        targetSdk = 36
        versionCode = 4
        versionName = "1.0.3"
    }

    signingConfigs {
        val keystorePath = System.getenv("MDFR_KEYSTORE_PATH")
        if (!keystorePath.isNullOrBlank() && file(keystorePath).exists()) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("MDFR_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("MDFR_KEY_ALIAS")
                keyPassword = System.getenv("MDFR_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
                ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = false
    }
}
