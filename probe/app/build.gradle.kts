plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePath: String? = System.getenv("CARDOCK_KEYSTORE")?.takeIf { it.isNotBlank() }

android {
    namespace = "com.cardock.probe"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.cardock.probe"
        minSdk = 21
        targetSdk = 34
        versionCode = (System.getenv("CARDOCK_VERSION_CODE") ?: "2").toInt()
        versionName = System.getenv("CARDOCK_VERSION_NAME") ?: "0.2.0"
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
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
