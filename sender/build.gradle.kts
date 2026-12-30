plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

@Suppress("UNCHECKED_CAST")
val releaseSigning = rootProject.extra["releaseSigning"] as Map<String, String>

android {
    namespace = "com.home.panggilapi"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.home.panggilapi"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        if (releaseSigning.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(releaseSigning.getValue("storeFile"))
                storePassword = releaseSigning.getValue("storePassword")
                keyAlias = releaseSigning.getValue("keyAlias")
                keyPassword = releaseSigning.getValue("keyPassword")
            }
        }
    }

    buildTypes {
        getByName("release") {
            // Small apps, installed by hand. Readable crash traces are worth more than a smaller file.
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (releaseSigning.isNotEmpty()) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    lint {
        // Store-policy checks do not apply to a private app. Run ./gradlew lint for the full report.
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":androidkit"))
    implementation(libs.zxing.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.view)
}
