plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    lint { abortOnError = false; checkReleaseBuilds = false }
    namespace = "com.anas.camera"
    compileSdk = 34
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "com.anas.camera"
        minSdk = 29
        targetSdk = 34
        versionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = "1." + (System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1)
        // The native model loader is built again: the Real-ESRGAN switch is back, off by
        // default, and it needs the ncnn JNI bridge for the 33 MB network.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    androidResources {
        // the model is read straight out of the APK by the native loader; compressing it
        // would mean unpacking 33 MB into the data directory on install
        noCompress += listOf("bin", "param")
    }

    signingConfigs {
        create("fixed") {
            storeFile = file("../anas-camera.keystore")
            storePassword = "deviceagent"
            keyAlias = "deviceagent"
            keyPassword = "deviceagent"
            // his installer rejected a v2-only file once, so every scheme is present
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            signingConfig = if (file("../anas-camera.keystore").exists()) {
                signingConfigs.getByName("fixed")
            } else {
                // Local/test fallback only. Production releases should use the private key.
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
}
