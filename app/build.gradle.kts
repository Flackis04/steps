plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.steppop"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.steppop"
        minSdk = 26
        targetSdk = 35
        versionCode = 7
        versionName = "1.6"
    }

    // One fixed key for every build (Android Studio and GitHub), so installing a newer
    // version updates the app in place and keeps your step history and photos.
    signingConfigs {
        create("steppop") {
            storeFile = file("steppop.keystore")
            storePassword = "steppop"
            keyAlias = "steppop"
            keyPassword = "steppop"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("steppop")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("steppop")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

// No libraries needed: the app only uses the Android framework.
dependencies {
}
