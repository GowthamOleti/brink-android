import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty

// Android XR build. It compiles the phone app's sources, resources and assets verbatim and runs
// the phone UI itself (MainActivity, BrinkApp). Only the window host differs: in Full Space the app
// sits in a Jetpack XR spatial panel with the navigation rail and mini-player in orbiters, following
// Material's XR guidance; Home Space keeps a normal window. No widgets, Tasker, Wear bridge or Cast.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    // Same namespace as :app so shared code resolves club.cred.brink.R unchanged.
    namespace = "club.cred.brink"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    buildToolsVersion = "36.0.0"

    defaultConfig {
        // XR builds ship in the phone app's Play listing on the Android XR track.
        // Play Console already owns com.brinkpod.app. Keep the existing dev install separate.
        val playPackage = providers.gradleProperty("brink.playPackage").orNull == "true" ||
            providers.gradleProperty("brink.requireReleaseSigning").orNull == "true"
        applicationId = if (playPackage) "com.brinkpod.app" else "club.cred.brink"
        resValue("string", "brink_android_application_id", checkNotNull(applicationId))
        // Android XR headsets run Android 14 (API 34) or later.
        minSdk = 34
        targetSdk = 37
        versionCode = 40_000_000 + providers.gradleProperty("brink.phoneVersionCode").get().toInt()
        versionName = providers.gradleProperty("brink.phoneVersionName").get() + "-xr"
        // The XR build runs the phone UI, so Google library sync stays available as on Automotive.
        val googleSyncClient = providers.gradleProperty("brinkGoogleSyncClientId")
            .orElse(providers.environmentVariable("BRINK_GOOGLE_SYNC_CLIENT_ID")).orElse("").get().trim()
        require(googleSyncClient.isEmpty() || googleSyncClient.matches(Regex("[A-Za-z0-9-]+\\.apps\\.googleusercontent\\.com"))) {
            "Invalid Brink Google sync OAuth Web client ID"
        }
        buildConfigField("String", "GOOGLE_SYNC_CLIENT_ID", "\"$googleSyncClient\"")
        buildConfigField("boolean", "APPLE_SIGN_IN_ENABLED", "false")
        buildConfigField("boolean", "LIBRARY_CLOUD_AUTOMATION_ENABLED", "true")

    }

    sourceSets {
        getByName("main") {
            java.srcDir("../app/src/main/java")
            res.srcDir("../app/src/main/res")
            assets.srcDir("../app/src/main/assets")
        }
    }

    buildTypes {
        release {
            // Same R8 release configuration and keep rules as :app.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "../app/proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures { compose = true; buildConfig = true; resValues = true }
    // Let Android map Google Sans Flex from the APK during first draw.
    androidResources { noCompress += "ttf" }

    lint {
        // Shared phone sources are linted by :app. Here, focus on the XR manifest and window host.
        checkDependencies = false
        lintConfig = file("lint.xml")
    }
}

dependencies {
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:genai-speech-recognition:1.0.0-alpha2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    // Keep in step with :app's dependencies: the shared sources compile against all of them.
    implementation("androidx.work:work-runtime-ktx:2.11.1")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.android.play:review-ktx:2.0.2")
    implementation("com.google.android.engage:engage-core:1.5.9")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.window)
    implementation("dev.chrisbanes.haze:haze-blur:2.1.0")
    implementation(libs.androidx.compose.icons)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.database)
    implementation(libs.androidx.media3.session)
    // Cast stays inert here (no OPTIONS_PROVIDER meta-data): BrinkCast falls back to the local player.
    implementation(libs.androidx.media3.cast)
    implementation("androidx.appcompat:appcompat:1.7.1")
    // Shared phone sources include the Wear OS bridge (BrinkWearRemote.kt); not registered in this manifest.
    implementation(project(":wear:protocol"))
    implementation(libs.play.services.wearable)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    // Jetpack XR Compose: spatial panels, orbiters and space requests. Material's XR components
    // (androidx.xr.compose.material3) need AGP 9.3.1+, so the rail and toggle follow its tokens here.
    implementation(libs.androidx.xr.compose)
    // xr-compose 1.0.0-rc01 pulls SceneCore 1.0.0-rc01, which leaks; Google's release notes say to pin 1.0.0.
    implementation(libs.androidx.xr.scenecore)
    testImplementation("junit:junit:4.13.2")
}

// The XR build compiles the same MPL-covered adaptations as the phone, so it must ship
// their exact sources too (mirrors :app's bundlePocketCastsUiSources).
abstract class BundlePocketCastsUiSources : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceFiles: ConfigurableFileCollection
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun bundle() {
        val root = outputDirectory.get().asFile
        root.deleteRecursively()
        val destination = root.resolve("licenses/pocketcasts/sources").apply { mkdirs() }
        sourceFiles.files.sortedBy { it.name }.forEach { source ->
            check(source.readText().contains("MPL-2.0") || source.readText().contains("Mozilla Public")) {
                "Third-party source lacks its license identifier: ${source.name}"
            }
            source.copyTo(destination.resolve("${source.name}.txt"), overwrite = true)
        }
    }
}
val bundlePocketCastsUiSources = tasks.register<BundlePocketCastsUiSources>("bundlePocketCastsUiSources") {
    sourceFiles.from(fileTree("../app/src/main/java/club/cred/brink/thirdparty") { include("*.kt") })
    sourceFiles.from(fileTree("../app/src/main/res") { include("values*/brink_pc_*.xml") })
    outputDirectory.set(layout.buildDirectory.dir("generated/pocketcasts-ui-assets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(bundlePocketCastsUiSources, BundlePocketCastsUiSources::outputDirectory)
}

// All distribution targets use the same externally supplied upload identity.
apply(from = rootProject.file("gradle/brink-release-signing.gradle"))
