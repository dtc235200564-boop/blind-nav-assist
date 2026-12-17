// Cấu hình build cho module :app (TV3 - Final Sprint: APK Final 100% On-Device + :core_engine TV4).
plugins {
    alias(libs.plugins.android.application)
}

// Tự động đồng bộ Single Source of Truth của TV1 (classes.yaml) và TV2 (device_calibration.json)
// vào assets lúc build mà không sao chép thừa hay sửa file gốc của thành viên khác.
val generatedTeamAssetsDir = layout.buildDirectory.get().asFile.resolve("generated/teamAssets")
val syncTeamConfigsToAssets = tasks.register<Copy>("syncTeamConfigsToAssets") {
    from(rootProject.file("../ai_pipeline/classes.yaml")) {
        into("config")
    }
    from(rootProject.file("../ai_pipeline/depth/data/device_calibration.json")) {
        into("config")
    }
    into(generatedTeamAssetsDir)
}

android {
    namespace = "com.blindnav.assist"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.blindnav.assist"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "1.0.0-final"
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

    sourceSets {
        getByName("main") {
            assets.directories.add(generatedTeamAssetsDir.absolutePath)
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

tasks.named("preBuild") {
    dependsOn(syncTeamConfigsToAssets)
}

dependencies {
    // Module Kotlin thuần của TV4 qua Composite Build (includeBuild("../core_engine"))
    implementation("vn.blindnav:core_engine")

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)

    // CameraX: ImageAnalysis Portrait 30 FPS, ống kính chính 1x, KEEP_ONLY_LATEST
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // Foreground Service: chạy nền CameraX + IMU + CoreEngine trong túi đeo
    implementation(libs.androidx.lifecycle.service)

    // LiteRT + GPU Delegate: chạy song song YOLO26n VN-12 & Depth trên OnePlus Ace 3V
    implementation(libs.litert)
    implementation(libs.litert.gpu)
    implementation(libs.litert.gpu.api)

    testImplementation(libs.junit)
}
