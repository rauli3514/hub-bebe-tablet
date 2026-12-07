plugins {
    id("com.android.application")
}

android {
    namespace = "ar.hubbebe.tablet"
    compileSdk = 35

    defaultConfig {
        applicationId = "ar.hubbebe.tablet"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    signingConfigs {
        create("hub") {
            // Llave propia del proyecto: así cada APK nueva se instala encima de la anterior sin borrar nada.
            storeFile = file("hub-bebe.keystore")
            storePassword = "hubbebe2026"
            keyAlias = "hubbebe"
            keyPassword = "hubbebe2026"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("hub")
        }
        debug {
            signingConfig = signingConfigs.getByName("hub")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
