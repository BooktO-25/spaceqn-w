plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CMS address and optional registration key can be overridden at build time:
//   gradle assembleDebug -PcmsBaseUrl=https://… -PplayerKey=…
val cmsBaseUrl = (project.findProperty("cmsBaseUrl") as String?) ?: "https://spaceqn-w.vercel.app"
// Firebase push (instant commands + waking the TV from standby). Read from the project's
// google-services.json in spaceq-player/firebase/<env>.json; -PfirebaseEnv=prod|uat (CI picks by
// branch). No file = push disabled, the player still works by polling. These values are public
// by design (they ship inside every APK); they only identify the Firebase project.
val firebaseEnv = (project.findProperty("firebaseEnv") as String?) ?: "none"
val firebaseCfg: Map<String, String> = rootProject.file("firebase/$firebaseEnv.json").takeIf { it.exists() }?.let { f ->
    @Suppress("UNCHECKED_CAST")
    val root = groovy.json.JsonSlurper().parse(f) as Map<String, Any?>
    val info = root["project_info"] as Map<String, Any?>
    val client = (root["client"] as List<Map<String, Any?>>).first {
        ((it["client_info"] as Map<String, Any?>)["android_client_info"] as Map<String, Any?>)["package_name"] == "com.spaceq.player"
    }
    mapOf(
        "appId" to ((client["client_info"] as Map<String, Any?>)["mobilesdk_app_id"] as String),
        "apiKey" to (((client["api_key"] as List<Map<String, Any?>>).first())["current_key"] as String),
        "projectId" to (info["project_id"] as String),
        "senderId" to (info["project_number"] as String),
    )
} ?: emptyMap()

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
        buildConfigField("String", "FCM_APP_ID", "\"${firebaseCfg["appId"] ?: ""}\"")
        buildConfigField("String", "FCM_API_KEY", "\"${firebaseCfg["apiKey"] ?: ""}\"")
        buildConfigField("String", "FCM_PROJECT_ID", "\"${firebaseCfg["projectId"] ?: ""}\"")
        buildConfigField("String", "FCM_SENDER_ID", "\"${firebaseCfg["senderId"] ?: ""}\"")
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
    implementation("com.google.firebase:firebase-messaging:24.1.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
