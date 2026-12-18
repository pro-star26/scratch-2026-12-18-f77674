import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.focusfilter.mobile"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.focusfilter.mobile"
        minSdk = 26
        targetSdk = 36
        // Play needs every upload to have a higher number than the last; CI supplies the run number.
        versionCode = 1000 + (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0)
        versionName = "0.69.0"
    }

    // Signing keys and their passwords are never in git. Put the keystores next to this file and the passwords in
    // keystore.properties (also git-ignored), or in environment variables of the same names (CI secrets):
    //   FOCUSFILTER_DEBUG_STORE_PASSWORD, FOCUSFILTER_DEBUG_KEY_PASSWORD   for focusfilter.keystore (alias focusfilter)
    //   FOCUSFILTER_UPLOAD_STORE_PASSWORD, FOCUSFILTER_UPLOAD_KEY_PASSWORD for upload.keystore (alias upload)
    // Without them, debug builds use Android's own debug key and release builds are left unsigned.
    val keyProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    fun secret(name: String): String? = System.getenv(name) ?: keyProps.getProperty(name)

    signingConfigs {
        // A fixed key so every CI build is signed the same way and installs over the last one.
        val debugStore = file("focusfilter.keystore")
        val debugPass = secret("FOCUSFILTER_DEBUG_STORE_PASSWORD")
        if (debugStore.exists() && debugPass != null) getByName("debug") {
            storeFile = debugStore
            storePassword = debugPass
            keyAlias = secret("FOCUSFILTER_DEBUG_KEY_ALIAS") ?: "focusfilter"
            keyPassword = secret("FOCUSFILTER_DEBUG_KEY_PASSWORD") ?: debugPass
        }

        // The key you upload to Google Play with. Play re-signs the app it gives to your phone with its own key.
        val uploadStore = file("upload.keystore")
        val uploadPass = secret("FOCUSFILTER_UPLOAD_STORE_PASSWORD")
        if (uploadStore.exists() && uploadPass != null) create("upload") {
            storeFile = uploadStore
            storePassword = uploadPass
            keyAlias = secret("FOCUSFILTER_UPLOAD_KEY_ALIAS") ?: "upload"
            keyPassword = secret("FOCUSFILTER_UPLOAD_KEY_PASSWORD") ?: uploadPass
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("upload")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    sourceSets {
        getByName("main").java.srcDir("src/main/kotlin")
    }
}

// Deliberately no dependencies: the app uses only the Android framework (no AndroidX,
// no network libraries), which keeps the build small and the attack surface empty.
