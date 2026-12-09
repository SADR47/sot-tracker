import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/**
 * Release signing, read from (in order): the SOT_KEYSTORE_* environment variables (CI),
 * or a keystore.properties file (path in SOT_KEYSTORE_PROPERTIES, default: project root).
 * The keystore and its properties file must never be committed. Without them, release
 * builds are unsigned.
 */
val signing: Map<String, String>? = run {
    val env = System.getenv()
    if (env["SOT_KEYSTORE_FILE"] != null) {
        mapOf(
            "storeFile" to env.getValue("SOT_KEYSTORE_FILE"),
            "storePassword" to (env["SOT_KEYSTORE_PASSWORD"] ?: ""),
            "keyAlias" to (env["SOT_KEY_ALIAS"] ?: ""),
            "keyPassword" to (env["SOT_KEY_PASSWORD"] ?: ""),
        )
    } else {
        val f = file(env["SOT_KEYSTORE_PROPERTIES"] ?: "${rootDir}/keystore.properties")
        if (f.exists()) Properties().apply { f.inputStream().use { load(it) } }
            .let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } }
        else null
    }
}

android {
    namespace = "dev.sottracker"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.sottracker"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        if (signing != null) {
            create("release") {
                storeFile = file(signing.getValue("storeFile"))
                storePassword = signing["storePassword"]
                keyAlias = signing["keyAlias"]
                keyPassword = signing["keyPassword"]
            }
        }
    }

    buildTypes {
        debug {
            // Installs next to the release build, so testing never touches real history.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            resValue("string", "app_name", "SOT Tracker (debug)")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            resValue("string", "app_name", "SOT Tracker")
            if (signing != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        buildConfig = true
        resValues = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
