plugins {
    id("com.android.application")
}

android {
    namespace = "xyz.haribuilds.governor"
    compileSdk = 37

    defaultConfig {
        applicationId = "xyz.haribuilds.governor"
        // Only one phone is in scope (Pixel 8 on Android 17), so no backwards-compat burden.
        minSdk = 34
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0-day0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
