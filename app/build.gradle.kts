import org.jetbrains.kotlin.gradle.dsl.JvmTarget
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
val appVersionName = "0.3.0"

val tidalClientId: String =
    (localProps.getProperty("TIDAL_CLIENT_ID") ?: System.getenv("TIDAL_CLIENT_ID") ?: "").trim()

// Device client for the python-tidal style backend (DeviceAuth). Same sources as above.
// Not committed: put them in local.properties or the matching GitHub Actions secrets.
fun secretProp(name: String): String = (localProps.getProperty(name) ?: System.getenv(name) ?: "").trim()
val tidalDeviceClientId = secretProp("TIDAL_DEVICE_CLIENT_ID")
val tidalDeviceClientSecret = secretProp("TIDAL_DEVICE_CLIENT_SECRET")

android {
    namespace = "io.github.nlfn.tidalwear"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.nlfn.tidalwear"
        minSdk = 30
        targetSdk = 35
        versionCode = 5
        versionName = appVersionName
        buildConfigField("String", "TIDAL_CLIENT_ID", "\"$tidalClientId\"")
        buildConfigField("String", "TIDAL_DEVICE_CLIENT_ID", "\"$tidalDeviceClientId\"")
        buildConfigField("String", "TIDAL_DEVICE_CLIENT_SECRET", "\"$tidalDeviceClientSecret\"")
        // Shown on the watch so you can tell which build is installed.
        // GITHUB_RUN_NUMBER is the "#N" of the Actions run; local builds say "local".
        buildConfigField("String", "BUILD_NUMBER", "\"${System.getenv("GITHUB_RUN_NUMBER") ?: "local"}\"")
        buildConfigField("long", "BUILD_TIME_MS", "${System.currentTimeMillis()}L")
    }

    // One fixed debug key (committed, like Android's standard debug key) so every
    // CI build installs over the previous one. It is NOT a release/Play Store key.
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
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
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
    implementation("androidx.wear.compose:compose-navigation:1.4.1")
    implementation("androidx.wear:wear-phone-interactions:1.0.1")

    // TIDAL Player SDK (full-length playback with a user login) and the media session around it
    implementation("com.tidal.sdk:player:0.0.78")
    implementation("androidx.media3:media3-session:1.5.0")
    // Plain ExoPlayer for the python-tidal style backend (same version the SDK uses)
    implementation("androidx.media3:media3-exoplayer:1.5.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.0")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.0")
    implementation("androidx.wear:wear-remote-interactions:1.0.0")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
