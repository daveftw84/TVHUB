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
