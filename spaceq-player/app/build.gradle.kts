plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CMS address and optional registration key can be overridden at build time:
//   gradle assembleDebug -PcmsBaseUrl=https://… -PplayerKey=…
val cmsBaseUrl = (project.findProperty("cmsBaseUrl") as String?) ?: "https://spaceqn-w.vercel.app"
val playerKey = (project.findProperty("playerKey") as String?) ?: (System.getenv("PLAYER_REGISTRATION_KEY") ?: "")

// Permanent release key. Android only installs an update over an existing install when it is
// signed with the SAME key, so every build must use this one (otherwise updates need an
// uninstall, which wipes the TV's pairing). Supplied by CI from GitHub secrets; never committed.
val keystoreFile = System.getenv("PLAYER_KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.exists() }
val keystorePassword = System.getenv("PLAYER_KEYSTORE_PASSWORD") ?: ""

android {
    namespace = "com.spaceq.player"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.spaceq.player"
        minSdk = 21
        targetSdk = 34
        // CI passes the build number so every build is newer than the last (needed for updates).
        versionCode = ((project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 2)
        versionName = (project.findProperty("versionName") as String?) ?: "1.1.0"
        buildConfigField("String", "CMS_BASE_URL", "\"$cmsBaseUrl\"")
        buildConfigField("String", "PLAYER_KEY", "\"$playerKey\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        if (keystoreFile != null) {
            create("permanent") {
                storeFile = keystoreFile
                storeType = "PKCS12"
                storePassword = keystorePassword
                keyAlias = "spaceq"
                keyPassword = keystorePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Without the permanent key (local builds, forks) fall back to the debug key.
            signingConfig = signingConfigs.findByName("permanent") ?: signingConfigs.getByName("debug")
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
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
