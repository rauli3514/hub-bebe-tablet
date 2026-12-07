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
            // La llave de firma no está en el repositorio: GitHub la descifra al compilar (secreto KEYSTORE_PASS).
            // Siempre la misma llave, así cada APK nueva se instala encima de la anterior.
            storeFile = file("firma.keystore")
            storePassword = System.getenv("KEYSTORE_PASS") ?: ""
            keyAlias = "hubbebe"
            keyPassword = System.getenv("KEYSTORE_PASS") ?: ""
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
