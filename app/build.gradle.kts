plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.sharan.tubenest"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.sharan.tubenest"
        minSdk = 24
        targetSdk = 34
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("VERSION_CODE") ?: "1")
        // yt-dlp, Python and ffmpeg are native: phones are arm64, older ones armv7.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }

    signingConfigs {
        create("test") {
            val path = System.getenv("TEST_KEYSTORE_PATH")
            if (path != null) {
                storeFile = file(path)
                storePassword = "android"
                keyAlias = "test"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (System.getenv("TEST_KEYSTORE_PATH") != null)
                signingConfigs.getByName("test") else signingConfigs.getByName("debug")
        }
    }

    // youtubedl-android unpacks its Python/ffmpeg zips from the native lib folder.
    packaging { jniLibs { useLegacyPackaging = true } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    val ytdl = "0.18.1"
    implementation("io.github.junkfood02.youtubedl-android:library:$ytdl")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$ytdl")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
}
