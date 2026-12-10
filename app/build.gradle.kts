plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.codeg0blin.videowallpaper"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.codeg0blin.videowallpaper"
        minSdk = 34
        targetSdk = 37
        versionCode = 10
        versionName = "1.3.0"
    }

    buildTypes {
        release {
            // No shrinking: the APK is small, and unshrunk code is easier to compare with the source.
            isMinifyEnabled = false
            // Keep the commit hash out of the APK, so the same source always gives the same bytes.
            vcsInfo {
                include = false
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // No encrypted list of dependencies inside the APK: nobody but Google can read that block.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
