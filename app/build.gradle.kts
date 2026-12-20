plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Firma fija de release mediante variables de entorno (en local o sin secretos usa debug).
val releaseKeystorePath = System.getenv("MICHI_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
val releaseKeystoreFile = releaseKeystorePath?.let { file(it) }?.takeIf { it.isFile }
val releaseStorePassword = System.getenv("MICHI_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val releaseKeyAlias = System.getenv("MICHI_KEY_ALIAS")?.takeIf { it.isNotBlank() }
val releaseKeyPassword = System.getenv("MICHI_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val hasReleaseSigning = releaseKeystoreFile != null &&
    releaseStorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null

val ciRunNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.coerceAtLeast(1)

android {
    namespace = "com.catapk.michi"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.catapk.michi"
        // TYPE_APPLICATION_OVERLAY existe desde Android 8.0 (API 26).
        minSdk = 26
        targetSdk = 35
        // En GitHub Actions sube automáticamente en cada ejecución; en local vale 1.
        versionCode = ciRunNumber ?: 1
        versionName = if (ciRunNumber != null) "1.2.$ciRunNumber" else "1.2.0"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = false
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
