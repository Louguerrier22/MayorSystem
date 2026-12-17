import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.Delete
import org.gradle.jvm.tasks.Jar
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.tasks.bundling.Zip
import org.gradle.process.ExecOperations
import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import javax.inject.Inject
import java.io.ByteArrayInputStream
import java.util.zip.ZipFile

abstract class GpgSignCentralPortalStagingTask @Inject constructor(
    private val execOperations: ExecOperations
) : DefaultTask() {
    @get:Internal
    abstract val stagingDirectory: DirectoryProperty

    @get:Internal
    abstract val signingPassword: Property<String>

    @TaskAction
    fun sign() {
        val stagingRoot = stagingDirectory.get().asFile
        val signableFiles = stagingRoot.walkTopDown()
            .filter { it.isFile }
            .filterNot { it.extension == "asc" }
            .filterNot { it.extension == "md5" }
            .filterNot { it.extension == "sha1" }
            .filterNot { it.extension == "sha256" }
            .filterNot { it.extension == "sha512" }
            .toList()

        if (signableFiles.isEmpty()) {
            throw GradleException("No staged Maven Central files were found to sign.")
        }

        val passphraseBytes = signingPassword.get().toByteArray(Charsets.UTF_8)
        signableFiles.forEach { file ->
            execOperations.exec {
                standardInput = ByteArrayInputStream(passphraseBytes)
                commandLine(
                    "gpg",
                    "--batch",
                    "--yes",
                    "--pinentry-mode",
                    "loopback",
                    "--passphrase-fd",
                    "0",
                    "--armor",
                    "--detach-sign",
                    file.absolutePath
                )
            }
        }
    }
}

plugins {
    // Newer Kotlin Gradle Plugin avoids Gradle 8.14+ deprecation warnings (and is future-proof for Gradle 10).
    kotlin("jvm") version "2.4.20"
    // Shadow plugin (fat jar + relocation). "com.github.johnrengelman.shadow" is unmaintained.
    // We use the maintained GradleUp coordinates.
    id("com.gradleup.shadow") version "9.6.0"
    `maven-publish`
}

group = "mayorSystem"
version = "1.2.1"

// Capture once during configuration so task actions don't reach for Task.project at execution time.
val pluginVersion = project.version.toString()
val cloudVersion = "2.0.1"
// Only bump after manually running publish-maven-central-api for the new API artifact version.
val apiPublicationVersion = "1.1.5"
val apiArtifactsDir = layout.buildDirectory.dir("api-libs")
val centralPortalStagingDir = layout.buildDirectory.dir("central-portal-staging")
val mavenCentralSigningPassword = providers.gradleProperty("signingInMemoryKeyPassword")
    .orElse(providers.environmentVariable("SIGNING_PASSWORD"))

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.extendedclip.com/content/repositories/placeholderapi/")
    maven("https://repo.lucko.me/")
    maven("https://repo.nexomc.com/releases") {
        content {
            includeModule("com.nexomc", "nexo")
            includeModule("team.unnamed", "creative-api")
        }
    }
    maven("https://nexus.scarsz.me/content/groups/public/") {
        content { includeModule("com.discordsrv", "discordsrv") }
    }
    maven("https://jitpack.io") {
        content { includeModule("com.github.plan-player-analytics", "Plan") }
    }
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        freeCompilerArgs.addAll(
            // Kotlin 2.x deprecated -Xjvm-default and replaced it with -jvm-default.
            // The modern supported modes are: disable, enable, no-compatibility.
            "-jvm-default=enable",
            "-Xjsr305=strict"
        )
    }
}

dependencies {
    constraints {
        // Keep Paper's transitive dependencies patched on the compile and test classpaths.
        val patchedPaperDependencies = listOf(
            "com.google.guava:guava:33.7.2-jre",
            "org.apache.commons:commons-lang3:3.20.0",
            "org.apache.logging.log4j:log4j-api:2.26.1",
            "org.codehaus.plexus:plexus-utils:3.6.1"
        )
        for (dependency in patchedPaperDependencies) {
            compileOnly(dependency)
            testImplementation(dependency)
        }
    }

    // Paper API (provided by the server)
    compileOnly("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")

    // PlaceholderAPI (optional, for /papi placeholders)
    compileOnly("me.clip:placeholderapi:2.12.2")
    // LuckPerms API (optional, for elected mayor username prefix)
    compileOnly("net.luckperms:api:5.5")
    // Optional glyph API; the installed Nexo plugin owns glyphs, fonts and spacing.
    compileOnly("com.nexomc:nexo:1.29.1") { isTransitive = false }
    // Public type returned by Nexo's Shift.fontProvider (same version as Nexo's API POM).
    compileOnly("team.unnamed:creative-api:1.15.3") { isTransitive = false }
    compileOnly("com.discordsrv:discordsrv:1.30.2") { isTransitive = false }
    compileOnly("com.github.plan-player-analytics:Plan:5.8.3638") { isTransitive = false }

    // Runtime libraries are declared in plugin.yml for the slim Spigot upload jar.
    // Shadow can still build an optional -all jar for local/offline testing.
    implementation(kotlin("stdlib"))

    // Cloud v2
    // NOTE: Cloud v2 "standard" parsers live in cloud-core (transitive via cloud-paper),
    // so we DON'T need a separate cloud-parser-standard dependency.
    implementation(platform("org.incendo:cloud-minecraft-bom:$cloudVersion"))
    implementation("org.incendo:cloud-paper:$cloudVersion")

    // Audit log JSONL serialization/deserialization
    implementation("com.google.code.gson:gson:2.14.0")

    // SQLite (data store)
    implementation("org.xerial:sqlite-jdbc:3.53.1.0")

    // MySQL (data store)
    implementation("com.mysql:mysql-connector-j:9.7.0")
    implementation("com.zaxxer:HikariCP:7.0.2")

    // Coroutines (async IO + main-thread hop helpers)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")

    testImplementation(kotlin("test"))
    testImplementation("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
    testImplementation("io.mockk:mockk:1.14.9")
    testImplementation("me.clip:placeholderapi:2.12.2")
    testImplementation("net.luckperms:api:5.5")
    testImplementation("com.nexomc:nexo:1.29.1") { isTransitive = false }
    testImplementation("team.unnamed:creative-api:1.15.3") { isTransitive = false }
    testImplementation("com.github.plan-player-analytics:Plan:5.8.3638") { isTransitive = false }
}

tasks.processResources {
    filteringCharset = "UTF-8"
    inputs.property("pluginVersion", pluginVersion)
    inputs.property("cloudVersion", cloudVersion)

    filesMatching("plugin.yml") {
        expand("version" to pluginVersion, "cloudVersion" to cloudVersion)
    }
}

val apiJar = tasks.register<Jar>("apiJar") {
    group = "build"
    description = "Builds the MayorSystem addon API jar."
    archiveClassifier.set("api")
    destinationDirectory.set(apiArtifactsDir)
    from(sourceSets.main.get().output) {
        include("mayorSystem/api/**")
    }
}

val apiSourcesJar = tasks.register<Jar>("apiSourcesJar") {
    group = "build"
    description = "Builds the MayorSystem addon API sources jar."
    archiveClassifier.set("sources")
    destinationDirectory.set(apiArtifactsDir)
    from(sourceSets.main.get().allSource) {
        include("mayorSystem/api/**")
    }
}

val apiJavadocJar = tasks.register<Jar>("apiJavadocJar") {
    group = "build"
    description = "Builds the MayorSystem addon API javadoc jar required by Maven Central."
    archiveClassifier.set("javadoc")
    destinationDirectory.set(apiArtifactsDir)
    from("docs/addons/api-reference.md") {
        into("docs")
    }
}

val verifySpigotUploadJar = tasks.register("verifySpigotUploadJar") {
    group = "verification"
    description = "Verifies that the normal build/libs jar is a Bukkit/Spigot plugin upload artifact."
    dependsOn(tasks.named("jar"))

    doLast {
        val jarFile = tasks.named<Jar>("jar").get().archiveFile.get().asFile
        if (!jarFile.isFile) {
            throw GradleException("Expected plugin jar was not built: ${jarFile.absolutePath}")
        }

        ZipFile(jarFile).use { zip ->
            val hasPluginYml = zip.getEntry("plugin.yml") != null
            val hasMainClass = zip.getEntry("mayorSystem/MayorPlugin.class") != null
            val pluginYml = zip.getEntry("plugin.yml")
                ?.let { entry -> zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() } }
                .orEmpty()

            if (!hasPluginYml) {
                throw GradleException("${jarFile.name} is missing root plugin.yml; Spigot will reject it as not a Bukkit plugin.")
            }
            if (!hasMainClass) {
                throw GradleException("${jarFile.name} is missing mayorSystem/MayorPlugin.class; it is not the server plugin jar.")
            }
            if (pluginYml.lineSequence().none { it == "version: $pluginVersion" }) {
                throw GradleException("${jarFile.name} must declare version $pluginVersion in plugin.yml.")
            }
            if (pluginYml.lineSequence().none { it.trim() == "- org.incendo:cloud-paper:$cloudVersion" }) {
                throw GradleException("${jarFile.name} must declare cloud-paper:$cloudVersion in plugin.yml.")
            }
        }
    }
}

tasks.named("check") {
    dependsOn(verifySpigotUploadJar)
}

publishing {
    publications {
        create<MavenPublication>("mayorSystemApi") {
            groupId = "io.github.louguerrier22"
            artifactId = "mayorsystem-api"
            version = apiPublicationVersion

            artifact(apiJar) {
                classifier = null
            }
            artifact(apiSourcesJar)
            artifact(apiJavadocJar)

            pom {
                name.set("MayorSystem API")
                description.set("Public addon API for MayorSystem.")
                url.set("https://github.com/Louguerrier22/MayorSystem")

                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://github.com/Louguerrier22/MayorSystem/blob/main/LICENSE")
                    }
                }

                developers {
                    developer {
                        id.set("L1cked")
                        name.set("L1cked")
                    }
                }

                scm {
                    connection.set("scm:git:https://github.com/Louguerrier22/MayorSystem.git")
                    developerConnection.set("scm:git:ssh://git@github.com/Louguerrier22/MayorSystem.git")
                    url.set("https://github.com/Louguerrier22/MayorSystem")
                }
            }
        }
    }

    repositories {
        maven {
            name = "CentralPortalStaging"
            url = uri(centralPortalStagingDir)
        }
    }
}

val cleanCentralPortalStaging = tasks.register<Delete>("cleanCentralPortalStaging") {
    delete(centralPortalStagingDir)
}

tasks.named("publishMayorSystemApiPublicationToCentralPortalStagingRepository") {
    dependsOn(cleanCentralPortalStaging)
}

val signCentralPortalStaging = tasks.register<GpgSignCentralPortalStagingTask>("signCentralPortalStaging") {
    group = "publishing"
    description = "Signs the staged Maven Central API artifacts with command-line GPG."
    dependsOn("publishMayorSystemApiPublicationToCentralPortalStagingRepository")
    stagingDirectory.set(centralPortalStagingDir)
    signingPassword.set(
        mavenCentralSigningPassword.orElse(
            providers.provider {
                throw GradleException(
                    "Missing signing password. Set signingInMemoryKeyPassword or SIGNING_PASSWORD."
                )
            }
        )
    )
}

tasks.register<Zip>("centralPortalBundle") {
    group = "publishing"
    description = "Builds a signed Maven Central Portal upload bundle for the MayorSystem API."
    dependsOn(signCentralPortalStaging)
    archiveFileName.set("mayorsystem-api-$apiPublicationVersion-central-portal.zip")
    destinationDirectory.set(layout.buildDirectory.dir("central-portal"))
    from(centralPortalStagingDir)
}

tasks.withType<ShadowJar>().configureEach {
    // Optional bundled jar. The normal jar is the Spigot upload artifact.
    archiveClassifier.set("all")
    manifest.attributes["Main-Class"] = "mayorSystem.data.offline.ElectionStorageTool"
    duplicatesStrategy = org.gradle.api.file.DuplicatesStrategy.INCLUDE
    mergeServiceFiles()

    // Include license/notice files in the shaded jar.
    from("LICENSE") {
        into("META-INF")
    }
    from("NOTICE") {
        into("META-INF")
    }

    // Shade Cloud into your jar so server owners don't need to install it separately.
    relocate("org.incendo.cloud", "mayorSystem.shaded.cloud")

    // Cloud depends on geantyref (safe to relocate too).
    relocate("io.leangen.geantyref", "mayorSystem.shaded.geantyref")

    // Isolate libraries commonly shared by Paper or other plugins.
    relocate("com.google.gson", "mayorSystem.shaded.gson")
    relocate("com.zaxxer.hikari", "mayorSystem.shaded.hikari")
    // Xerial SQLite JDBC loads JNI symbols bound to org.sqlite.*; relocating it breaks native startup.
    relocate("com.mysql", "mayorSystem.shaded.mysql")
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<JavaExec>("electionBenchmark") {
    group = "verification"
    description = "Measures warm election reads for 100, 1000, and 10000 synthetic candidates."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("mayorSystem.data.store.ElectionLoadBenchmark")
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
}

tasks.register<JavaExec>("storageCompatibility") {
    group = "verification"
    description = "Checks storage upgrade and rollback against an earlier MayorSystem jar."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("mayorSystem.data.store.StorageCompatibility")
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
}
