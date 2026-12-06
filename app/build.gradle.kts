plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// GitHub Actions her derlemede -PappVersionCode=<çalıştırma no> verir.
// Güncelleme butonu, yayınlanan sürümün numarasını bununla karşılaştırır.
val ciVersionCode = (project.findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 1

android {
    namespace = "com.muaz.dicomconverter"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.muaz.dicomconverter"
        minSdk = 29
        targetSdk = 35
        versionCode = ciVersionCode
        versionName = "1.$ciVersionCode"
    }

    // Her CI derlemesi aynı anahtarla imzalanmalı; aksi halde telefon
    // "güncelleme" olarak kabul etmez (imza uyuşmazlığı).
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
}
