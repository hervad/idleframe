plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.hervad.idleframe"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.hervad.idleframe"
        minSdk = 34
        targetSdk = 37
        // The fork counts its own versions. It started from upstream 1.3.0 (version code 10).
        versionCode = 1
        versionName = "0.1.0"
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
