plugins {
    id("com.android.application")
}

android {
    namespace = "com.marios.swipephotocleaner.m06fixture"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        // Isolated visibility probe only. Ordinary CI fixtures keep their
        // existing application ID and explicitly queried provider authority.
        val hiddenOwner = project.providers.gradleProperty("spcD24HiddenOwner").orNull
        require(hiddenOwner == null || hiddenOwner == "true")
        applicationId = if (hiddenOwner == "true")
            "com.marios.swipephotocleaner.d24hiddenowner"
        else "com.marios.swipephotocleaner.m06fixture"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "1.0-test-only"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
