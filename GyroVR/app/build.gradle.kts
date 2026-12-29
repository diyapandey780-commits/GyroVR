plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "dev.gyrovr"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.gyrovr"
        minSdk = 31 // controller motion sensors arrived in Android 12
        targetSdk = 35
        versionCode = 7
        versionName = "0.7-android-vr-gaming"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { aidl = true; buildConfig = true }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
