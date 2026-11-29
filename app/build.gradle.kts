plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.acrylicus.bettersuspend"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.acrylicus.bettersuspend"
        minSdk = 33
        // Android 13 is what the Thor runs; targeting it keeps foreground-service rules simple.
        targetSdk = 33
        versionCode = 3
        versionName = "0.3.0"
    }
    // Release signing comes from the environment (BS_KEYSTORE, BS_KEYSTORE_PASSWORD, BS_KEY_ALIAS,
    // BS_KEY_PASSWORD). Without them assembleRelease builds an unsigned APK.
    val keystore = System.getenv("BS_KEYSTORE")
    if (keystore != null) {
        signingConfigs {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("BS_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("BS_KEY_ALIAS")
                keyPassword = System.getenv("BS_KEY_PASSWORD")
            }
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
