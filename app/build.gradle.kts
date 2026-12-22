plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.botphone.iphonebridge"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.botphone.iphonebridge"
        minSdk = 28
        targetSdk = 34
        versionCode = 29
        versionName = "0.3.22"
        // The address the app talks to until the person types another one. Build against your own server with -PserverUrl=https://bots.example.org
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"" + (project.findProperty("serverUrl") as String? ?: "https://botphone.app") + "\"")
    }

    // The CI build is unsigned on purpose: the release key is never in CI. The project signs the CI-built APK elsewhere; anyone can check the
    // result against the source (docs/REBUILDING.md). Set BP_COMPANION_KEYSTORE (and the three BP_COMPANION_* values below) to sign a build
    // of your own with your own key.
    signingConfigs {
        create("release") {
            System.getenv("BP_COMPANION_KEYSTORE")?.let { storeFile = file(it) }
            storePassword = System.getenv("BP_COMPANION_STORE_PASSWORD")
            keyAlias = System.getenv("BP_COMPANION_KEY_ALIAS")
            keyPassword = System.getenv("BP_COMPANION_KEY_PASSWORD")
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            vcsInfo.include = false   // no git revision in META-INF: a build from a tarball or a fork equals a build from the clone
            if (System.getenv("BP_COMPANION_KEYSTORE") != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }

    sourceSets {
        getByName("main").java.srcDir("src/main/kotlin")
        getByName("test").java.srcDir("src/test/kotlin")
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
}
