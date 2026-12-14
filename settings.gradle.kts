pluginManagement {
    // Resolve the explicitly versioned Compose plugin directly to its
    // implementation module. Its published marker is POM-only; on CI #19
    // Gradle's speculative marker-JAR HEAD returned 429 and disabled Maven
    // Central for later Android test dependencies. Keep the root version
    // pin, repositories and all versionless subproject applications intact.
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "org.jetbrains.kotlin.plugin.compose") {
                requested.version?.let { version ->
                    useModule("org.jetbrains.kotlin:compose-compiler-gradle-plugin:$version")
                }
            }
        }
    }
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "SwipePhotoCleaner"
include(":app")
// Disposable separate-UID synthetic fixture, installed only in CI emulator.
include(":m06fixture")
