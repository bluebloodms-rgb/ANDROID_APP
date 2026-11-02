import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.dagger.hilt.android")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.dronegcs.app"
    compileSdk = 34
    buildToolsVersion = "34.0.0"

    defaultConfig {
        applicationId = "com.dronegcs.app"
        minSdk = 26
        targetSdk = 34
        // Version convention (HANDOFF §3): bump versionCode on EVERY build that
        // gets installed, and versionName per work batch (patch = fixes only,
        // minor = features/deps/toolchain). The session log header prints both
        // plus GIT_SHA, so any two devices/logs can be compared build-for-build.
        versionCode = 6
        versionName = "1.3.0"

        // Short git hash of the nested ANDROID_APP repo at build time — two
        // installs of the same versionName are distinguishable in gcs.log.
        val gitSha: String = runCatching {
            val proc = ProcessBuilder("git", "rev-parse", "--short=7", "HEAD")
                .directory(rootProject.projectDir.parentFile)
                .start()
            val buffer = ByteArray(64)
            var n = 0
            val ins = proc.inputStream
            while (n < buffer.size) {
                val r = ins.read(buffer, n, buffer.size - n)
                if (r < 0) break
                n += r
            }
            ins.close()
            proc.waitFor()
            String(buffer, 0, n).trim()
        }.getOrNull()?.takeIf { it.matches(Regex("[0-9a-f]{7}")) } ?: "nogit"
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    // ─── Product flavors: the on-device logger is optional ───────────────
    // Owner request 2026-11-02: a clearly-named variant with NO logger and
    // NO MARK button. "full" = everything as documented in HANDOFF §5;
    // "nolog" installs SIDE-BY-SIDE (applicationId .nolog, launcher label
    // "Drone GCS NoLog" via src/nolog/res) and compiles the file logging
    // OUT via BuildConfig.LOGGING: no session files, no crash dumps, no
    // LOG/MARK UI. Debug builds of the nolog flavor keep logcat-only.
    // Version convention §3 per installed variant: nolog carries the NEXT
    // versionCode (7) — it ships as its own install, stamped in the app list.
    flavorDimensions += "logging"
    productFlavors {
        create("full") {
            dimension = "logging"
            buildConfigField("boolean", "LOGGING", "true")
        }
        create("nolog") {
            dimension = "logging"
            applicationIdSuffix = ".nolog"
            versionCode = 7
            versionName = "1.3.0"
            versionNameSuffix = "-nolog"
            buildConfigField("boolean", "LOGGING", "false")
        }
    }

    signingConfigs {
        create("release") {
            val props = Properties().apply {
                val f = rootProject.file("keystore.properties")
                if (f.exists()) f.inputStream().use { load(it) }
            }
            storeFile = file(props.getProperty("storeFile", "release-keystore.jks"))
            storePassword = props.getProperty("storePassword", "")
            keyAlias = props.getProperty("keyAlias", "dronegcs-release")
            keyPassword = props.getProperty("keyPassword", "")
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // (composeOptions removed: with Kotlin 2.x the compiler is configured by
    // org.jetbrains.kotlin.plugin.compose; strong skipping is on by default.)
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // Jetpack Compose BOM
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    // Core Android
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.activity:activity-compose:1.8.2")

    // Compose UI
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.7.0")

    // Hilt
    implementation("com.google.dagger:hilt-android:2.50")
    ksp("com.google.dagger:hilt-android-compiler:2.50")
    implementation("androidx.hilt:hilt-navigation-compose:1.1.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.8.1")

    // Timber logging
    implementation("com.jakewharton.timber:timber:5.0.1")

    // CameraX
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")

    // Media3 (ExoPlayer + RTSP)
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.4.1")

    // DataStore Preferences
    implementation("androidx.datastore:datastore-preferences:1.0.0")

    // Navigation Compose
    implementation("androidx.navigation:navigation-compose:2.7.6")

    // Testing
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // Leak canary: debug builds only — memory-leak traces surface as
    // notifications/Logcat on the device while testing, zero release impact.
    debugImplementation("com.squareup.leakcanary:leakcanary-android:2.14")
}
