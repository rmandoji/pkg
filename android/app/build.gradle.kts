plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The web app is shared with the desktop version: index.html, vis-network and a test photo are copied
// from the repository root at build time, so there is only one copy to maintain.
val webAssets = layout.buildDirectory.dir("generated/webassets")
val copyWebApp by tasks.registering(Copy::class) {
    from(rootDir.parentFile) {
        include("index.html", "lib/vis-network.min.js", "test-images/app-graph-mike-kathy.jpg")
    }
    into(webAssets)
}

android {
    namespace = "app.pkg.graph"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.pkg.graph"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = "1.4-android"
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key so the APK installs without extra setup; replace for a store release.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    sourceSets["main"].assets.srcDir(webAssets)

    // llama-server is shipped as lib*.so so Android unpacks it into the app's native library folder,
    // the only place an app may run a program from.
    packaging { jniLibs { useLegacyPackaging = true } }
}

tasks.named("preBuild") { dependsOn(copyWebApp) }
