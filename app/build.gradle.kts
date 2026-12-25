import java.net.URL

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.example.vrshell"
    compileSdk = 34
    defaultConfig { applicationId = "com.example.vrshell"; minSdk = 26; targetSdk = 29; versionCode = 1; versionName = "1.0" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        resources {
            excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.md", "META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/DEPENDENCIES")
        }
    }
}
dependencies {
    implementation("dev.mobile:dadb:1.2.9")
    implementation("com.google.mediapipe:tasks-vision:0.10.14")
}

// Download the hand-tracking model once, before the build packages assets.
val modelFile = file("src/main/assets/hand_landmarker.task")
tasks.register("downloadHandModel") {
    outputs.file(modelFile)
    doLast {
        if (!modelFile.exists()) {
            modelFile.parentFile.mkdirs()
            URL("https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task")
                .openStream().use { i -> modelFile.outputStream().use { o -> i.copyTo(o) } }
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn("downloadHandModel") }
