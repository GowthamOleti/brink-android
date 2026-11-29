plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "club.cred.brink.wear"
    compileSdk = 37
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
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

    buildFeatures { compose = true }
}

dependencies {
    implementation(project(":wear:protocol"))
    implementation(libs.play.services.wearable)
    implementation("androidx.wear.tiles:tiles:1.6.2")
    implementation("androidx.wear.protolayout:protolayout:1.4.2")
    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.2.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    implementation("androidx.work:work-runtime-ktx:2.11.1")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.wear.compose.material3)
    implementation(libs.androidx.wear.compose.foundation)
    implementation(libs.androidx.wear.compose.navigation)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    testImplementation("junit:junit:4.13.2")
}

// All distribution targets use the same externally supplied upload identity.
apply(from = rootProject.file("gradle/brink-release-signing.gradle"))
