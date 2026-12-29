plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    // The same signing key on every build, so a new APK installs over the old one (keeps your data).
    // GitHub's build machines otherwise make a new random key each time, which forces an uninstall.
    signingConfigs {
        getByName("debug") {
            storeFile = file("tvhub-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    namespace = "com.example.tvhub"
    // The TV Hub web app (../web) goes inside the APK, so a TV or phone can host it for everyone on its Wi-Fi.
    sourceSets { getByName("main") { assets.srcDir(layout.buildDirectory.dir("webassets")) } }
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.tvhub"
        minSdk = 23
        targetSdk = 34
        versionCode = 264
        versionName = "5.70"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true   // NewPipe Extractor uses newer Java APIs
    }
    packaging {
        resources {
            // duplicate files from the extractor's libraries (as in NewPipe)
            excludes += setOf("META-INF/README.md", "META-INF/CHANGES", "META-INF/COPYRIGHT", "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
        )
    }
    buildFeatures { compose = true }
    // The APK people install is a release build: not debuggable, so Android compiles it ahead of time and Compose
    // runs at full speed (debug builds are several times slower: janky scrolling, pauses). Same key as before, so it
    // installs over earlier versions and keeps everyone's data. No code shrinking, so nothing found by name breaks.
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
            isDebuggable = false
        }
    }
    lint { checkReleaseBuilds = false; abortOnError = false }
    // Screenshot tests (src/test): the real app on a simulated TV and phone, run by the "screens" workflow.
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("roborazzi.test.record", "true")
            it.maxHeapSize = "4g"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.work:work-runtime-ktx:2.9.1")   // background save sync
    implementation("androidx.tvprovider:tvprovider:1.0.0")   // TV Hub rows on the TV's home screen (TvHomeRows)

    // Built-in game player: runs libretro cores (the same emulators RetroArch uses) inside the app.
    // GPL-3.0: https://github.com/Swordfish90/LibretroDroid
    implementation("com.github.Swordfish90:LibretroDroid:0.14.0")

    // YouTube: NewPipe Extractor (GPL-3.0), the library NewPipe and PipePipe are built on.
    // https://github.com/TeamNewPipe/NewPipeExtractor
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")

    val media3 = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-session:$media3")   // music in the background (media notification)

    // Built-in VPN: WireGuard's official Android library (Apache-2.0)
    implementation("com.wireguard.android:tunnel:1.0.20230706")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-effect:$media3")   // FSR 1 video upscaling (Upscale.kt)
    implementation("androidx.media3:media3-datasource-okhttp:$media3")

    // One fast HTTP client for streams, playlists and guides, with optional Cloudflare DNS-over-HTTPS (1.1.1.1).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.android.gms:play-services-wearable:18.2.0")   // the watch app talks to the phone
    implementation("androidx.webkit:webkit:1.11.0")
    // AI subtitle translation on the device (free, offline after the first download of a language)
    implementation("com.google.mlkit:translate:17.0.3")
    // Claude (Anthropic's official SDK) for AI picks, with the viewer's own API key
    implementation("com.anthropic:anthropic-java:3.3.0")
    implementation("com.google.mlkit:language-id:17.0.6")   // cloud gaming: scripts that run before the page (Better xCloud)
    implementation("androidx.documentfile:documentfile:1.0.1")   // "My own files": folders you pick
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")

    // Playback tests on an emulator (src/androidTest), run by the "playback" workflow.
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.32.2")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.32.2")
}

val copyWebApp by tasks.registering(Copy::class) {
    from(rootProject.file("../web"))
    into(layout.buildDirectory.dir("webassets/web"))
}
tasks.named("preBuild") { dependsOn(copyWebApp) }
