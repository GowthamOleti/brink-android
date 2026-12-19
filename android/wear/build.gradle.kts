plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// The same application IDs use the phone's Firebase registration.
val wakeConfig = rootProject.file("app/google-services.json")
if (wakeConfig.exists()) {
    apply(plugin = "com.google.gms.google-services")
    androidComponents.onVariants { variant ->
        val task = "process" + variant.name.replaceFirstChar { it.uppercase() } + "GoogleServices"
        tasks.named<com.google.gms.googleservices.GoogleServicesTask>(task) {
            googleServicesJsonFiles.set(listOf(wakeConfig))
        }
    }
}

android {
    sourceSets.getByName("main").java.srcDir("../app/src/wake/java")
    sourceSets.getByName("main").java.srcDir("../app/src/main/java/club/cred/brink/queue")
    sourceSets.getByName("main").java.srcDir("../app/src/main/java/club/cred/brink/spacing")
    namespace = "club.cred.brink.wear"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    buildToolsVersion = "36.0.0"

    defaultConfig {
        // The Data Layer only pairs apps with the same package name and signing certificate as the phone.
        // Play Console already owns com.brinkpod.app. Keep the existing dev install separate.
        val playPackage = providers.gradleProperty("brink.playPackage").orNull == "true" ||
            providers.gradleProperty("brink.requireReleaseSigning").orNull == "true"
        applicationId = if (playPackage) "com.brinkpod.app" else "club.cred.brink"
        minSdk = 30 // Wear OS 3+
        targetSdk = 37
        // Watch and phone builds share one Play listing, so version codes must never collide.
        versionCode = 100_001
        versionName = "0.1.0-wear"
        val googleSyncClient = providers.gradleProperty("brinkGoogleSyncClientId")
            .orElse(providers.environmentVariable("BRINK_GOOGLE_SYNC_CLIENT_ID")).orElse("").get().trim()
        require(googleSyncClient.isEmpty() || googleSyncClient.matches(Regex("[A-Za-z0-9-]+\\.apps\\.googleusercontent\\.com"))) {
            "Invalid Brink Google sync OAuth Web client ID"
        }
        buildConfigField("String", "GOOGLE_SYNC_CLIENT_ID", "\"$googleSyncClient\"")
    }

    buildTypes {
        release {
            // Watches are the weakest hardware Brink ships to; Compose without R8 starts and scrolls
            // noticeably slower. Manifest components and library consumer rules cover what must be kept.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    }

    buildFeatures { compose = true; buildConfig = true }
}

dependencies {
    implementation(libs.firebase.messaging)
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation(libs.credentials)
    implementation(libs.credentials.play)
    implementation(libs.google.identity)
    implementation(libs.google.auth)
    implementation(libs.appcompat)
    implementation(project(":wear:protocol"))
    implementation(libs.play.services.wearable)
    implementation(libs.androidx.wear.input)
    implementation(libs.androidx.tiles)
    implementation(libs.androidx.protolayout)
    implementation(libs.androidx.protolayout.material3)
    implementation(libs.androidx.watchface.complications.data.source.ktx)
    implementation(libs.coroutines.play)
    implementation(libs.work.runtime)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.wear.compose.material3)
    implementation(libs.androidx.wear.compose.foundation)
    implementation(libs.androidx.wear.compose.navigation)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.session)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}

// All distribution targets use the same externally supplied upload identity.
apply(from = rootProject.file("gradle/brink-release-signing.gradle"))
