// Cấu hình build cho module :app (TV3 - Ngày 5 / Thứ 6: Voice Onboarding + IMU Gait LPF + YOLO26n + CameraX FGS + NPU Spike).
// Sử dụng compileSdk = 37 và buildToolsVersion = 36.0.0 khớp với Android SDK đang cài trên máy.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.blindnav.assist"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.blindnav.assist"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.5.0-day5-onboarding"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
    }

    // Không nén file .tflite trong assets để LiteRT mmap trực tiếp, giảm RAM và độ trễ khởi tạo.
    androidResources {
        noCompress += "tflite"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)

    // CameraX (Ngày 2 / Thứ 3): ImageAnalysis Portrait 30 FPS, ống kính chính 1x, KEEP_ONLY_LATEST
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // Foreground Service (Ngày 3 / Thứ 4): gắn vòng đời CameraX vào Service để chạy nền trong túi đeo
    implementation(libs.androidx.lifecycle.service)

    // LiteRT + GPU Delegate (Ngày 3 / Thứ 4): NPU Spike đo P50/P95 (L ≤ 150 ms) cho Depth
    implementation(libs.litert)
    implementation(libs.litert.gpu)
    implementation(libs.litert.gpu.api)

    testImplementation(libs.junit)
}
