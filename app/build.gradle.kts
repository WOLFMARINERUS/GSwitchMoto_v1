plugins {
    id("com.android.application")
}

fun kotlinOptions(function: () -> Unit) {}

android {
    namespace = "com.example.gswitchmoto"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.example.gswitchmoto"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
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

    kotlinOptions {
        var jvmTarget = "17"
        // Для Kotlin 2.4.0
        var freeCompilerArgs = listOf("-Xjsr305=strict")
    }

    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.13.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")

    // Shizuku API - используем актуальную версию 13.1.5
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}