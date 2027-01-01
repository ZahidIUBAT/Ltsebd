import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Version can be injected by CI (-PappVersionName / -PappVersionCode, resolved
// from BUILD_VERSION.txt or a v* tag); local builds fall back to BUILD_VERSION.txt
// and finally to 1.0.0 / 1.
fun versionFileValue(index: Int): String? {
    val f = rootProject.file("BUILD_VERSION.txt")
    if (!f.isFile) return null
    val line = f.readLines().getOrNull(index)?.trim()
    return line?.takeIf { it.isNotEmpty() }
}

android {
    namespace = "com.example.tinyasrvoice"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.tinyasrvoice"
        minSdk = 26
        targetSdk = 35
        versionCode = (findProperty("appVersionCode") as? String)?.toIntOrNull()
            ?: versionFileValue(1)?.toIntOrNull()
            ?: 1
        versionName = (findProperty("appVersionName") as? String)
            ?: versionFileValue(0)
            ?: "1.0.0"

        // TinyASR engine is built for arm64 only (see scripts/build-engine.sh).
        ndk {
            abiFilters += "arm64-v8a"
        }

        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=none"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            // v1: no shrinking. R8 rules for native entry points can be added
            // together with a tuned keep-rules file later.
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

    kotlinOptions {
        jvmTarget = "17"
    }

    // Fail early with an actionable message if the Rust static library has not
    // been built yet, instead of a cryptic CMake imported-target error.
    val engineLib = file("src/main/cpp/lib/arm64-v8a/libtinyasr.a")
    if (!engineLib.isFile) {
        logger.warn(
            "libtinyasr.a not found at ${engineLib.path}. " +
                "Run scripts/build-engine.sh first (CI does this automatically)."
        )
    }
}

dependencies {
    // No AndroidX dependencies: system-wide voice services and the programmatic
    // UI only need framework APIs, which keeps the APK tiny.
}
