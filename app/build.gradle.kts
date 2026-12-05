plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    lint { abortOnError = false; checkReleaseBuilds = false }
    namespace = "com.anas.camera"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.anas.camera"
        minSdk = 29
        targetSdk = 34
        versionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = "1." + (System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1)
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
            signingConfig = signingConfigs.getByName("fixed")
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
