// Shared node build script: Stonecutter evaluates it once per registered version
// (see settings.gradle.kts). `sc.current.version` is the Minecraft version of the node.
plugins {
    // Applies `net.fabricmc.fabric-loom` (no remapping, unobfuscated 26.x) or
    // `net.fabricmc.fabric-loom-remap` (intermediary, 1.20.1-1.21.11) depending on the node.
    id("dev.kikugie.loom-back-compat")
}

// Output: axiom-utilities-<mod_version>+mc<mc_version>.jar
version = "${sc.properties["mod.version"]}+mc${sc.current.version}"
base.archivesName = sc.properties["mod.artifact"]

val requiredJava: JavaVersion = when {
    sc.current.parsed >= "26.1" -> JavaVersion.VERSION_25
    sc.current.parsed >= "1.20.5" -> JavaVersion.VERSION_21
    else -> JavaVersion.VERSION_17
}

dependencies {
    minecraft("com.mojang:minecraft:${sc.current.version}")
    // Mojang mappings on the obfuscated nodes; a no-op on the unobfuscated 26.x nodes.
    loomx.applyMojangMappings()

    modImplementation("net.fabricmc:fabric-loader:${sc.properties["deps.fabric_loader"]}")

    // Axiom is not redistributable: drop the Axiom jar for this Minecraft version into libs/
    // (Axiom-6.1.5-... / Axiom-6.2.0-...). When several Axiom versions are present, the newest
    // one wins (lexicographic order works while the supported range stays within 6.1.x-6.2.x),
    // so dropping a 6.2.0 jar next to 6.1.5 builds against 6.2.0.
    val axiomFile = rootProject.fileTree("libs") {
        include("Axiom-6.*-for-MC${sc.current.version}.jar")
    }.files.maxByOrNull { it.name }
        ?: rootProject.file("libs/Axiom-6.1.5-for-MC${sc.current.version}.jar")
    val axiomJar = rootProject.files(axiomFile)
    if (sc.current.parsed > "26") {
        // 26.x: Axiom and vanilla are unobfuscated, no remapping involved.
        compileOnly(axiomJar)
    } else {
        // 1.20.1-1.21.11: modCompileOnly makes Loom remap the intermediary-mapped Axiom jar
        // (class_* types in its signatures) to Mojang mappings for compilation, and the
        // vanilla-targeting mixins get a refmap generated for the intermediary runtime.
        modCompileOnly(axiomJar)
    }
}

loom {
    fabricModJsonPath = rootProject.file("src/main/resources/fabric.mod.json")
}

java {
    sourceCompatibility = requiredJava
    targetCompatibility = requiredJava
    toolchain {
        languageVersion = JavaLanguageVersion.of(requiredJava.majorVersion)
    }
}

tasks {
    processResources {
        val fabricProps = mapOf(
            "mod_id" to sc.properties["mod.id"],
            "mod_version" to sc.properties["mod.version"],
            "mod_name" to sc.properties["mod.name"],
            "mod_author" to sc.properties["mod.author"],
            "mod_contributor" to sc.properties["mod.contributor"],
            "mod_homepage" to sc.properties["mod.homepage"],
            "mod_sources" to sc.properties["mod.sources"],
            "mod_issues" to sc.properties["mod.issues"],
            "mod_description" to sc.properties["mod.description"],
            "minecraft_dependency" to sc.properties["mod.mc_compat"],
            "axiom_dependency" to sc.properties["deps.axiom"],
            "java_version" to requiredJava.majorVersion.toString(),
        )
        inputs.properties(fabricProps)

        filesMatching("fabric.mod.json") { expand(fabricProps) }
        filesMatching("axiom_utilities.mixins.json") { expand("java_version" to requiredJava.majorVersion.toString()) }
    }

    // Builds the node and copies its jar into the shared build/release folder.
    // `./gradlew buildAndCollect` therefore builds all eight versions.
    if (project.parent != null) {
        register<Copy>("buildAndCollect") {
            group = "build"
            description = "Builds the mod jar for ${sc.current.version} and copies it to build/release"
            dependsOn("build")
            from(loomx.modJar.flatMap { it.archiveFile })
            into(rootProject.layout.buildDirectory.dir("release"))
        }
    }
}
