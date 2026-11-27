import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing is optional: put a keystore.properties next to settings.gradle.kts
// (storeFile=, password=, alias=) to sign with your own key, otherwise the debug key is used.
val keyFile = rootProject.file("keystore.properties")
val keyProps = Properties().apply { if (keyFile.exists()) keyFile.inputStream().use { load(it) } }

android {
    namespace = "io.github.valix.cleanphone"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.github.valix.cleanphone"
        minSdk = 26
        targetSdk = 35
        versionCode = 27
        versionName = "5.4"
    }
    buildFeatures {
        buildConfig = true
    }
    signingConfigs {
        if (keyFile.exists()) create("release") {
            storeFile = file(keyProps.getProperty("storeFile"))
            storePassword = keyProps.getProperty("password")
            keyAlias = keyProps.getProperty("alias")
            keyPassword = keyProps.getProperty("password")
        }
    }
    buildTypes {
        release {
            // Shizuku.newProcess is called by reflection, so no shrinking
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
