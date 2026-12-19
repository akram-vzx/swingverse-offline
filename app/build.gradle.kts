plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.swingverse.offline"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.swingverse.offline"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "2.3"
    }

    // One fixed key for every build, so a new APK always installs over the old one.
    signingConfigs {
        create("swingverse") {
            storeFile = rootProject.file("swingverse.keystore")
            storePassword = "swingverse2026"
            keyAlias = "swingverse"
            keyPassword = "swingverse2026"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("swingverse")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("swingverse")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
