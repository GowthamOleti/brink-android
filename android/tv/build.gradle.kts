import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty

// Android TV build. It compiles the phone app's sources, resources and assets verbatim, so
// the TV runs the same BrinkPlaybackService MediaLibraryService, persistence, downloads and
// BrinkViewModel as the phone. Only this module's manifest decides which components exist on
// the TV: a leanback launcher activity with Compose for TV screens, no phone UI or widgets.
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
    // Same namespace as :app so shared code resolves club.cred.brink.R unchanged.
    namespace = "club.cred.brink"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    buildToolsVersion = "36.0.0"

    // Keep every language available to the shared offline locale picker.
    bundle { language { enableSplit = false } }
    defaultConfig {
        // TV builds ship in the phone app's Play listing on the Android TV track.
        // Play Console already owns com.brinkpod.app. Keep the existing dev install separate.
        val playPackage = providers.gradleProperty("brink.playPackage").orNull == "true" ||
            providers.gradleProperty("brink.requireReleaseSigning").orNull == "true"
        applicationId = if (playPackage) "com.brinkpod.app" else "club.cred.brink"
        resValue("string", "brink_android_application_id", checkNotNull(applicationId))
        minSdk = 26
        targetSdk = 37
        versionCode = 20_000_000 + providers.gradleProperty("brink.phoneVersionCode").get().toInt()
        versionName = providers.gradleProperty("brink.phoneVersionName").get() + "-tv"
        // Same Web client and Worker as the phone: Credential Manager offers Sign in with Google on TV,
        // so the TV library syncs through the same Drive backups and live sync head.
        val googleSyncClient = providers.gradleProperty("brinkGoogleSyncClientId")
            .orElse(providers.environmentVariable("BRINK_GOOGLE_SYNC_CLIENT_ID")).orElse("").get().trim()
        require(googleSyncClient.isEmpty() || googleSyncClient.matches(Regex("[A-Za-z0-9-]+\\.apps\\.googleusercontent\\.com"))) {
            "Invalid Brink Google sync OAuth Web client ID"
        }
        buildConfigField("String", "GOOGLE_SYNC_CLIENT_ID", "\"$googleSyncClient\"")
        buildConfigField("boolean", "APPLE_SIGN_IN_ENABLED", "false")
        buildConfigField("boolean", "LIBRARY_CLOUD_AUTOMATION_ENABLED", "true")
        // The optional Play beta deadline applies only to the phone artifact.
        buildConfigField("long", "CLOSED_BETA_UNTIL_MS", "0L")

    }

    sourceSets {
        getByName("main") {
            java.srcDir("../app/src/main/java")
            java.srcDir("../app/src/nonPhone/java")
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

    buildFeatures { compose = true; buildConfig = true; resValues = true }
    // Let Android map Google Sans Flex from the APK during first draw.
    androidResources { noCompress += "ttf" }

    lint {
        // Shared phone sources are linted by :app. Here, focus on TV manifest/quality checks.
        checkDependencies = false
        lintConfig = file("lint.xml")
        // Localization completeness is tracked separately by android/localization/check.py.
        warning += "MissingTranslation"
    }
}

dependencies {
    implementation(libs.firebase.messaging)
    implementation(libs.google.auth)
    implementation(libs.credentials)
    implementation(libs.credentials.play)
    implementation(libs.google.identity)
    implementation(libs.mlkit.text)
    implementation(libs.mlkit.speech)
    implementation(libs.mlkit.prompt)
    implementation(libs.coroutines.play)
    // Keep in step with :app's dependencies: the shared sources compile against all of them.
    implementation(libs.work.runtime)
    implementation(libs.zxing.core)
    implementation(libs.play.review)
    implementation(libs.engage.core)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.window)
    implementation(libs.haze.blur)
    implementation(libs.androidx.compose.icons)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.database)
    implementation(libs.androidx.media3.session)
    // Cast stays inert here (no OPTIONS_PROVIDER meta-data): BrinkCast falls back to the local player.
    implementation(libs.androidx.media3.cast)
    implementation(libs.appcompat)
    // Shared phone sources include the Wear OS bridge (BrinkWearRemote.kt); not registered in this manifest.
    implementation(project(":wear:protocol"))
    implementation(libs.play.services.wearable)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    // Compose for TV: focus-aware Surface/Card/Button and TV Material theme for D-pad screens.
    implementation(libs.androidx.tv.material)
    // Watch Next: in-progress episodes on the Android TV / Google TV home screen.
    implementation(libs.androidx.tvprovider)
    testImplementation(libs.junit)
}

// The TV build compiles the same MPL-covered adaptations as the phone, so it must ship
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
