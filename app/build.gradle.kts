plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.gptoverlaybar.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.gptoverlaybar"
        minSdk = 26
        targetSdk = 35
        versionCode = 7
        versionName = "1.3.2"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("signing/gptoverlay-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.10.0")
    implementation(project(":core-data"))
    implementation(project(":core-debug"))
    implementation(project(":core-capture"))
    implementation(project(":core-gateway"))
    implementation(project(":core-overlay"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}
