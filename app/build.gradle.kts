plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.lzz.movsub"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.lzz.movsub"
        minSdk = 34
        targetSdk = 36
        versionCode = 2
        versionName = "1.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    flavorDimensions += "runtime"
    productFlavors {
        create("qualcomm") {
            dimension = "runtime"
            applicationIdSuffix = ".qnn"
            versionNameSuffix = "-qnn"
            resValue("string", "app_name", "MovSub QNN")
            buildConfigField("String", "BUILT_IN_MODEL_ASSET", "\"models/movsub-auto-sm8850-offline-v1.zip\"")
        }
        create("mtk") {
            dimension = "runtime"
            applicationIdSuffix = ".cpu"
            versionNameSuffix = "-cpu"
            resValue("string", "app_name", "MovSub CPU")
            buildConfigField("String", "BUILT_IN_MODEL_ASSET", "\"models/movsub-auto-cpu-offline-v1.zip\"")
        }
    }

    buildFeatures {
        buildConfig = true
        resValues = true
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
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    androidResources {
        noCompress += listOf("bin", "zip")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.onnxruntime.android)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
