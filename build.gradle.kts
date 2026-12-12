// Development scaffold: Sumire-Labs/CleanroomDevEnv 6b24e5c (MIT).
import com.diffplug.gradle.spotless.SpotlessExtension
import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import groovy.json.JsonOutput
import net.minecraftforge.renamer.gradle.RenameJar
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.attributes.java.TargetJvmVersion
import org.jetbrains.gradle.ext.Gradle
import org.jetbrains.gradle.ext.runConfigurations
import org.jetbrains.gradle.ext.settings

plugins {
    id("com.cleanroommc.versioning") version "3.4.0"
    `java-library`
    `maven-publish`
    id("com.cleanroommc.cleanroomgradle")
    id("com.cleanroommc.tokenenvoy") version "3.0.0"
    id("com.gradleup.shadow") version "9.6.1" apply false
    id("org.jetbrains.gradle.plugin.idea-ext") version "1.4.1"
    id("com.diffplug.spotless") version "8.11.0" apply false
    id("me.modmuss50.mod-publish-plugin") version "2.2.1" apply false
}

fun propertyString(name: String): String = providers.gradleProperty(name).get()
fun propertyFlag(name: String): Boolean = propertyString(name).toBoolean()

val modId = propertyString("mod_id")
val modName = propertyString("mod_name")
val modPackage = propertyString("root_package")
val modVersion = version.toString()
val assetMoverVersion = providers.gradleProperty("asset_mover_version").get()
val mixinEnabled = propertyFlag("enable_mixin")
val shadowEnabled = propertyFlag("enable_shadow")
val spotlessEnabled = propertyFlag("enable_spotless")
val testingEnabled = propertyFlag("enable_junit_testing")
val configuredTransformers = providers.gradleProperty("access_transformers").orElse("").get()
    .split(Regex("\\s+")).filter(String::isNotBlank)
val atEnabled = providers.gradleProperty("use_access_transformer").map(String::toBoolean)
    .orElse(configuredTransformers.isNotEmpty()).get()
val accessTransformerNames = if (atEnabled) configuredTransformers.ifEmpty { listOf("${modId}_at.cfg") } else emptyList()
val configuredCoremod = providers.gradleProperty("coremod_plugin_class").orElse("").get()
val coremodEnabled = providers.gradleProperty("enable_coremod").map(String::toBoolean)
    .orElse(configuredCoremod.isNotBlank()).get()
val coremodClass = if (coremodEnabled) configuredCoremod.ifBlank { "$modPackage.core.LoadingPlugin" } else ""

// Compatibility bridge for Pulsar-specific applied Groovy scripts.
extra["mixinEnabled"] = mixinEnabled
extra["shadowEnabled"] = shadowEnabled
extra["spotlessEnabled"] = spotlessEnabled
extra["modPackage"] = modPackage
extra["accessTransformerNames"] = accessTransformerNames
extra["atEnabled"] = atEnabled
extra["coremodEnabled"] = coremodEnabled

group = modPackage
base.archivesName.set(modId)
require(modId.matches(Regex("[a-z][a-z0-9_-]*"))) {
    "mod_id must start with a lowercase letter and contain only lowercase letters, numbers, underscores or hyphens."
}

if (shadowEnabled) apply(plugin = "com.gradleup.shadow")

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
    if (propertyFlag("generate_sources_jar")) withSourcesJar()
    if (propertyFlag("generate_javadocs_jar")) withJavadocJar()
}

val contain = configurations.create("contain")
val containedFiles = contain.elements
configurations.implementation { extendsFrom(contain) }
if (shadowEnabled) {
    val shade = configurations.create("shade")
    configurations.implementation { extendsFrom(shade) }
}

listOfNotNull(contain, configurations.findByName("shade")).forEach { embedded ->
    embedded.isCanBeConsumed = false
    embedded.attributes {
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
        attributeProvider(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, java.toolchain.languageVersion.map { it.asInt() })
    }
}

dependencies {
    implementation(cleanroom.userdev(propertyString("cleanroom_version")) {
        accessTransformers.from(accessTransformerNames.map { "src/main/resources/META-INF/$it" })
    })
    if (propertyFlag("use_asset_mover")) {
        implementation("com.cleanroommc:assetmover:$assetMoverVersion")
    }
    if (testingEnabled) {
        testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
        testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    }
}
if (mixinEnabled) {
    // Match the compile-only APIs to the processors selected from this Loader.
    configurations.compileOnly.get().dependencies.addAllLater(providers.provider {
        configurations.annotationProcessor.get().allDependencies.filter {
            it.group == "com.cleanroommc" && it.name in setOf("cleanmix", "mixinextras-common")
        }.map { (it.copy() as ModuleDependency).apply { isTransitive = false } }
    })
}

sourceSets.main {
    val packagePath = modPackage.replace('.', '/')
    val enabledTransformers = accessTransformerNames
    if (!mixinEnabled) java.exclude("$packagePath/mixin/**")
    if (coremodClass.isBlank()) java.exclude("$packagePath/core/**")
    resources.exclude {
        it.path.startsWith("META-INF/") && it.name.endsWith("_at.cfg") && it.name !in enabledTransformers
    }
    if (!mixinEnabled) resources.exclude("*.mixin.json")
}
if (!testingEnabled) sourceSets.test { java.setSrcDirs(emptyList<String>()) }

tokenEnvoy {
    sourceSet("main") {
        set("MOD_ID", modId)
        set("MOD_NAME", modName)
        set("MOD_VERSION", modVersion)
        set("MOD_UPDATE_JSON", propertyString("mod_update_json"))
        set("MOD_PACKAGE", modPackage)
        set("CLIENT_PROXY", "$modPackage.proxy.ClientProxy")
        set("SERVER_PROXY", "$modPackage.proxy.CommonProxy")
        set("MIXIN_REFMAP", providers.gradleProperty("cg.userdev.refmap"))
        set("MOD_ID_JSON", JsonOutput.toJson(modId))
        set("MOD_NAME_JSON", JsonOutput.toJson(modName))
        set("MOD_VERSION_JSON", JsonOutput.toJson(modVersion))
        set("MOD_DESCRIPTION_JSON", JsonOutput.toJson(propertyString("mod_description")))
        set("MOD_AUTHORS_JSON", JsonOutput.toJson(propertyString("mod_authors").split(',').map(String::trim).filter(String::isNotBlank)))
        set("MOD_CREDITS_JSON", JsonOutput.toJson(propertyString("mod_credits")))
        set("MOD_URL_JSON", JsonOutput.toJson(propertyString("mod_url")))
        set("MOD_UPDATE_JSON_JSON", JsonOutput.toJson(propertyString("mod_update_json")))
        set("MOD_LOGO_JSON", JsonOutput.toJson(propertyString("mod_logo_path")))
        set("MOD_ISSUE_TRACKER_JSON", JsonOutput.toJson(propertyString("mod_issue_tracker")))
        set("PACK_DESCRIPTION_JSON", JsonOutput.toJson("$modName Resources"))
        classes { include("**/*.class") }
        resources { include("mcmod.info", "pack.mcmeta", "*.mixin.json") }
    }
}

tasks.processResources {
    filteringCharset = "UTF-8"
    rename("modid.mixin.json", "$modId.mixin.json")
}
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }
tasks.withType<Jar>().configureEach {
    from("LICENSE.md") { into("META-INF") }
    if (name == "jar" || name == "shadowJar") {
        val embeddedFiles = containedFiles
        doFirst {
            val files = embeddedFiles.get()
            if (files.isNotEmpty()) {
                (this as Jar).manifest.attributes(
                    "ContainedDeps" to files.joinToString(" ") { it.asFile.name },
                    "NonModDeps" to "true"
                )
            }
        }
    }
}
tasks.test {
    enabled = testingEnabled
    useJUnitPlatform()
    testLogging.showStandardStreams = propertyFlag("show_testing_output")
}

apply(from = "gradle/scripts/pulsar-test-configurations.gradle")
apply(from = "gradle/scripts/dependencies.gradle")
apply(from = "gradle/scripts/pulsar-testing.gradle")
apply(from = "gradle/scripts/mixin.gradle.kts")
if (providers.gradleProperty("pulsarPlayTest").orElse("false").get().toBoolean()) {
    apply(from = "gradle/scripts/playtest.gradle")
}
apply(from = "gradle/scripts/runs.gradle.kts")
if (providers.gradleProperty("pulsarLoadTest").orElse("false").get().toBoolean()) {
    apply(from = "gradle/scripts/loadtest.gradle")
}
if (spotlessEnabled) {
    apply(plugin = "com.diffplug.spotless")
    configure<SpotlessExtension> {
        encoding("UTF-8")
        lineEndings = com.diffplug.spotless.LineEnding.UNIX
        java {
            target("src/main/java/**/*.java", "src/test/java/**/*.java", "src/apiExample/java/**/*.java", "src/playTest/java/**/*.java")
            toggleOffOn()
            importOrderFile("gradle/spotless/spotless.importorder")
            removeUnusedImports()
            eclipse().configFile("gradle/spotless/spotless.eclipseformat.xml")
            trimTrailingWhitespace()
            endWithNewline()
        }
        format("misc") {
            target("*.gradle.kts", "*.gradle", "*.properties", ".gitignore", ".gitattributes",
                "gradle/scripts/*.gradle.kts", "gradle/scripts/*.gradle", ".github/workflows/*.yml")
            trimTrailingWhitespace()
            endWithNewline()
        }
    }
}

idea {
    module {
        inheritOutputDirs = true
        isDownloadSources = true
    }
    project {
        settings {
            runConfigurations {
                create("1. Build", Gradle::class.java) { taskNames = listOf("build") }
                create("2. Run Client", Gradle::class.java) { taskNames = listOf("runClient") }
                create("3. Run Server", Gradle::class.java) { taskNames = listOf("runServer") }
                if (spotlessEnabled) {
                    create("4. Apply Spotless", Gradle::class.java) { taskNames = listOf("spotlessApply") }
                }
            }
        }
    }
}

tasks.jar {
    duplicatesStrategy = DuplicatesStrategy.FAIL
    from(contain) { into("/") }
    manifest {
        attributes("ModType" to "CRL")
        // The compat config is not required: a third-party hook that no longer fits is logged and skipped.
        if (mixinEnabled) attributes("MixinConfigs" to "$modId.mixin.json,$modId.compat.mixin.json")
        if (accessTransformerNames.isNotEmpty()) attributes("FMLAT" to accessTransformerNames.joinToString(" "))
        if (coremodClass.isNotBlank()) {
            attributes("FMLCorePlugin" to coremodClass)
            if (propertyFlag("coremod_includes_mod")) {
                attributes("FMLCorePluginContainsFMLMod" to "true", "ForceLoadAsMod" to "true")
            }
        }
    }
}
if (shadowEnabled) {
    val shadowJar = tasks.named<ShadowJar>("shadowJar") {
        dependsOn(tasks.jar)
        configurations = listOf(project.configurations.getByName("shade"))
        archiveClassifier.set("shadow-mcp")
        destinationDirectory.set(layout.buildDirectory.dir("intermediates/shadow"))
        from(contain) { into("/") }
    }
    tasks.named<RenameJar>("reobfJar") {
        from(shadowJar)
        archiveClassifier.set("")
    }
}

val curseforgeProjectId = propertyString("curseforge_project_id")
val modrinthProjectId = propertyString("modrinth_project_id")
val remotePublishing = propertyFlag("publish_to_maven")
val localPublishing = propertyFlag("publish_to_local_maven")

// Retain com.sumirelabs:pulsar-api and avoid publishing the game dependency graph.
apply(from = "gradle/scripts/api.gradle")
apply(from = "gradle/scripts/publishing.gradle")
apply(from = "gradle/scripts/verification.gradle.kts")
apply(from = "gradle/scripts/extra.gradle.kts")
apply(from = "gradle/scripts/pulsar-verification.gradle")

val releaseType = versioning.stage.map { stage ->
    stage.name.lowercase().let { if (it == "rc") "beta" else it }
}
tasks.register("printReleaseType") {
    inputs.property("releaseType", releaseType)
    doLast { println(inputs.properties.getValue("releaseType")) }
}
val publishMaven = remotePublishing && !localPublishing
val publishCurseforge = curseforgeProjectId.isNotBlank()
val publishModrinth = modrinthProjectId.isNotBlank()
tasks.register("printReleaseInfo") {
    inputs.property("info", releaseType.map { type ->
        JsonOutput.toJson(mapOf(
            "version" to modVersion, "type" to type, "maven" to publishMaven,
            "curseforge" to publishCurseforge, "modrinth" to publishModrinth
        ))
    })
    doLast { println(inputs.properties.getValue("info")) }
}
