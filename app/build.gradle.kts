plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.codeg0blin.videowallpaper"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.codeg0blin.videowallpaper"
        minSdk = 26
        targetSdk = 34
        versionCode = 10
        versionName = "1.3.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    dependenciesInfo {
       includeInApk = false
       includeInBundle = false
   }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
