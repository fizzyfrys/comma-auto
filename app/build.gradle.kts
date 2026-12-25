plugins {
    id("com.android.application")
}

/** Puts the script the comma runs into the app, so the app never carries a second version of it. */
abstract class BundleStreamerTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val script: RegularFileProperty

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun copy() {
        script.get().asFile.copyTo(assets.get().file("commaauto_stream.py").asFile, overwrite = true)
    }
}

androidComponents {
    onVariants { variant ->
        val bundleStreamer = tasks.register<BundleStreamerTask>("bundleStreamer${variant.name.replaceFirstChar { it.uppercase() }}") {
            script = rootProject.layout.projectDirectory.file("tools/comma/commaauto_stream.py")
        }
        variant.sources.assets?.addGeneratedSourceDirectory(bundleStreamer, BundleStreamerTask::assets)
    }
}

android {
    namespace = "ai.comma.auto"
    compileSdk = 36

    defaultConfig {
        applicationId = "ai.comma.auto"
        minSdk = 29
        targetSdk = 36
        // Android only installs an update whose number is not lower than the installed one
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // With the default 512 MB the whole suite spends its time on garbage collection and stalls.
            all { it.maxHeapSize = "2g" }
        }
    }
}

dependencies {
    implementation("androidx.car.app:app:1.4.0")
    implementation("androidx.car.app:app-projected:1.4.0")
    implementation("io.getstream:stream-webrtc-android:1.3.10")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.github.mwiede:jsch:2.28.9")

    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.car.app:app-testing:1.4.0")
    testImplementation("org.robolectric:robolectric:4.11.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}
