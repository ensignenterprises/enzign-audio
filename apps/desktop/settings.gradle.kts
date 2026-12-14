pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    versionCatalogs {
        create("libs") { from(files("../android/gradle/libs.versions.toml")) }
    }
    repositories {
        mavenCentral()
        google()
    }
}
rootProject.name = "desktop"
