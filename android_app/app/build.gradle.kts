// Cấu hình build cho module :app (TV3 - Ngày 1: App khung + Mock Detector + Mock Depth).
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
        versionName = "0.1.0-day1-mock"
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

    testImplementation(libs.junit)
}
