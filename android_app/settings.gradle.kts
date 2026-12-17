// Cấu hình repository và danh sách module của project Android Final (TV3 - Final Sprint).
// Nhúng trực tiếp module Kotlin thuần :core_engine của TV4 (../core_engine) để gọi BlindNavCoreEngine.
pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "BlindNavAssist"
include(":app")
// Composite Build: liên kết trực tiếp ../core_engine của TV4 theo tọa độ vn.blindnav:core_engine
// mà không xung đột plugin classpath với AGP 9.x và không cần sửa core_engine/build.gradle.kts.
includeBuild("../core_engine")
