// core_engine: Kotlin thuần, KHÔNG phụ thuộc Android SDK.
// Chạy test trên máy tính:  ./gradlew test   (Windows: .\gradlew.bat test)
plugins {
    kotlin("jvm") version "2.2.10"
}

group = "vn.blindnav"
version = "0.1.0"

repositories {
    mavenCentral()
}

dependencies {
    testImplementation(kotlin("test"))
}

// Biên dịch ra bytecode Java 17 để app Android (TV3) dùng lại được; máy build chỉ cần JDK 17 trở lên.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = false
    }
}
