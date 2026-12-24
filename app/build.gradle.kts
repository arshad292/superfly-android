plugins {
    id("com.android.application")
}

val geminiLive = "wss://generativelanguage.googleapis.com/ws/" +
    "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

android {
    namespace = "app.superfly"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.superfly"
        minSdk = 30 // AccessibilityService.takeScreenshot
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
        buildConfigField("String", "LIVE_ENDPOINT", "\"$geminiLive\"")
    }

    buildTypes {
        debug {
            // To test against a local stand-in server: adb reverse tcp:8765 tcp:8765, then build with
            // -PliveEndpoint=ws://localhost:8765
            providers.gradleProperty("liveEndpoint").orNull?.let {
                buildConfigField("String", "LIVE_ENDPOINT", "\"$it\"")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Everyone builds their own copy, so their own debug key will do for installing it.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        warningsAsErrors = true
        disable += "UseRequiresApi" // It's an AndroidX annotation, and Superfly does without AndroidX.
        disable += listOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
    testImplementation("org.json:json:20261213") // android.jar only ships stubs
}
