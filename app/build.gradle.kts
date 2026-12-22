import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    kotlin("plugin.serialization") version "2.5.0"
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.fromTarget("17")
        freeCompilerArgs = listOf("-Xjvm-default=all-compatibility", "-opt-in=kotlin.RequiresOptIn")
    }
}

android {
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.dessalines.thumbkey"
        minSdk = 24
        targetSdk = 37
        // GitHub numbers each fork build, so every new build has a higher version than the last
        // and installs over it as an update. A build on a computer keeps the upstream version.
        val forkBuild = System.getenv("FORK_BUILD_NUMBER")?.toIntOrNull()
        versionCode = if (forkBuild != null) 194_000 + forkBuild else 194
        versionName = if (forkBuild != null) "6.1.0-fork.$forkBuild" else "6.1.0"

        // The prediction engine in Rust (rust/predict), built into src/main/jniLibs by the workflow.
        // -PkotlinEngine=true builds the Kotlin engine in its place, to compare the two. Without the
        // library, as in a build on a computer without Rust, the Kotlin engine is used anyway.
        val rustEngine = project.findProperty("kotlinEngine")?.toString() != "true"
        buildConfigField("boolean", "RUST_ENGINE", rustEngine.toString())

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
        ksp { arg("room.schemaLocation", "$projectDir/schemas") }
    }

    // The Kotlin-engine build leaves the Rust library out, so the two builds' sizes compare fairly
    if (project.findProperty("kotlinEngine")?.toString() == "true") {
        packaging { jniLibs.excludes += "**/libthumbkey_predict.so" }
    }

    // Necessary for izzyondroid releases
    dependenciesInfo {
        // Disables dependency metadata when building APKs.
        includeInApk = false
        // Disables dependency metadata when building Android App Bundles.
        includeInBundle = false
    }

    if (project.hasProperty("RELEASE_STORE_FILE")) {
        signingConfigs {
            create("release") {
                storeFile = file(project.property("RELEASE_STORE_FILE")!!)
                storePassword = project.property("RELEASE_STORE_PASSWORD") as String?
                keyAlias = project.property("RELEASE_KEY_ALIAS") as String?
                keyPassword = project.property("RELEASE_KEY_PASSWORD") as String?

                // Optional, specify signing versions used
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }
    buildTypes {
        release {
            if (project.hasProperty("RELEASE_STORE_FILE")) {
                signingConfig = signingConfigs.getByName("release")
            }

            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                // Includes the default ProGuard rules files that are packaged with
                // the Android Gradle plugin. To learn more, go to the section about
                // R8 configuration files.
                getDefaultProguardFile("proguard-android-optimize.txt"),
                // Includes a local, custom Proguard rules file
                "proguard-rules.pro",
            )
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = " (DEBUG)"
        }
        // The build to install on a phone: the same app id and signing key as the debug build,
        // so it installs over it and keeps its settings and learned words, but not debuggable,
        // so nothing over USB can read its private files the way the debug build allows
        create("personal") {
            initWith(getByName("debug"))
            isDebuggable = false
            // The version already says it's the fork
            versionNameSuffix = ""
            matchingFallbacks += listOf("debug")
            // Optimised and shrunk like upstream's release build, which makes Compose much faster
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    lint {
        disable += "MissingTranslation"
        disable += "KtxExtensionAvailable"
        disable += "UseKtx"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    namespace = "com.dessalines.thumbkey"
}

// Unit tests load the Rust engine built for this computer, when rust/predict has been built
tasks.withType<Test>().configureEach {
    systemProperty("java.library.path", rootProject.file("rust/predict/target/release").absolutePath)
    environment("THUMBKEY_REQUIRE_RUST", System.getenv("THUMBKEY_REQUIRE_RUST") ?: "0")
}

dependencies {
    // Unit tests of the prediction engine, which is plain Kotlin
    testImplementation("junit:junit:4.13.2")

    // Password manager logins in the suggestion row
    implementation("androidx.autofill:autofill:1.3.0")

    // Exporting / importing DB helper
    implementation("com.github.dessalines:room-db-export-import:0.1.1")

    // Compose BOM
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.runtime:runtime-livedata:1.13.1")

    // Activities
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.activity:activity-ktx:1.13.0")

    // LiveData
    implementation("androidx.lifecycle:lifecycle-runtime-compose")

    // Navigation
    implementation("androidx.navigation:navigation-compose:2.10.2")

    // Emoji Picker
    implementation("androidx.emoji2:emoji2-emojipicker:1.7.0")

    // Markdown
    implementation("com.github.jeziellago:compose-markdown:0.7.3")

    // Preferences
    implementation("me.zhanghai.compose.preference:library:1.1.1")

    // Input switcher
    implementation("com.louiscad.splitties:splitties-systemservices:3.0.0")
    implementation("com.louiscad.splitties:splitties-views:3.0.0")

    // Room
    // To use Kotlin annotation processing tool
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("androidx.room:room-runtime:2.8.5")
    annotationProcessor("androidx.room:room-compiler:2.8.5")

    // optional - Kotlin Extensions and Coroutines support for Room
    implementation("androidx.room:room-ktx:2.8.5")

    // App compat
    implementation("androidx.appcompat:appcompat:1.8.0")

    // YAML serialization
    implementation("com.charleskorn.kaml:kaml:0.104.0")

    // Kotlin Reflect
    implementation("org.jetbrains.kotlin:kotlin-reflect:2.5.0")

    // Arrow-kt for mutating deeply nested data classes
    implementation("io.arrow-kt:arrow-optics:2.3.0.1")
    ksp("io.arrow-kt:arrow-optics-ksp-plugin:2.3.0.1")

    // Emoji names, shortcodes and emoticons for the emoji search
    implementation("org.kodein.emoji:emoji-kt:2.5.0")

    // Handwriting recognition for sketch mode, fully offline
    implementation("io.github.toldry:glyphsketch:0.1.1")
}
