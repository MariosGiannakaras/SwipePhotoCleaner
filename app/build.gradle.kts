import java.net.URI
import java.security.MessageDigest
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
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
        versionCode = 21
        versionName = "0.1.20"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Only the disposable owner-permission diagnostic opts into this
    // alternate debug manifest. Never modify main or release permissions.
    val ownerProof = project.providers.gradleProperty("spcD24OwnerProof").orNull
    require(ownerProof == null || ownerProof == "true")
    if (ownerProof == "true") {
        sourceSets.getByName("debug").manifest.srcFile("src/d24OwnerProof/AndroidManifest.xml")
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

val protobufRuntimeVersion = "4.27.5"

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
    // Static offline vector rendering; inputs are bounded and screened before parsing.
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("com.google.mediapipe:tasks-vision:1.1.0")
    constraints {
        // MediaPipe 1.1.0 resolves 4.26.1, vulnerable to CVE-2024-7254.
        implementation("com.google.protobuf:protobuf-javalite:$protobufRuntimeVersion") {
            because("Minimum fixed 4.x runtime for GHSA-735f-pc8j-v9w8")
        }
    }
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
// Prefetch the security-pinned runtime before CI compilation. A transient
// upstream artifact GET can then be retried without rerunning app/test tasks.
val validationProtobufArtifact = configurations.create("validationProtobufArtifact") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
dependencies.add(validationProtobufArtifact.name,
    "com.google.protobuf:protobuf-javalite:$protobufRuntimeVersion")
tasks.register<Copy>("prepareValidationProtobuf") {
    from(validationProtobufArtifact)
    into(layout.buildDirectory.dir("validation-dependencies"))
}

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
// A typed task owns the generated directory for each app variant. AGP wires
// asset consumers (including merge/packaging) to its output automatically.
abstract class PrepareSimilarityModel : DefaultTask() {
    @get:Input
    abstract val modelUrl: Property<String>

    @get:Input
    abstract val modelSha256: Property<String>

    @get:Input
    abstract val modelSize: Property<Int>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        val expectedSize = modelSize.get()
        val connection = URI(modelUrl.get()).toURL().openConnection()
        connection.connectTimeout = 30_000
        connection.readTimeout = 60_000
        val bytes = connection.getInputStream().use { it.readNBytes(expectedSize + 1) }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        check(bytes.size == expectedSize && sha == modelSha256.get()) {
            "Similarity model integrity check failed"
        }
        val file = outputDirectory.file("mobilenet_v3_small.tflite").get().asFile
        file.parentFile.mkdirs()
        file.writeBytes(bytes)
    }
}

androidComponents.onVariants { variant ->
    val capitalizedName = variant.name.replaceFirstChar { it.uppercaseChar() }
    val prepareModel = tasks.register<PrepareSimilarityModel>("prepare${capitalizedName}SimilarityModel") {
        modelUrl.set("https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/1/mobilenet_v3_small.tflite")
        modelSha256.set("bbbb4c51a55a53905af1daec995ca1aae355046f8839bb8c9f5ce9271394bc40")
        modelSize.set(4_117_670)
    }
    // Fail configuration rather than silently omit the model from an app variant.
    checkNotNull(variant.sources.assets).addGeneratedSourceDirectory(
        prepareModel,
        PrepareSimilarityModel::outputDirectory
    )
}

android.androidResources.noCompress += "tflite"
