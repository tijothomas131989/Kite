plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// CI sets these. Local builds fall back to "no commit" and version code 1.
val commitSha: String = providers.environmentVariable("GITHUB_SHA").orElse("").get()
val runNumber: Int = providers.environmentVariable("GITHUB_RUN_NUMBER").map { it.toInt() }.orElse(1).get()
// CI keeps one debug key between runs so a new APK installs over the old one (D36).
val ciDebugKeystore: String? = providers.environmentVariable("KITE_DEBUG_KEYSTORE").orNull

android {
    namespace = "app.kite.probe"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.kite.probe"
        minSdk = 26
        targetSdk = 35
        versionCode = runNumber
        versionName = "0.1.0"
        buildConfigField("String", "COMMIT", "\"$commitSha\"")
    }

    signingConfigs {
        getByName("debug") {
            if (ciDebugKeystore != null) storeFile = file(ciDebugKeystore)
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
}

apply(from = rootProject.file("gradle/licence-report.gradle.kts"))
