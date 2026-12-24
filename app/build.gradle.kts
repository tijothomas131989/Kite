import java.io.File
import java.io.IOException
import java.net.URI
import java.security.MessageDigest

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

// Rust world core (D58, core/). CI builds it into every APK and bundle: libkite_core.so
// for each ABI through cargo-ndk, with 16 KB pages, and a host copy for the JVM unit
// tests (WorldNativeTest). Without CI the build skips it unless -PkiteRust is given;
// the app then runs without terrain answers (WorldCore.available is false).
val buildRust: Boolean = providers.environmentVariable("CI").isPresent || project.hasProperty("kiteRust")
val rustDir = rootProject.file("core")
val rustAbis = if (project.hasProperty("kiteAllAbis")) listOf("arm64-v8a", "armeabi-v7a", "x86_64")
    else listOf("arm64-v8a", "armeabi-v7a")

/** cargo-ndk into a folder the Android plugin adds to every variant's native libraries. */
abstract class CargoNdk : Exec() {
    @get:OutputDirectory
    abstract val outDir: DirectoryProperty
}

val rustAndroid = tasks.register<CargoNdk>("rustAndroid") {
    description = "Builds libkite_core.so for ${rustAbis.joinToString()} with cargo-ndk"
    onlyIf { buildRust }
    workingDir = rustDir
    inputs.files(fileTree(rustDir.resolve("src")), rustDir.resolve("Cargo.toml"), rustDir.resolve("Cargo.lock"))
    inputs.property("abis", rustAbis)
    environment("RUSTFLAGS", "-C link-arg=-Wl,-z,max-page-size=16384")
    executable = "cargo"
    val out = outDir
    doFirst {
        args(listOf("ndk") + rustAbis.flatMap { listOf("-t", it) } +
            listOf("-o", out.get().asFile.path, "build", "--release", "--locked"))
    }
}

val rustHost = tasks.register<Exec>("rustHost") {
    description = "Builds libkite_core for this machine, for the JVM unit tests"
    onlyIf { buildRust }
    workingDir = rustDir
    inputs.files(fileTree(rustDir.resolve("src")), rustDir.resolve("Cargo.toml"), rustDir.resolve("Cargo.lock"))
    outputs.dir(rustDir.resolve("target/release"))
    commandLine("cargo", "build", "--release", "--locked")
}

// Depth model (D93, docs/REALITY-PLAN.md V3.2): Depth Anything V2 Small as LiteRT, built from
// pinned sources by the "Depth model" workflow (tools/depth/build_model.py) and published to the
// GitHub Release "models". Every build takes exactly the file whose sha256 is in
// app/depth-model.sha256 and puts it in the app's assets; the app never downloads it.
abstract class FetchModel : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:Input abstract val fileName: Property<String>
    @get:OutputDirectory abstract val outDir: DirectoryProperty

    private fun hash(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @TaskAction fun fetch() {
        val want = sha256.get()
        val cache = File(System.getProperty("user.home"), ".gradle/caches/kite-models/$want")
        if (!cache.isFile || hash(cache) != want) {
            cache.parentFile.mkdirs()
            val tmp = File(cache.path + ".part")
            var last: Exception? = null
            for (attempt in 1..4) {
                try {
                    URI(url.get()).toURL().openStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                    last = null
                    break
                } catch (e: IOException) {
                    last = e
                    Thread.sleep(attempt * 5000L)
                }
            }
            if (last != null) throw GradleException("Could not download the depth model from ${url.get()}: ${last.message}")
            val got = hash(tmp)
            if (got != want) { tmp.delete(); throw GradleException("Depth model sha256 is $got, app/depth-model.sha256 wants $want") }
            if (!tmp.renameTo(cache)) throw GradleException("Could not keep the depth model in $cache")
        }
        val dir = outDir.get().asFile.resolve("depth")
        dir.mkdirs()
        cache.copyTo(dir.resolve(fileName.get()), overwrite = true)
    }
}

val depthModel = tasks.register<FetchModel>("depthModel") {
    description = "Puts the pinned depth model (LiteRT, 8-bit weights, for the CPU) into the app's assets"
    fileName.set("depth-v2s-280x210.tflite")
    url.set(fileName.map { "https://github.com/tijothomas131989/Kite/releases/download/models/$it" })
    sha256.set(rootProject.file("app/depth-model.sha256").readText().trim())
    outDir.set(layout.buildDirectory.dir("generated/depthModel"))
}

// The same model with 16-bit weights, for LiteRT's GPU runtime (D104).
val depthModelGpu = tasks.register<FetchModel>("depthModelGpu") {
    description = "Puts the pinned depth model (LiteRT, 16-bit, for the GPU) into the app's assets"
    fileName.set("depth-v2s-280x210-f16.tflite")
    url.set(fileName.map { "https://github.com/tijothomas131989/Kite/releases/download/models/$it" })
    sha256.set(rootProject.file("app/depth-model-gpu.sha256").readText().trim())
    outDir.set(layout.buildDirectory.dir("generated/depthModelGpu"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(rustAndroid, CargoNdk::outDir)
        variant.sources.assets?.addGeneratedSourceDirectory(depthModel, FetchModel::outDir)
        variant.sources.assets?.addGeneratedSourceDirectory(depthModelGpu, FetchModel::outDir)
    }
}

tasks.withType<Test>().configureEach {
    dependsOn(rustHost)
    systemProperty("java.library.path", rustDir.resolve("target/release").path)
}

android {
    namespace = "app.kite.probe"
    compileSdk = 36
    // Native code of our own: the Rust world core (D58), built by cargo-ndk below.
    // The NDK also strips library .so files and extracts their symbols for Play.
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

    // The depth model is memory-mapped straight out of the APK, so it must be stored uncompressed.
    androidResources {
        noCompress += "tflite"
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
    // LiteRT (Google's on-device model runtime, Apache-2.0) runs the depth model (D93).
    implementation(libs.litert)
    // Its GPU runtime (D104, Apache-2.0), tried first for the depth model; the CPU stays as fall back.
    implementation(libs.litert.gpu)
    implementation(libs.litert.gpu.api)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

apply(from = rootProject.file("gradle/licence-report.gradle.kts"))
