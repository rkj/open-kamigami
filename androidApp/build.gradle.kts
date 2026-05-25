plugins {
    id("com.android.application")
}

android {
    namespace = "openkamigami.controller"
    compileSdk = 36

    defaultConfig {
        applicationId = "openkamigami.controller"
        minSdk = 23
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-dev"
    }
}

dependencies {
    implementation(project(":shared"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
