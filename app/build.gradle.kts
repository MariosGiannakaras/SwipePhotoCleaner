import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.testing.Test

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val syntheticUpgradeBaseline = providers.gradleProperty("spcSyntheticUpgradeBaseline").orNull == "true"

android {
    namespace = "com.marios.swipephotocleaner"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.marios.swipephotocleaner"
        minSdk = 30
        targetSdk = 35
        versionCode = if (syntheticUpgradeBaseline) 1 else 2
        versionName = if (syntheticUpgradeBaseline) "0.1.0" else "0.1.1"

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
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.04.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    implementation("androidx.room:room-runtime:2.7.1")
    implementation("androidx.room:room-ktx:2.7.1")
    ksp("androidx.room:room-compiler:2.7.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    // API 37 removes InputManager.getInstance(); keep Compose tests on the fixed stable Espresso.
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test:core:1.6.1")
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
 * Update this artifact coordinate when upgrading Robolectric or targetSdk.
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
