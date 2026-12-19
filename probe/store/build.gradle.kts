plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePath: String? = System.getenv("CARDOCK_KEYSTORE")?.takeIf { it.isNotBlank() }

android {
    namespace = "com.cardock.store"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.cardock.store"
        minSdk = 21
        targetSdk = 34
        versionCode = (System.getenv("CARDOCK_STORE_VERSION_CODE") ?: "10").toInt()
        versionName = System.getenv("CARDOCK_STORE_VERSION_NAME") ?: "0.2.8"
    }

    signingConfigs {
        keystorePath?.let { path ->
            create("release") {
                storeFile = file(path)
                storePassword = System.getenv("CARDOCK_STORE_PASSWORD")
                keyAlias = System.getenv("CARDOCK_KEY_ALIAS")
                keyPassword = System.getenv("CARDOCK_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            keystorePath?.let { signingConfig = signingConfigs.getByName("release") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }
}

dependencies {
}
