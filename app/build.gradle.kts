import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

// Exported Room schemas: needed to write migrations once the app holds real history.
room {
    schemaDirectory("$projectDir/schemas")
}

android {
    namespace = "com.blip"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.blip"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"

        // MapLibre ships a native engine per CPU type. The S20 is arm64, so only that is packaged.
        // Add "x86_64" here to run on an emulator.
        ndk { abiFilters += "arm64-v8a" }

        // Map styles, swappable in local.properties (blip.mapStyleLight, blip.mapStyleDark).
        // A style URL may contain {key}, filled from blip.mapKey, for providers that need one.
        val local = Properties().apply {
            rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
        }
        fun quoted(name: String, fallback: String) = "\"" + (local.getProperty(name) ?: fallback) + "\""
        buildConfigField("String", "MAP_STYLE_LIGHT", quoted("blip.mapStyleLight", "https://tiles.openfreemap.org/styles/liberty"))
        buildConfigField("String", "MAP_STYLE_DARK", quoted("blip.mapStyleDark", "https://tiles.openfreemap.org/styles/dark"))
        buildConfigField("String", "MAP_KEY", quoted("blip.mapKey", ""))
    }

    // Signing: every app's key lives in ~/.android/keys/ on this PC. Blip.properties there names
    // this app's keystore and passwords. Debug and release builds share it, so either installs
    // over the other on the phone.
    val appKey = File(System.getProperty("user.home"), ".android/keys/Blip.properties")
    if (appKey.exists()) {
        val key = Properties().apply { appKey.inputStream().use { load(it) } }
        signingConfigs.getByName("debug") {
            storeFile = File(key.getProperty("storeFile"))
            storePassword = key.getProperty("storePassword")
            keyAlias = key.getProperty("keyAlias")
            keyPassword = key.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug") // this app's key, see above
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.maplibre)

    testImplementation(libs.junit)
}
