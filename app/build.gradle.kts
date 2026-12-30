plugins { id("com.android.application") }

android {
    namespace = "com.gomantv.mandotele"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.gomantv.mandotele"
        minSdk = 24
        targetSdk = 33
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.$versionCode"
    }
    signingConfigs {
        create("propia") {
            storeFile = file("firma/mando.jks")
            storePassword = "mandotele"
            keyAlias = "mando"
            keyPassword = "mandotele"
        }
    }
    buildTypes { release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("propia") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

dependencies { implementation("com.google.zxing:core:3.5.3") }
