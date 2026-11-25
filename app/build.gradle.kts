plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "it.coordinate.copertura"
    compileSdk = 34

    defaultConfig {
        applicationId = "it.coordinate.copertura"
        minSdk = 26
        targetSdk = 34
        // GitHub Actions passa il numero di compilazione: ogni APK è più recente del precedente
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    // Chiave fissa: gli aggiornamenti si installano sopra la versione precedente
    signingConfigs {
        create("copertura") {
            storeFile = file("copertura.jks")
            storePassword = "copertura2026"
            keyAlias = "copertura"
            keyPassword = "copertura2026"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("copertura")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.work:work-runtime-ktx:2.9.1")
}
