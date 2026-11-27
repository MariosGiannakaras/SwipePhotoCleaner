import java.net.URI
import java.security.MessageDigest
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.testing.Test

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.marios.swipephotocleaner"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.marios.swipephotocleaner"
        minSdk = 30
        targetSdk = 37
        versionCode = 4
        versionName = "0.1.3"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("com.google.mediapipe:tasks-vision:1.1.0")
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    // API 37 removes InputManager.getInstance(); keep Compose tests on the fixed stable Espresso.
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

/*
 * Robolectric loads API-35's android-all-instrumented jar at test runtime.
 * Its own MavenArtifactFetcher does not use Gradle's repositories/cache/retries
 * and can fail in CI even after Kotlin compilation succeeds. Resolve exactly
 * the SDK artifact expected by the pinned Robolectric 4.18 via Gradle before
 * any JVM test starts, then use the local jar directory (no test-time network).
 * The Robolectric tests explicitly use API 35 (@Config), independently of
 * the app target; update this artifact when changing Robolectric or test SDK.
 */
val robolectricSdkArtifact = configurations.create("robolectricSdkArtifact") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
dependencies.add(
    robolectricSdkArtifact.name,
    "org.robolectric:android-all-instrumented:15-robolectric-14663667-2-i7"
)
val robolectricJarDirectory = layout.buildDirectory.dir("robolectric-sdks")
val prepareRobolectricSdk = tasks.register<Copy>("prepareRobolectricSdk") {
    from(robolectricSdkArtifact)
    into(robolectricJarDirectory)
}
tasks.withType<Test>().configureEach {
    dependsOn(prepareRobolectricSdk)
    systemProperty(
        "robolectric.dependency.dir",
        robolectricJarDirectory.get().asFile.absolutePath
    )
}

// The documented Google model is a build input, never a runtime download.
// Pin both its exact artifact version and the model-card SHA-256.
val similarityModelDir = layout.buildDirectory.dir("generated/similarityModel")
val prepareSimilarityModel = tasks.register("prepareSimilarityModel") {
    val output = similarityModelDir.map { it.file("mobilenet_v3_small.tflite") }
    outputs.file(output)
    val modelUrl = "https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/1/mobilenet_v3_small.tflite"
    val modelHash = "bbbb4c51a55a53905af1daec995ca1aae355046f8839bb8c9f5ce9271394bc40"
    inputs.property("modelUrl", modelUrl)
    inputs.property("modelSha256", modelHash)
    doLast {
        val file = output.get().asFile
        file.parentFile.mkdirs()
        val connection = URI(modelUrl).toURL().openConnection()
        connection.connectTimeout = 30_000
        connection.readTimeout = 60_000
        val bytes = connection.getInputStream().use { it.readNBytes(4_117_671) }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        check(bytes.size == 4_117_670 && sha == modelHash) { "Similarity model integrity check failed" }
        file.writeBytes(bytes)
    }
}
android.sourceSets.getByName("main").assets.srcDir(similarityModelDir)
android.androidResources.noCompress += "tflite"
tasks.configureEach {
    if ((name.startsWith("merge") && name.endsWith("Assets")) || name == "compileDebugKotlin")
        dependsOn(prepareSimilarityModel)
}
