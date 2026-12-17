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

// Play release version (D41). CI passes the git tag without the "v", for example 1.0.0.
// versionCode = major*10000 + minor*100 + patch, so every new tag is higher. KITE_VERSION_CODE overrides it.
val playVersionName: String = providers.environmentVariable("KITE_VERSION_NAME").orElse("1.0.0").get()
val playVersionCode: Int = providers.environmentVariable("KITE_VERSION_CODE").map { it.toInt() }.orNull
    ?: playVersionName.split('.', '-').mapNotNull { it.toIntOrNull() }.let { p ->
        p.getOrElse(0) { 1 } * 10000 + p.getOrElse(1) { 0 } * 100 + p.getOrElse(2) { 0 }
    }

// Upload key for Play (D41). CI writes it from the KEYSTORE_BASE64 secret to a temp file.
// Without it the Play bundle is built unsigned. Never commit a keystore (rule 8).
val uploadKeystore: String? = providers.environmentVariable("KITE_UPLOAD_KEYSTORE").orNull

android {
    namespace = "app.kite.probe"
    compileSdk = 36
    // No native code of our own. The NDK only strips library .so files and
    // extracts their symbols for Play (native debug symbols).
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = 26
        targetSdk = 36
        buildConfigField("String", "COMMIT", "\"$commitSha\"")
    }

    // Two builds from one code base (D41):
    //  play      - Kite for Google Play: daily car features, cameras, report export.
    //  fieldtest - Kite Probe for the field helper: everything, plus the stress, codec,
    //              sensor-rate and screen capture tests. Keeps the old id so it updates in place.
    flavorDimensions += "dist"
    productFlavors {
        create("play") {
            dimension = "dist"
            applicationId = "app.kite.drive"
            versionCode = playVersionCode
            versionName = playVersionName
            buildConfigField("boolean", "FIELD_TEST", "false")
            // Phones and car units are ARM. The screenshot build for the x86_64 emulator keeps all ABIs (-PkiteAllAbis).
            if (!project.hasProperty("kiteAllAbis")) ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
        create("fieldtest") {
            dimension = "dist"
            applicationId = "app.kite.probe"
            versionCode = runNumber
            versionName = "0.2.0-fieldtest"
            buildConfigField("boolean", "FIELD_TEST", "true")
        }
    }

    // The Kottayam town map (D56) is built into the field-test build, which stays offline,
    // and into debug builds (CI screenshots). The Play release downloads its maps (D57).
    sourceSets {
        getByName("fieldtest").assets.srcDir("src/builtinMap/assets")
        getByName("debug").assets.srcDir("src/builtinMap/assets")
    }

    signingConfigs {
        getByName("debug") {
            if (ciDebugKeystore != null) storeFile = file(ciDebugKeystore)
        }
        create("upload") {
            if (uploadKeystore != null) {
                storeFile = file(uploadKeystore)
                storePassword = providers.environmentVariable("KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // -PkiteDebugSign: the release smoke test signs the shrunk build with the debug key so an emulator can install it.
            signingConfig = when {
                uploadKeystore != null -> signingConfigs.getByName("upload")
                project.hasProperty("kiteDebugSign") -> signingConfigs.getByName("debug")
                else -> null
            }
            ndk { debugSymbolLevel = "SYMBOL_TABLE" }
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
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

apply(from = rootProject.file("gradle/licence-report.gradle.kts"))
