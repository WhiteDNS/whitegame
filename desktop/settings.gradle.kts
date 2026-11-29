pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        // Compose Multiplatform depends on a few AndroidX libraries (collections, annotations).
        google()
    }
}

rootProject.name = "whitegame-desktop"
