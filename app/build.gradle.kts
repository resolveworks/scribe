plugins {
    alias(libs.plugins.android.application)
    // AGP 9 provides built-in Kotlin support; no kotlin-android plugin needed.
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "works.resolve.scribe"
    compileSdk = 37
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "works.resolve.scribe"
        minSdk = 36
        targetSdk = 37
        versionCode = 5
        versionName = "0.3.1-beta.1"

        // Single 64-bit ARM ABI: minSdk 36 means every install target is arm64.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        create("release") {
            // Provided by the release workflow from repository secrets.
            storeFile = System.getenv("SCRIBE_KEYSTORE")?.let(::file)
            storePassword = System.getenv("SCRIBE_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("SCRIBE_KEY_ALIAS")
            keyPassword = System.getenv("SCRIBE_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    // AndroidX base
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.savedstate)

    // Compose (versions managed by the BOM)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Upstream Android AAR with ONNX Runtime linked into the Sherpa JNI library.
    val sherpaVersion = libs.versions.sherpaOnnx.get()
    implementation("com.k2fsa.sherpa.onnx:sherpa-onnx-static-link-onnxruntime:$sherpaVersion@aar")
    implementation(libs.commons.compress) // Sherpa distributes its models as .tar.bz2 archives.

    // Unit tests
    testImplementation(libs.junit)
}
