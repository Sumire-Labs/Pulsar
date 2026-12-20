import com.gtnewhorizons.retrofuturagradle.minecraft.RunMinecraftTask
import xyz.wagyourtail.jvmdg.gradle.task.DowngradeJar
import xyz.wagyourtail.jvmdg.gradle.task.ShadeJar
import java.nio.file.Files
import java.nio.file.StandardCopyOption

buildscript {
    // Make the project's plugin task types available to this applied Kotlin script.
    dependencies {
        classpath(files(rootProject.buildscript.configurations.getByName("classpath")))
    }
}

// Headless dedicated-server load test. Enable with -PpulsarLoadTest=true.
// -PpulsarLoadBaseline=true runs the same server and driver without Pulsar.
// -PpulsarLoadArgs="-Dpulsar.loadTest.scenario=fly ..." passes driver settings.
// -PpulsarLoadJfr=<file> records a JFR profile of the run.
// The driver jar is installed in the run's mods folder and stays inert without -Dpulsar.loadTest=true.
val sourceSets = extensions.getByType<SourceSetContainer>()
val mainSourceSet = sourceSets.named("main").get()
val loadTest = sourceSets.create("loadTest") {
    compileClasspath = mainSourceSet.compileClasspath
}
val modernJavaVersion = providers.gradleProperty("modern_java_version").get().trim().toInt()
val toolchains = extensions.getByType<JavaToolchainService>()
tasks.named<JavaCompile>(loadTest.compileJavaTaskName) {
    javaCompiler.set(toolchains.compilerFor { languageVersion.set(JavaLanguageVersion.of(modernJavaVersion)) })
    options.release.set(modernJavaVersion)
    options.encoding = "UTF-8"
}

// The game runs on Java 8, so the driver is downgraded like the Mod: jar -> downgrade -> shade the API stubs.
val loadTestDir = layout.buildDirectory.dir("intermediates/loadtest")
val loadJar = tasks.register<Jar>("loadTestJar") {
    from(loadTest.output)
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    archiveFileName.set("pulsar-load-test-modern.jar")
    destinationDirectory.set(loadTestDir)
}
val downgradeLoadJar = tasks.register<DowngradeJar>("downgradeLoadTestJar") {
    inputFile.set(loadJar.flatMap { it.archiveFile })
    classpath = loadTest.compileClasspath
    archiveFileName.set("pulsar-load-test-downgraded.jar")
    destinationDirectory.set(loadTestDir)
}
val driverJar = tasks.register<ShadeJar>("shadeLoadTestJar") {
    inputFile.set(downgradeLoadJar.flatMap { it.archiveFile })
    archiveFileName.set("pulsar-load-test.jar")
    destinationDirectory.set(loadTestDir)
    shadePath.set("com/sumirelabs/pulsar/loadtest/jvmdg/")
}

val baseline = providers.gradleProperty("pulsarLoadBaseline").orElse("false").get().toBoolean()
val loadArgs = providers.gradleProperty("pulsarLoadArgs").orElse("").get().trim()
val jfr = providers.gradleProperty("pulsarLoadJfr").orElse("").get().trim()
// -PpulsarLoadKeepWorld=true uses the run's world as it was left by the previous run.
val keepWorld = providers.gradleProperty("pulsarLoadKeepWorld").orElse("false").get().toBoolean()
val universesDir = layout.buildDirectory.dir("loadtest/worlds").get().asFile
val driverFile = driverJar.flatMap { it.archiveFile }
val pulsarDevJar = files(tasks.named("shadeDowngradedApi"))

fun RunMinecraftTask.withoutPulsar() {
    classpath = classpath.minus(pulsarDevJar)
    extraArgs.set(emptyList<String>())
    extraJvmArgs.set(extraJvmArgs.get().filter { !it.startsWith("-Dfml.coreMods.load=") })
}

fun RunMinecraftTask.installDriver() {
    val mods = workingDir.resolve("mods")
    mods.mkdirs()
    Files.copy(driverFile.get().asFile.toPath(), mods.resolve("pulsar-load-test.jar").toPath(),
        StandardCopyOption.REPLACE_EXISTING)
    jvmArgs("-Dpulsar.loadTest=true")
    if (loadArgs.isNotEmpty()) jvmArgs(loadArgs.split(Regex("\\s+")))
}

tasks.named<RunMinecraftTask>("runServer") {
    dependsOn(driverJar)
    if (baseline) withoutPulsar()
    doFirst {
        val run = this as RunMinecraftTask
        run.installDriver()
        // Saved chunks and entities from an earlier run would change the work measured, so each run generates
        // its world from the fixed seed in server.properties inside a new, empty directory.
        if (!keepWorld) {
            val universe = universesDir.resolve(System.currentTimeMillis().toString())
            universe.mkdirs()
            run.args("--universe", universe.absolutePath)
        }
        run.jvmArgs("-Xms4G", "-Xmx4G")
        if (jfr.isNotEmpty()) run.jvmArgs("-XX:StartFlightRecording=filename=$jfr,settings=profile,dumponexit=true")
        run.args("nogui")
    }
}

// -PpulsarLoadClient=true connects a development client to a running load-test
// server (scenario=toggle) and records client-side light lag.
tasks.named<RunMinecraftTask>("runClient") {
    dependsOn(driverJar)
    if (baseline) withoutPulsar()
    doFirst {
        val run = this as RunMinecraftTask
        run.installDriver()
        run.args("--server", "127.0.0.1", "--port", "25565")
    }
}
