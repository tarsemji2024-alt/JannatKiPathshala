import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
val ver = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }
android {
    buildFeatures { buildConfig = true }
    namespace = "com.tarsem.jkp"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.tarsem.jannatkipathshala.kt"
        minSdk = 23
        targetSdk = 34
        versionCode = ver.getProperty("VERSION_CODE").toInt()
        versionName = ver.getProperty("VERSION_NAME")
        buildConfigField("String", "REPO", "\"${System.getenv("GITHUB_REPOSITORY") ?: "tarsemji2024-alt/JannatKiPathshala"}\"")
    }
    signingConfigs {
        create("release") {
            storeFile = rootProject.file("jkp-release.jks")
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }
    buildTypes { release { signingConfig = signingConfigs.getByName("release") } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { jniLibs { useLegacyPackaging = true } }
}
dependencies {
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
}
