pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Espressif's Wi-Fi provisioning library (setup of a board over
        // Bluetooth) is published only here.
        maven("https://jitpack.io") {
            content { includeGroup("com.github.espressif") }
        }
    }
}
rootProject.name = "LoveAround"
include(":app", ":wear")
