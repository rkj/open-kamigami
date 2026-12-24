plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    jvm {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        jvmMain.dependencies {
            implementation(project(":shared"))
            implementation(compose.desktop.currentOs)
            implementation(compose.material3)
            implementation("com.googlecode.lanterna:lanterna:3.1.2")
            implementation("com.badlogicgames.jamepad:jamepad:2.30.0.0")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
            implementation("org.slf4j:slf4j-simple:2.0.17")
        }
    }
}

compose.desktop {
    application {
        mainClass = "openkamigami.desktop.MainKt"
        nativeDistributions {
            targetFormats(org.jetbrains.compose.desktop.application.dsl.TargetFormat.Deb)
            modules("java.naming", "java.sql", "jdk.unsupported")
            packageName = "OpenKamigami"
            packageVersion = "0.1.0"
            appResourcesRootDir.set(project.layout.projectDirectory.dir("packaging"))
            licenseFile.set(rootProject.file("LICENSE"))
        }
    }
}

tasks.withType<JavaExec>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.register<JavaExec>("smokeCli") {
    group = "application"
    description = "Run the interactive BlueZ command-line smoke tester."
    mainClass.set("openkamigami.desktop.SmokeCliKt")

    dependsOn("jvmJar")
    val jvmCompilation = kotlin.targets.named("jvm").get().compilations.getByName("main")
    classpath = files(jvmCompilation.output.allOutputs, jvmCompilation.runtimeDependencyFiles)
    standardInput = System.`in`
}

tasks.register("writeSmokeCliClasspath") {
    group = "application"
    description = "Write the runtime classpath for launching the terminal smoke tester directly."
    notCompatibleWithConfigurationCache("Classpath is resolved at execution time for the direct TUI launcher.")

    dependsOn("jvmJar")
    val outputFile = layout.buildDirectory.file("smokeCli/classpath.txt")
    outputs.file(outputFile)

    doLast {
        val jvmCompilation = kotlin.targets.named("jvm").get().compilations.getByName("main")
        val classpath = files(jvmCompilation.output.allOutputs, jvmCompilation.runtimeDependencyFiles).asPath
        val file = outputFile.get().asFile
        file.parentFile.mkdirs()
        file.writeText(classpath)
    }
}

tasks.register<JavaExec>("rainbowTest") {
    group = "application"
    description = "Scan for all robots, connect, and rotate eye colors every two seconds."
    mainClass.set("openkamigami.desktop.RainbowTestKt")

    dependsOn("jvmJar")
    val jvmCompilation = kotlin.targets.named("jvm").get().compilations.getByName("main")
    classpath = files(jvmCompilation.output.allOutputs, jvmCompilation.runtimeDependencyFiles)
}

tasks.register<JavaExec>("controllerProbe") {
    group = "application"
    description = "List SDL-normalized controllers and print left-stick drive input."
    mainClass.set("openkamigami.desktop.ControllerProbeKt")

    dependsOn("jvmJar")
    val jvmCompilation = kotlin.targets.named("jvm").get().compilations.getByName("main")
    classpath = files(jvmCompilation.output.allOutputs, jvmCompilation.runtimeDependencyFiles)
}
