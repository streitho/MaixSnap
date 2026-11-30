import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

// Auto-detect host Python so Chaquopy 17+ matches buildPython minor version on Termux or Desktop
fun detectHostPython(): Pair<String, String> {
    val termuxPy = File("/data/data/com.termux/files/usr/bin/python3")
    val candidates = buildList {
        System.getenv("MAIXSNAP_BUILD_PYTHON")?.takeIf { it.isNotBlank() }?.let { add(it) }
        if (termuxPy.exists()) add(termuxPy.absolutePath)
        add("python3")
        add("python")
    }
    for (cmd in candidates) {
        try {
            val proc = ProcessBuilder(cmd, "-c", "import sys; print(f'{sys.version_info.major}.{sys.version_info.minor}')")
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            if (proc.waitFor() == 0 && Regex("""^3\.(1[0-5])$""").matches(out)) {
                return cmd to out
            }
        } catch (_: Exception) {
        }
    }
    return "python3" to "3.13"
}

val (hostPythonExe, hostPythonVer) = detectHostPython()

android {
    namespace = "com.maixsnap"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.maixsnap"
        minSdk = 29 // Android 10+ (Snapdragon 8 Gen 3+ ships with Android 14+)
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        create("release") {
            val ks = rootProject.file("release.keystore")
            if (ks.exists()) {
                storeFile = ks
                storePassword = System.getenv("MAIXSNAP_STORE_PASS") ?: "maixsnap2026"
                keyAlias = System.getenv("MAIXSNAP_KEY_ALIAS") ?: "maixsnap"
                keyPassword = System.getenv("MAIXSNAP_KEY_PASS") ?: "maixsnap2026"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            val ks = rootProject.file("release.keystore")
            if (ks.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isDebuggable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        noCompress += listOf("onnx", "mud", "bin", "tflite")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            pickFirsts += setOf(
                "**/libc++_shared.so",
                "**/libonnxruntime.so",
                "**/libQnnHtp.so",
                "**/libQnnSystem.so"
            )
        }
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties"
            )
        }
    }
}

chaquopy {
    defaultConfig {
        version = hostPythonVer
        buildPython(hostPythonExe)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // ONNX Runtime with Qualcomm QNN Execution Provider (Snapdragon 8 Gen 3+ Hexagon HTP NPU)
    implementation("com.microsoft.onnxruntime:onnxruntime-android-qnn:1.29.0")

    // QR Code & Barcode detection for maix.image.find_qrcodes() / find_barcodes()
    implementation("com.google.zxing:core:3.5.3")

    // USB-OTG Serial for maix.uart & Maix CommProtocol (Arduino / STM32 / ESP32)
    implementation("com.github.mik3y:usb-serial-for-android:3.9.0")

    // WebSocket server for MaixVision-style live Web IDE
    implementation("org.java-websocket:Java-WebSocket:1.6.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
