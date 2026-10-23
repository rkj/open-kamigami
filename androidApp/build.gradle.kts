plugins {
    id("com.android.application")
}

android {
    namespace = "openkamigami.controller"
    compileSdk = 37
    buildToolsVersion = "37.0.0"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "me.kamyk.openkamigami"
        minSdk = 24
        testInstrumentationRunner = "openkamigami.controller.ControllerTestRunner"
        targetSdk = 37
        versionCode = 3
        versionName = "0.1.0-preview.2"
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
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    implementation(project(":shared"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
