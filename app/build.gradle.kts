import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

/** Added to the build service's run number (see versionCode). */
val BUILD_OFFSET = 200

android {
    namespace = "tv.plexflix.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "tv.plexflix.app"
        minSdk = 23
        // 34, not 35: Android 15 caps this kind of background download at 6 hours a day for apps targeting 35.
        targetSdk = 34
        // Each CI build counts up, so a newer APK installs over the last one; the commit
        // shows in Settings, so it's clear which build is on a device.
        // Build number. The project moved to a new repository after build 108, where the run
        // counter restarted at 1: the offset keeps numbers rising, or installed copies
        // would never see the newer builds as updates.
        val build = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1) + BUILD_OFFSET
        versionCode = build
        versionName = "0.1.$build"
        buildConfigField("String", "COMMIT", "\"${System.getenv("GITHUB_SHA")?.take(7) ?: "local"}\"")
        buildConfigField("String", "OPENSUBTITLES_BASE",
            "\"${(project.findProperty("osBase") as String?) ?: "https://www.opensubtitles.org"}\"")
        buildConfigField("String", "OPENSUBTITLES_DOWNLOAD",
            "\"${(project.findProperty("osDownload") as String?) ?: "https://dl.opensubtitles.org"}\"")
        // Where updates come from: the latest release of the public releases repo.
        buildConfigField("String", "UPDATES_URL", "\"${(project.findProperty("updatesUrl") as String?)
            ?: "https://api.github.com/repos/SenPalpaMemes/SamFlix-releases/releases/latest"}\"")
        // Test-only hook that lets the emulator test point the app at a fake server.
        buildConfigField("boolean", "DEMO_HOOK", (project.findProperty("demo") == "true").toString())
        // Test builds (any branch but main, and the emulator test): extra switches for testing in Settings.
        buildConfigField("boolean", "TEST_TOGGLES",
            (project.findProperty("testToggles") == "true" || project.findProperty("demo") == "true").toString())
    }

    // The signing key isn't in the repository (it's public). The build service writes it
    // to app/sideload.jks from a repository secret; every release must use this same key,
    // or installed copies can't update. Without it (a fork, a local build), the standard
    // debug key is used: fine for trying things, but it can't update a real install.
    val releaseKey = file("sideload.jks")
    signingConfigs {
        if (releaseKey.exists()) create("sideload") {
            storeFile = releaseKey
            storePassword = System.getenv("SIGNING_STORE_PASSWORD") ?: "plexflix"
            keyAlias = System.getenv("SIGNING_KEY_ALIAS") ?: "plexflix"
            keyPassword = System.getenv("SIGNING_KEY_PASSWORD") ?: "plexflix"
        }
    }

    buildTypes {
        val signing = signingConfigs.findByName("sideload") ?: signingConfigs.getByName("debug")
        debug { signingConfig = signing }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signing
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    lint { abortOnError = false; checkReleaseBuilds = false }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        // LocalBringIntoViewSpec (pinned remote scrolling) is still marked experimental.
        optIn.add("androidx.compose.foundation.ExperimentalFoundationApi")
        optIn.add("androidx.compose.ui.ExperimentalComposeUiApi")
    }
}

tasks.withType<Test>().configureEach {
    testLogging { events("passed", "failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    val media3 = "1.9.0"

    implementation(platform("androidx.compose:compose-bom:2025.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    // Installs the Compose and Media3 libraries' startup/scrolling profiles on sideloaded
    // installs too, so ART compiles those paths ahead of time (smoother lists, faster start).
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")

    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // Software audio decoding (DTS, TrueHD, E-AC3...) when the device can't decode or pass through.
    // Version must match media3 above. GPLv3.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:$media3+1")

    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
