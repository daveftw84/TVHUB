plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// TV Hub Discover: its own small app (Android TV, Fire TV, phones). Trending and top rated movies and shows, checked
// against your Plex server and its audio languages, with a request command to copy. The page is web/discover.js
// (shared with the TV Hub web app) inside a WebView.
android {
    signingConfigs {
        getByName("debug") {
            storeFile = file("../app/tvhub-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    namespace = "com.example.tvhub.discover"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.example.tvhub.discover"
        minSdk = 23
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    sourceSets { getByName("main") { assets.srcDir(layout.buildDirectory.dir("sharedweb")) } }
}

dependencies {
    implementation("androidx.webkit:webkit:1.11.0")
}

// The Discover page and styles come from the web app, so both stay the same.
val copySharedWeb by tasks.registering(Copy::class) {
    from(rootProject.file("../web/discover.js"), rootProject.file("../web/style.css"))
    into(layout.buildDirectory.dir("sharedweb/www"))
}
tasks.named("preBuild") { dependsOn(copySharedWeb) }
