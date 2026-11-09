import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty

// Android Automotive OS build. It compiles the phone app's sources, resources and assets
// verbatim, so the car runs the same BrinkPlaybackService, MediaLibrarySession callback,
// BrinkAutoBrowseRepository browse tree, persistence and download stack as the phone.
// Only this module's manifest decides which components exist on the car: no phone
// launcher activity, widgets or shortcuts are declared here.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Play requires every artifact in one listing to use a unique versionCode. Keep the phone
// base in sync with :app's versionCode/versionName when releasing.
val phoneVersionCode = 1
val phoneVersionName = "0.1.0"

android {
    // Same namespace as :app so shared code resolves club.cred.brink.R unchanged.
    namespace = "club.cred.brink"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        // Automotive OS builds ship in the phone app's Play listing on the Automotive OS track.
        applicationId = "club.cred.brink"
        // Automotive OS media apps need API 28+ (Android 9 is the first Automotive OS release).
        minSdk = 28
        targetSdk = 36
        versionCode = 10_000_000 + phoneVersionCode
        versionName = "$phoneVersionName-automotive"
        // Shared phone code reads BuildConfig.GOOGLE_WEB_CLIENT_ID (Drive sign-in). Mirrors :app.
        val googleWebClientId = providers.gradleProperty("brink.googleWebClientId")
            .orElse(providers.environmentVariable("BRINK_GOOGLE_WEB_CLIENT_ID")).orElse("").get().trim()
        require(googleWebClientId.isEmpty() || googleWebClientId.matches(Regex("[0-9]+-[a-z0-9]+\\.apps\\.googleusercontent\\.com"))) {
            "brink.googleWebClientId must be a Web OAuth client ID ending in .apps.googleusercontent.com"
        }
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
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
            // Same R8 release configuration and keep rules as :app (low-end TVs/head units benefit too).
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

    buildFeatures { compose = true; buildConfig = true }

    lint {
        // Shared phone sources are linted by :app. Here, focus on car manifest/quality checks.
        checkDependencies = false
        lintConfig = file("lint.xml")
    }
}

dependencies {
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    // Keep in step with :app's dependencies: the shared sources compile against all of them.
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.2.1")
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
    implementation("dev.chrisbanes.haze:haze-blur:2.1.0")
    implementation(libs.androidx.compose.icons)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.media3.exoplayer)
    implementation("androidx.media3:media3-database:1.11.1")
    implementation(libs.androidx.media3.session)
    // Cast stays inert here (no OPTIONS_PROVIDER meta-data): BrinkCast falls back to the local player.
    implementation("androidx.media3:media3-cast:1.11.1")
    implementation("androidx.appcompat:appcompat:1.7.1")
    // Shared phone sources include the Wear OS bridge (BrinkWearRemote.kt); not registered in this manifest.
    implementation(project(":wear:protocol"))
    implementation(libs.play.services.wearable)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
}

// The car build compiles the same MPL-covered adaptations as the phone, so it must ship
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
    outputDirectory.set(layout.buildDirectory.dir("generated/pocketcasts-ui-assets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(bundlePocketCastsUiSources, BundlePocketCastsUiSources::outputDirectory)
}
