plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val buildRun = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0

android {
    namespace = "com.boltsync.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.boltsync.app"
        minSdk = 28
        targetSdk = 35
        versionCode = 20 + buildRun
        versionName = "3.9"
        buildConfigField("int", "BUILD_RUN", buildRun.toString())
    }

    signingConfigs {
        getByName("debug") {
            val ciKey = rootProject.file("ci-debug.keystore")
            if (ciKey.exists()) {
                storeFile = ciKey
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    android { 
    bundle { 
        language { enableSplit = false } 
        density { enableSplit = false } 
        abi { enableSplit = false } 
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
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("pl.droidsonroids.gif:android-gif-drawable:1.2.29")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
