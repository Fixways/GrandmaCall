import java.util.Properties

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// The release key is read from signing.properties (never committed) or from environment variables.
// Without either, the APKs are signed with this computer's development key.
val signingFile = Properties().apply {
    val file = rootProject.file("signing.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun signingValue(name: String, variable: String): String? =
    signingFile.getProperty(name) ?: System.getenv(variable)?.takeIf { it.isNotBlank() }

val storePath = signingValue("storeFile", "SIGNING_STORE_FILE")
val storeSecret = signingValue("storePassword", "SIGNING_STORE_PASSWORD")
val releaseSigning: Map<String, String> = if (storePath == null || storeSecret == null) {
    emptyMap()
} else {
    mapOf(
        "storeFile" to storePath,
        "storePassword" to storeSecret,
        "keyAlias" to (signingValue("keyAlias", "SIGNING_KEY_ALIAS") ?: "grandmacall"),
        "keyPassword" to (signingValue("keyPassword", "SIGNING_KEY_PASSWORD") ?: storeSecret),
    )
}
extra["releaseSigning"] = releaseSigning

// ./gradlew collectReleases  ->  releases/PanggilApi-v1.0.apk and releases/Nenek-v1.0.apk
tasks.register<Copy>("collectReleases") {
    group = "build"
    description = "Builds both release APKs and copies them to releases/."
    dependsOn(":sender:assembleRelease", ":receiver:assembleRelease")
    from(project(":sender").layout.buildDirectory.dir("outputs/apk/release")) {
        include("*-release.apk")
        rename { "PanggilApi-v1.0.apk" }
    }
    from(project(":receiver").layout.buildDirectory.dir("outputs/apk/release")) {
        include("*-release.apk")
        rename { "Nenek-v1.0.apk" }
    }
    into(layout.projectDirectory.dir("releases"))
}
