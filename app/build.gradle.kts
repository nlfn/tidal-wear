import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// TIDAL_CLIENT_ID comes from local.properties (gitignored) for local builds,
// or from the TIDAL_CLIENT_ID environment variable (GitHub Actions secret) in CI.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val appVersionName = "0.1.0"

val tidalClientId: String =
    (localProps.getProperty("TIDAL_CLIENT_ID") ?: System.getenv("TIDAL_CLIENT_ID") ?: "").trim()

android {
    namespace = "io.github.nlfn.tidalwear"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.nlfn.tidalwear"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = appVersionName
        buildConfigField("String", "TIDAL_CLIENT_ID", "\"$tidalClientId\"")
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

// APK file names: tidal-wear-<version>-debug.apk / tidal-wear-<version>-release.apk
base {
    archivesName.set("tidal-wear-$appVersionName")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.05.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.wear.compose:compose-material:1.4.1")
    implementation("androidx.wear.compose:compose-foundation:1.4.1")
    implementation("androidx.wear:wear-phone-interactions:1.0.1")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
