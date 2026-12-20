plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.openkaraoke"
    compileSdk = 36

    // A fixed signing key for sideloaded debug builds.
    //
    // The default debug keystore is generated per machine (AGP creates
    // ~/.android/debug.keystore on first build), so every CI runner signs with a
    // *different* certificate. Android then refuses to update an installed copy
    // over a differently-signed one ("App not installed" / "Check the APK").
    // Signing with this checked-in development key makes consecutive CI builds
    // installable over each other. It is not a secret: it only signs debug builds.
    signingConfigs {
        create("sharedDebug") {
            storeFile = file("openkaraoke-debug.keystore")
            storePassword = "android"
            keyAlias = "openkaraoke"
            keyPassword = "android"
            // Sign with v1 (JAR) as well as v2/v3. AGP turns v1 off for minSdk >= 26,
            // and a genuine Android 9 verifies v2 natively — but v1 costs ~nothing and
            // removes the one scheme-level difference between this APK and sideloaded
            // APKs that install fine on the same device (KARA-OKAY, for one).
            enableV1Signing = true
            enableV2Signing = true
        }
    }

    defaultConfig {
        applicationId = "com.openkaraoke"
        // Floor is API 27 (Android 8.1): the target device reports "Android 9" in
        // its settings marketing but runs build #27 — adb said it exactly:
        // INSTALL_FAILED_OLDER_SDK "Requires newer sdk version #28 (current
        // version is #27)". Every build with minSdk 28 could never install there.
        // D8 emits dex.038 for minSdk 27 (Android 8.0's format), which 8.1 reads.
        minSdk = 27
        targetSdk = 36
        // CI passes -PversionCode=<run number> so each published build supersedes
        // the previous one (Android refuses to install a lower versionCode).
        versionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // Deliberate tradeoff, not an oversight: the published artifact is the
            // debug-signed build (CI runs :app:assembleDebug and uploads that), so this
            // release block is a fallback only. Turning on R8 here would need a keep-rule
            // pass for kotlinx.serialization's generated serializers before it could
            // ship — an APK-breaking failure mode for a ~20 % size win that assembleDebug
            // does not get anyway. If minify is ever enabled, validate the release build
            // on-device before publishing it.
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("sharedDebug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    kotlinOptions {
        jvmTarget = "1.8"
        freeCompilerArgs += "-opt-in=kotlin.RequiresOptIn"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = libs.versions.composeCompiler.get()
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1,LGPL3.0,LGPL3.0,LICENSE,NOTICE}"
            excludes += "/META-INF/{AL2.0,LGPL2.1,LGPL3.0,LGPL3.0,LICENSE,NOTICE}.kotlin"
        }
    }
}

dependencies {
    // Compose BOM
    implementation(platform(libs.androidx.compose.bom))

    // Compose runtime
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    // Compose UI
    implementation(libs.compose.ui)
    implementation(libs.compose.graphics)
    implementation(libs.compose.tooling)
    implementation(libs.compose.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)

    // Networking
    implementation(libs.okhttp)
    implementation(libs.okio)

    // QR code generation
    implementation(libs.zxingAndroidEmbedded)

    // Serialization
    implementation(libs.kotlinx.serialization.json)

    // Test
    testImplementation(libs.junit)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.androidx.test.core)
}
