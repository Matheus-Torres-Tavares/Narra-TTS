import java.io.File
import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The neural voices: the sherpa-onnx runtime with two models, Kokoro (most natural) and
// Supertonic 3 (lighter, for slower phones). Version 1.13.x is used because it still
// includes the pronunciation front end Kokoro needs for Spanish.
val sherpaVersion = "1.13.8"
val voiceModel = "sherpa-onnx-supertonic-3-tts-int8-2026-05-11"
val kokoroModel = "kokoro-multi-lang-v1_0"
val sherpaAar = file("libs/sherpa-onnx-$sherpaVersion.aar")
val voiceDir = file("src/main/assets/tts")
val kokoroDir = file("src/main/assets/kokoro")

android {
    namespace = "com.narra.reader"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.narra.reader"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
        ndk {
            // Every phone from the last several years is arm64. Add "armeabi-v7a" for very old ones.
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        // A fixed key kept in the repo so every build can update the previous install.
        // Fine for a personal, sideloaded app; replace it before publishing to a store.
        create("shared") {
            storeFile = rootProject.file("keystore/narra.keystore")
            storePassword = "narra-reader"
            keyAlias = "narra"
            keyPassword = "narra-reader"
            storeType = "pkcs12"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
        debug {
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi"
        )
    }
    buildFeatures {
        compose = true
    }
    androidResources {
        // Model files are read straight out of the APK, so they must not be compressed.
        noCompress += listOf("onnx", "bin")
        // Keep every pronunciation data file, including ones the packager would skip by default.
        ignoreAssetsPattern = "!.svn:!.git:!.ds_store:!*.scc:!CVS:!thumbs.db:!picasa.ini:!*~"
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1"
            )
        }
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation(files(sherpaAar))

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.media:media:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
}

fun download(url: String, target: File) {
    target.parentFile.mkdirs()
    val partial = File(target.parentFile, target.name + ".part")
    logger.lifecycle("Downloading $url")
    URI(url).toURL().openStream().use { input ->
        partial.outputStream().use { output -> input.copyTo(output) }
    }
    if (!partial.renameTo(target)) throw GradleException("Could not save ${target.name}")
}

// Run once before the first build:  ./gradlew fetchVoiceEngine
tasks.register("fetchVoiceEngine") {
    group = "narra"
    description = "Downloads the on-device voice engine and models (about 500 MB, one time)."
    doLast {
        val releases = "https://github.com/k2-fsa/sherpa-onnx/releases/download"
        if (!sherpaAar.exists()) {
            download("$releases/v$sherpaVersion/sherpa-onnx-$sherpaVersion.aar", sherpaAar)
        }
        if (!File(voiceDir, "voice.bin").exists()) {
            val archive = File(temporaryDir, "$voiceModel.tar.bz2")
            download("$releases/tts-models/$voiceModel.tar.bz2", archive)
            copy {
                from(tarTree(resources.bzip2(archive)))
                include("**/*.onnx", "**/*.bin", "**/tts.json")
                eachFile { path = name }
                includeEmptyDirs = false
                into(voiceDir)
            }
            archive.delete()
        }
        if (!File(kokoroDir, "model.onnx").exists()) {
            val archive = File(temporaryDir, "$kokoroModel.tar.bz2")
            download("$releases/tts-models/$kokoroModel.tar.bz2", archive)
            copy {
                from(tarTree(resources.bzip2(archive)))
                include(
                    "*/model.onnx", "*/voices.bin", "*/tokens.txt", "*/lexicon-us-en.txt",
                    "*/espeak-ng-data/**"
                )
                // Drop the archive's top folder, keep the layout beneath it.
                eachFile { path = path.substringAfter('/') }
                includeEmptyDirs = false
                into(kokoroDir)
            }
            archive.delete()
        }
        logger.lifecycle("Voice engine ready.")
    }
}

tasks.named("preBuild") {
    doFirst {
        if (!sherpaAar.exists() || !File(voiceDir, "voice.bin").exists() || !File(kokoroDir, "model.onnx").exists()) {
            throw GradleException("The voice engine is missing. Run:  ./gradlew fetchVoiceEngine")
        }
    }
}
