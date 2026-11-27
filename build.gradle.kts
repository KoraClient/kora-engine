import groovy.json.JsonOutput
import groovy.json.JsonSlurper

// Kora's engine: Celeritas for Minecraft 1.21.11 on Fabric (engine/README.md). LGPL-3.0, built as its own jar, which
// Kora's jar nests with Fabric's jar-in-jar so it stays a separate, swappable library (CLAUDE.md, decision 10). Java,
// like upstream: this module is Celeritas's code; Kora's own code lives outside it.
plugins {
    id("net.fabricmc.fabric-loom-remap")
}

val minecraftVersion = providers.gradleProperty("minecraft_version").get()
val loaderVersion = providers.gradleProperty("loader_version").get()
val fabricApiVersion = providers.gradleProperty("fabric_api_version").get()

// Upstream's version line (project_base_version 2.5) and the commit the module was imported from.
version = "2.5.0+kora.26f000239+mc$minecraftVersion"
group = "com.furiah.kora"

base {
    archivesName = "kora-engine"
}

dependencies {
    minecraft("com.mojang:minecraft:$minecraftVersion")
    mappings(loom.officialMojangMappings())
    modImplementation("net.fabricmc:fabric-loader:$loaderVersion")
    // The Fabric Rendering API, fluid render handlers, block views: Fabric API is one of the approved libraries.
    modImplementation("net.fabricmc.fabric-api:fabric-api:$fabricApiVersion")
    // Celeritas's @Nullable and @NotNull. Compile-only, nothing ships: the version Fabric Language Kotlin's Kotlin
    // standard library already depends on.
    compileOnly("org.jetbrains:annotations:13.0")
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 21
    // Show every error of a port at once, not javac's first hundred.
    options.compilerArgs.addAll(listOf("-Xmaxerrs", "100000"))
}

loom {
    accessWidenerPath = file("src/main/resources/embeddium.accesswidener")
}

// The license texts travel with the jar, as upstream's do: LGPL-3.0 asks for the GPL's and the LGPL's text beside the
// object code (COPYING, COPYING.LESSER), and bitraster's Apache-2.0 for its own, which upstream keeps beside its source.
tasks.jar {
    from("COPYING", "COPYING.LESSER")
    from("src/main/java/grondag/bitraster/LICENSE") {
        into("licenses")
        rename { "bitraster-apache-2.0.txt" }
    }
}

// Upstream's resource processing for a Fabric target (buildSrc's celeritas.platform-conventions): its gradle.properties
// values into fabric.mod.json and the mixin config, then the mixin configs listed in fabric.mod.json.
tasks.processResources {
    val props = mapOf(
        "mod_id" to "embeddium",
        "mod_display_name" to "Celeritas (Kora's engine)",
        "mod_version" to project.version.toString(),
        "mod_description" to "Kora's world renderer: Celeritas, an open-source client performance mod, for Minecraft 1.21.11",
        // This build's own published source (README.md, "License"), and its issues: problems with this module go to
        // Kora, not to Celeritas's developers. The README there credits and links upstream.
        "homepage_url" to "https://github.com/KoraClient/kora-engine",
        "sources_url" to "https://github.com/KoraClient/kora-engine",
        "issue_tracker_url" to "https://github.com/KoraClient/kora-engine/issues",
        "license" to "LGPL-3.0",
        "fabricloader" to loaderVersion,
        "minecraft" to minecraftVersion,
        "authors" to "embeddedt",
        "contributors" to "jellysquid3",
        "mixinCompatLevel" to "JAVA_21",
    )
    inputs.properties(props)
    filesMatching(listOf("fabric.mod.json", "embeddium.mixins.json")) { expand(props) }
    doLast {
        val file = destinationDir.resolve("fabric.mod.json")
        @Suppress("UNCHECKED_CAST")
        val json = JsonSlurper().parse(file) as MutableMap<String, Any>
        json["mixins"] = listOf("embeddium.mixins.json")
        // Kora: the Fabric Rendering API, fluid handlers and block views come from Fabric API, which upstream's Fabric
        // targets left undeclared.
        @Suppress("UNCHECKED_CAST")
        val depends = json["depends"] as MutableMap<String, Any>
        depends["fabric-api"] = "*"
        file.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(json)))
    }
}
