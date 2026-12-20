import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import com.gtnewhorizons.retrofuturagradle.minecraft.RunMinecraftTask
import xyz.wagyourtail.jvmdg.gradle.task.files.DowngradeFiles

buildscript {
    // Make the project's plugin task types available to this applied Kotlin script.
    dependencies {
        classpath(files(rootProject.buildscript.configurations.getByName("classpath")))
    }
}

// Project-specific customizations. Applied after the template scripts.
// With enable_shadow=true:
// tasks.named<ShadowJar>("shadowJar") {
//     relocate("org.example.library", "${providers.gradleProperty("root_package").get()}.internal.library")
// }

fun flag(name: String) = providers.gradleProperty(name).orElse("false").get().toBoolean()

// Keep the client and the server apart: run/client and run/server.
listOf("runClient", "runServer").forEach { runName ->
    tasks.named<RunMinecraftTask>(runName) {
        workingDir = layout.projectDirectory.dir("run/" + runName.removePrefix("run").lowercase()).asFile
        doFirst { workingDir.mkdirs() }
    }
}

// Test classes also reference the Mod's compile-only dependencies.
val mainCompileClasspath = extensions.getByType<SourceSetContainer>().named("main").get().compileClasspath
tasks.named<DowngradeFiles>("downgradeTestClasses") { classpath = classpath + mainCompileClasspath }

// Compatibility probes, and the optional GPU and benchmark fixtures.
apply(from = "gradle/scripts/pulsar-test-configurations.gradle")
apply(from = "gradle/scripts/pulsar-test-dependencies.gradle")
apply(from = "gradle/scripts/pulsar-testing.gradle")
// -PpulsarPlayTest=true: the client observer jar. -PpulsarLoadTest=true: the dedicated-server load test.
if (flag("pulsarPlayTest")) apply(from = "gradle/scripts/playtest.gradle.kts")
if (flag("pulsarLoadTest")) apply(from = "gradle/scripts/loadtest.gradle.kts")
// The compile-only API artifact, and the checks of Pulsar's own constants and Mixin mappings in the distributable jar.
apply(from = "gradle/scripts/api.gradle")
apply(from = "gradle/scripts/pulsar-verification.gradle")
