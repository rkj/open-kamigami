plugins {
    id("com.android.application")
}

android {
    namespace = "openkamigami.controller"
    compileSdk = 36
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "openkamigami.controller"
        minSdk = 23
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-dev"
    }

    val signingVariables = listOf("KAMIGAMI_KEYSTORE", "KAMIGAMI_STORE_PASSWORD", "KAMIGAMI_KEY_ALIAS", "KAMIGAMI_KEY_PASSWORD")
    val releaseCredentials = signingVariables.associateWith { providers.environmentVariable(it).orNull }
    require(releaseCredentials.values.all { it == null } || releaseCredentials.values.all { !it.isNullOrBlank() }) {
        "Provide all four KAMIGAMI signing environment variables, or leave all unset for an unsigned build."
    }
    if (releaseCredentials.values.all { !it.isNullOrBlank() }) {
        val upload = signingConfigs.create("upload") {
            storeFile = file(releaseCredentials.getValue("KAMIGAMI_KEYSTORE")!!)
            storePassword = releaseCredentials.getValue("KAMIGAMI_STORE_PASSWORD")
            keyAlias = releaseCredentials.getValue("KAMIGAMI_KEY_ALIAS")
            keyPassword = releaseCredentials.getValue("KAMIGAMI_KEY_PASSWORD")
        }
        buildTypes.getByName("release").signingConfig = upload
    }
}

dependencies {
    implementation(project(":shared"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
