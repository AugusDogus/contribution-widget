plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "dev.augie.contributions"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.augie.contributions"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }
    // Published releases are signed in CI with the key from CONTRIBUTION_WIDGET_KEYSTORE. Without it, a
    // local release build uses the debug key so it installs over a debug build.
    val releaseKeystore = System.getenv("CONTRIBUTION_WIDGET_KEYSTORE")
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("CONTRIBUTION_WIDGET_KEYSTORE_PASSWORD")
                keyAlias = "contribution-widget"
                keyPassword = System.getenv("CONTRIBUTION_WIDGET_KEYSTORE_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (releaseKeystore != null) "release" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation("androidx.work:work-runtime:2.10.5")
    testImplementation("junit:junit:4.13.2")
}
