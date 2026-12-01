plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CMS address and optional registration key can be overridden at build time:
//   gradle assembleDebug -PcmsBaseUrl=https://… -PplayerKey=…
val cmsBaseUrl = (project.findProperty("cmsBaseUrl") as String?) ?: "https://spaceqn-w.vercel.app"
val playerKey = (project.findProperty("playerKey") as String?) ?: (System.getenv("PLAYER_REGISTRATION_KEY") ?: "")

android {
    namespace = "com.spaceq.player"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.spaceq.player"
        minSdk = 21
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
        buildConfigField("String", "CMS_BASE_URL", "\"$cmsBaseUrl\"")
        buildConfigField("String", "PLAYER_KEY", "\"$playerKey\"")
    }

    buildFeatures {
        buildConfig = true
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
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-ui:1.3.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
