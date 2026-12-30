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
    }
}

rootProject.name = "GrandmaCall"

// shared:     protocol, security and call logic. Plain Kotlin, tested without a phone.
// androidkit: the few Android pieces both apps need (Wi-Fi, Keystore, big text).
include(":shared", ":androidkit", ":sender", ":receiver")
