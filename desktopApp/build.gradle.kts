plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    jvm()

    sourceSets {
        jvmMain.dependencies {
            implementation(project(":shared"))
            implementation(compose.desktop.currentOs)
            implementation(compose.material3)
            implementation("com.googlecode.lanterna:lanterna:3.1.2")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
            implementation("org.slf4j:slf4j-simple:2.0.17")
        }
    }
}

compose.desktop {
    application {
        mainClass = "openkamigami.desktop.MainKt"
        nativeDistributions {
            packageName = "OpenKamigami"
            packageVersion = "0.1.0"
        }
    }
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

tasks.register<JavaExec>("rainbowTest") {
    group = "application"
    description = "Scan for all robots, connect, and rotate eye colors every two seconds."
    mainClass.set("openkamigami.desktop.RainbowTestKt")

    dependsOn("jvmJar")
    val jvmCompilation = kotlin.targets.named("jvm").get().compilations.getByName("main")
    classpath = files(jvmCompilation.output.allOutputs, jvmCompilation.runtimeDependencyFiles)
}
