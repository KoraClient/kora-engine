// Kora's engine built alone, from its published source (README.md, "Building"). In the Kora repository the root
// build includes engine/ as one of its modules and this file isn't read; the root build's settings check that this
// folder's gradle.properties and Gradle wrapper stay the same as its own, so both build the same jar.
pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/") { name = "Fabric" }
        gradlePluginPortal()
        mavenCentral()
    }
    // 1.21.11 is the last obfuscated version: Loom's remapping plugin, with Mojang's names (officialMojangMappings).
    plugins {
        id("net.fabricmc.fabric-loom-remap") version providers.gradleProperty("loom_version").get()
    }
}

// The module's name in the Kora repository, so the build is the same.
rootProject.name = "engine"
