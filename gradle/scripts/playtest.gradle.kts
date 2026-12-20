import com.gtnewhorizons.retrofuturagradle.mcp.ReobfuscatedJar
import xyz.wagyourtail.jvmdg.gradle.task.DowngradeJar
import xyz.wagyourtail.jvmdg.gradle.task.ShadeJar

buildscript {
    // Make the project's plugin task types available to this applied Kotlin script.
    dependencies {
        classpath(files(rootProject.buildscript.configurations.getByName("classpath")))
    }
}

// The observer is installed only in separate play-test clients. Enable with -PpulsarPlayTest=true.
val sourceSets = extensions.getByType<SourceSetContainer>()
val mainSourceSet = sourceSets.named("main").get()
val playTest = sourceSets.create("playTest") {
    compileClasspath = mainSourceSet.output + mainSourceSet.compileClasspath
}
val modernJavaVersion = providers.gradleProperty("modern_java_version").get().trim().toInt()
val toolchains = extensions.getByType<JavaToolchainService>()
tasks.named<JavaCompile>(playTest.compileJavaTaskName) {
    javaCompiler.set(toolchains.compilerFor { languageVersion.set(JavaLanguageVersion.of(modernJavaVersion)) })
    options.release.set(modernJavaVersion)
    options.encoding = "UTF-8"
}

// The game runs on Java 8, so the observer is downgraded like the Mod, then renamed to SRG like the Mod.
val playTestDir = layout.buildDirectory.dir("intermediates/playtest")
val playJar = tasks.register<Jar>("playTestJar") {
    from(playTest.output)
    archiveFileName.set("pulsar-play-test-modern.jar")
    destinationDirectory.set(playTestDir)
}
val downgradePlayJar = tasks.register<DowngradeJar>("downgradePlayTestJar") {
    inputFile.set(playJar.flatMap { it.archiveFile })
    classpath = playTest.compileClasspath
    archiveFileName.set("pulsar-play-test-downgraded.jar")
    destinationDirectory.set(playTestDir)
}
val shadePlayJar = tasks.register<ShadeJar>("shadePlayTestJar") {
    inputFile.set(downgradePlayJar.flatMap { it.archiveFile })
    archiveFileName.set("pulsar-play-test-mcp.jar")
    destinationDirectory.set(playTestDir)
    shadePath.set("com/sumirelabs/pulsar/playtest/jvmdg/")
}
val runtimeJar = tasks.named<ReobfuscatedJar>("reobfJar")
tasks.register<ReobfuscatedJar>("reobfPlayTestJar") {
    inputJar.set(shadePlayJar.flatMap { it.archiveFile })
    mcVersion.set(runtimeJar.flatMap { it.mcVersion })
    srg.set(runtimeJar.flatMap { it.srg })
    fieldCsv.set(runtimeJar.flatMap { it.fieldCsv })
    methodCsv.set(runtimeJar.flatMap { it.methodCsv })
    exceptorCfg.set(runtimeJar.flatMap { it.exceptorCfg })
    recompMcJar.set(runtimeJar.flatMap { it.recompMcJar })
    referenceClasspath.from(mainSourceSet.compileClasspath, mainSourceSet.output)
    archiveFileName.set("pulsar-play-test.jar")
    destinationDirectory.set(layout.buildDirectory.dir("playtest"))
}
