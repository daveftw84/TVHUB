pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }   // LibretroDroid (built-in game player)
    }
}
rootProject.name = "TvHub"
include(":app")
include(":wear")   // the Wear OS watch app (voice and remote)
include(":discover")   // TV Hub Discover: trending lists checked against your Plex (its own small app)
