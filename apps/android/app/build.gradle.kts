// The Android app: Jetpack Compose and Material 3, Media3 for the media session. AGP 9 builds the Kotlin itself (no Kotlin
// Android plugin).
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "dev.jssoriao.worshiphub"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.jssoriao.worshiphub"
        // Android 10: what Google Play's checks need, and nearly every phone the teams have
        minSdk = 29
        targetSdk = 37
        // scripts/release passes the build number (commits on main) and the version that goes with it
        versionCode = (findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("versionName") as String?) ?: "0.1.0"
        buildConfigField("String", "API_URL", "\"https://worshiphub.jssoriao.dev\"")
        // the debug launch options (local Worker, a starting token, practice, seek); never in a release
        buildConfigField("boolean", "DEV_TOOLS", "false")
    }

    // The key every release is signed with (apps/android/scripts/release creates it once and reads its password from the
    // Keychain). Phones only install an update signed with the same key, so it is backed up apart from this Mac.
    val keystore = System.getenv("WH_KEYSTORE")
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("WH_KEYSTORE_PASSWORD")
                keyAlias = "worship-hub"
                keyPassword = System.getenv("WH_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("boolean", "DEV_TOOLS", "true")
        }
        release {
            // R8: drops what the app does not use (most of the icon set) and shortens names
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        // the release build, shrunk the same way, with the debug launch options: to check R8 left nothing out against the
        // local Worker (signed with the debug key, installs next to the others)
        create("minified") {
            initWith(getByName("release"))
            applicationIdSuffix = ".minified"
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "DEV_TOOLS", "true")
            matchingFallbacks += listOf("release")
        }
    }

    // the minified build may use plain HTTP to the local Worker, as the debug build does
    sourceSets.getByName("minified") {
        manifest.srcFile("src/debug/AndroidManifest.xml")
        res.directories.add("src/debug/res")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        resources.excludes += setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES", "META-INF/*.kotlin_module")
    }
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(project(":kit"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.common)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.serialization.json)
}
