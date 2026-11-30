import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keyProps = Properties()
val keyFile = rootProject.file("signing/keystore.properties")
if (keyFile.exists()) {
    val stream = keyFile.inputStream()
    keyProps.load(stream)
    stream.close()
}

// number of commits up to HEAD (0 outside a git checkout, e.g. a source zip)
val gitCommitCount: Int = try {
    providers.exec {
        commandLine("git", "rev-list", "--count", "HEAD")
        workingDir = rootDir
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().toIntOrNull() ?: 0
} catch (e: Exception) { 0 }

android {
    namespace = "pl.vizcraft.glowjob"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "pl.vizcraft.glowjob"
        minSdk = 29
        targetSdk = 36
        // version from git: every commit on main gets its own, rising version (and a release, tools/release.ps1)
        versionCode = 100 + gitCommitCount
        versionName = "1.3.$gitCommitCount"
        ndk { abiFilters += "arm64-v8a" }
    }
    // Release key: signing/glowjob.jks, passwords in signing/keystore.properties (not in git; keep both safe -
    // updates must be signed with the same key). Without them (a fresh clone) both build types use Android's
    // standard debug key, so anyone can build and run the app.
    val hasReleaseKey = keyFile.exists()
    signingConfigs {
        if (hasReleaseKey) create("release") {
            storeFile = rootProject.file(keyProps.getProperty("storeFile", "signing/glowjob.jks"))
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (hasReleaseKey) "release" else "debug")
        }
        // with the release key, a debug build (adb test hooks) installs over the release app without losing its models
        if (hasReleaseKey) debug { signingConfig = signingConfigs.getByName("release") }
    }
    buildFeatures { compose = true }
    // colours, shapes, NeonButton, Wordmark: the GlowJob theme repo (git submodule theme/, generated from its
    // tokens.json). Clone with --recursive, or run: git submodule update --init
    val themeDir = rootProject.file("theme/compose")
    check(themeDir.resolve("GlowTheme.kt").exists()) { "theme/ is empty: run  git submodule update --init" }
    sourceSets["main"].kotlin.srcDir(themeDir)
    // QNN's DSP libraries must exist as real files so the NPU loader (FastRPC) can find them
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("androidx.work:work-runtime-ktx:2.11.0")   // background model download
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("com.qualcomm.qti:onnxruntime-android-qnn:2.8.0")
    implementation("com.qualcomm.qti:qnn-runtime:2.52.0")
    testImplementation("junit:junit:4.13.2")
}
