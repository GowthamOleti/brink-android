import java.time.Instant
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// New-episode push. google-services.json comes from the Firebase console and must list the package
// being built (club.cred.brink, and com.brinkpod.app for Play). Without the file the app still
// builds and runs: it has no Firebase app, so it registers nowhere and keeps the hourly on-device check.
val brinkFirebaseConfigured = file("google-services.json").exists()
if (brinkFirebaseConfigured) apply(plugin = "com.google.gms.google-services")

android {
    sourceSets.getByName("main").java.srcDir("../app/src/wake/java")
    namespace = "club.cred.brink"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    buildToolsVersion = "36.0.0"

    defaultConfig {
        // Play Console already owns com.brinkpod.app. Keep the existing dev install separate.
        val playPackage = providers.gradleProperty("brink.playPackage").orNull == "true" ||
            providers.gradleProperty("brink.requireReleaseSigning").orNull == "true"
        applicationId = if (playPackage) "com.brinkpod.app" else "club.cred.brink"
        resValue("string", "brink_android_application_id", checkNotNull(applicationId))
        minSdk = 26
        targetSdk = 37
        versionCode = providers.gradleProperty("brink.phoneVersionCode").get().toInt()
        versionName = providers.gradleProperty("brink.phoneVersionName").get()
        val castReceiver = providers.gradleProperty("brinkCastReceiverId").orElse("").get().trim()
        require(castReceiver.isEmpty() || castReceiver.matches(Regex("[0-9A-Fa-f]{8}"))) { "Invalid Brink Cast receiver ID" }
        manifestPlaceholders["brinkCastReceiverId"] = "receiver:$castReceiver"
        manifestPlaceholders["brinkPlatformProfiling"] = "false"
        val googleSyncClient = providers.gradleProperty("brinkGoogleSyncClientId")
            .orElse(providers.environmentVariable("BRINK_GOOGLE_SYNC_CLIENT_ID")).orElse("").get().trim()
        require(googleSyncClient.isEmpty() || googleSyncClient.matches(Regex("[A-Za-z0-9-]+\\.apps\\.googleusercontent\\.com"))) {
            "Invalid Brink Google sync OAuth Web client ID"
        }
        if (providers.gradleProperty("brink.requireReleaseSigning").orNull == "true" ||
            providers.gradleProperty("brink.requireProductionAuth").orNull == "true") {
            require(googleSyncClient.isNotEmpty()) {
                "Production sign-in requires the Google Web OAuth client ID. Set brinkGoogleSyncClientId or BRINK_GOOGLE_SYNC_CLIENT_ID."
            }
        }
        buildConfigField("String", "GOOGLE_SYNC_CLIENT_ID", "\"$googleSyncClient\"")
        buildConfigField("boolean", "APPLE_SIGN_IN_ENABLED",
            (providers.gradleProperty("brink.appleSignIn").orNull == "true").toString())
        buildConfigField("boolean", "LIBRARY_CLOUD_AUTOMATION_ENABLED",
            // Live sync, scheduled Drive backups and restore on sign-in are on by default; -Pbrink.libraryCloudAutomation=false
            // builds a phone app with manual Drive backup only.
            (providers.gradleProperty("brink.libraryCloudAutomation").orNull != "false").toString())
        val closedBetaUntil = providers.gradleProperty("brink.closedBetaUntil").orNull?.let {
            Instant.parse(it).toEpochMilli().also { deadline ->
                require(playPackage && deadline > System.currentTimeMillis()) {
                    "The Play closed beta needs a future expiry instant."
                }
            }
        } ?: 0L
        require(closedBetaUntil == 0L || providers.gradleProperty("brink.requireRevenueCat").orNull != "true") {
            "A free closed beta must not include RevenueCat checkout configuration."
        }
        require(closedBetaUntil == 0L || providers.gradleProperty("brink.previewPlusLocks").orNull != "true") {
            "A free closed beta cannot enable preview locks."
        }
        buildConfigField("long", "CLOSED_BETA_UNTIL_MS", "${closedBetaUntil}L")
        val playBillingKey = if (closedBetaUntil != 0L) "" else providers.gradleProperty("brinkPlayBillingPublicKey")
            .orElse(providers.environmentVariable("BRINK_PLAY_BILLING_PUBLIC_KEY")).orElse("").get().trim()
        if (playPackage && playBillingKey.isNotEmpty()) {
            require(runCatching {
                KeyFactory.getInstance("RSA").generatePublic(
                    X509EncodedKeySpec(Base64.getDecoder().decode(playBillingKey)),
                )
            }.isSuccess) { "Use the Base64 RSA licensing public key from Brink’s Play Console monetization setup." }
        }
        buildConfigField("String", "PLAY_BILLING_PUBLIC_KEY", "\"${playBillingKey.takeIf { playPackage }.orEmpty()}\"")
        val revenueCatKey = if (closedBetaUntil != 0L) "" else providers.gradleProperty("brinkRevenueCatGooglePublicKey")
            .orElse(providers.environmentVariable("BRINK_REVENUECAT_GOOGLE_PUBLIC_SDK_KEY")).orElse("").get().trim()
        if (providers.gradleProperty("brink.requireRevenueCat").orNull == "true") {
            require(playPackage && revenueCatKey.isNotEmpty()) {
                "A RevenueCat release requires the Play package and its Google Play public SDK key."
            }
        }
        if (playPackage && revenueCatKey.isNotEmpty()) {
            require(revenueCatKey.matches(Regex("goog_[A-Za-z0-9]+"))) { "Use Brink's Google Play public SDK key from RevenueCat." }
            require(playBillingKey.isNotEmpty()) { "RevenueCat reporting needs Brink's Play Billing licensing public key." }
        }
        buildConfigField("String", "REVENUECAT_GOOGLE_PUBLIC_SDK_KEY", "\"${revenueCatKey.takeIf { playPackage }.orEmpty()}\"")
        // Lock Brink+ features in a build without Brink's Play Billing key, to check the locks and paywall entry points.
        buildConfigField("boolean", "PLUS_PREVIEW_LOCKS",
            (providers.gradleProperty("brink.previewPlusLocks").orNull == "true").toString())
    }

    buildTypes {
        debug {
            manifestPlaceholders["brinkPlatformProfiling"] =
                (providers.gradleProperty("brinkPlatformProfiling").orNull == "true").toString()
        }
        release {
            // R8: Compose/Material3/Media3 rely on it for release speed and size on low-end phones.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
        }
        // Everyday on-device build: debug code and signing, but not debuggable, so ART can compile it
        // ahead of time from the baseline profile (it refuses to for debuggable apps). Pixel 7,
        // 2026-12-05: 180 ms cold start and under 1% janky Inbox frames, against ~1 s and 12–35% for
        // debug. It installs over debug and keeps the library. Use debug for the debugger or run-as.
        create("dev") {
            initWith(getByName("debug"))
            matchingFallbacks += listOf("debug")
            isDebuggable = false
            isProfileable = true
        }
        // Debug builds are debuggable, unoptimised and run uncompiled from the APK, so Compose
        // scrolling there is several times slower than a shipped build. Judge smoothness on this
        // instead: release code (R8), not debuggable, profileable from the shell, debug-signed so it
        // installs over a debug build and keeps the library.
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            isDebuggable = false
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
    lint {
        // Localization completeness is tracked separately by android/localization/check.py.
        warning += "MissingTranslation"
    }
    // The in-app picker switches languages immediately, including on Android 12 and offline.
    bundle { language { enableSplit = false } }
    // KSP emits the AppFunctions index as a Java resource. Play needs it in the bundle's assets.
    packaging.resources.excludes += "assets/brink_app_functions.xml"
    // The 3.9 MB variable Google Sans Flex font was deflated in the APK, so the first text draw
    // inflated all of it into native memory on the main thread. Stored, the font is memory-mapped
    // straight from the APK (clean, shared pages). Play still compresses the download.
    androidResources { noCompress += "ttf" }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED", "--add-opens=java.base/java.util=ALL-UNNAMED",
                "--add-opens=java.base/java.io=ALL-UNNAMED", "--add-opens=java.base/java.net=ALL-UNNAMED",
                "--add-opens=java.base/java.security=ALL-UNNAMED", "--add-opens=java.base/java.text=ALL-UNNAMED",
                "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED", "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                "--add-opens=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED")
        }
    }

}

dependencies {
    implementation(libs.androidx.appfunctions)
    ksp(libs.androidx.appfunctions.compiler)
    implementation(libs.google.auth)
    implementation(libs.credentials)
    implementation(libs.credentials.play)
    implementation(libs.google.identity)
    implementation(libs.coroutines.play)
    implementation(libs.mlkit.text)
    // On-device episode transcription with Gemini Nano (AICore); offered only where checkStatus allows it.
    implementation(libs.mlkit.speech)
    implementation(libs.mlkit.prompt)
    implementation(libs.work.runtime)
    // New-episode push from the Brink notifications worker. Messaging only: no Analytics.
    implementation(libs.firebase.messaging)
    // QR codes for share links (encoder only; Apache 2.0, notice in assets/licenses/zxing).
    implementation(libs.zxing.core)
    // Google Play in-app review prompt (Play decides whether it appears) and Engage "Continue listening".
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
    // Google Cast supports a registered Brink Web Receiver and Google's standard receiver.
    implementation(libs.androidx.media3.cast)
    // Already pulled in by mediarouter; declared for the Cast picker's AppCompat dialog theme.
    implementation(libs.appcompat)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(project(":wear:protocol"))
    implementation(libs.play.services.wearable)
    implementation(libs.play.billing.ktx)
    implementation(libs.revenuecat.purchases)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.json)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.kxml)
    testImplementation(libs.xmlpull)
}

// Bundle every MPL-covered adaptation's exact compiled input; new files cannot silently
// disappear from source delivery or leave stale manually copied snapshots in an APK.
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
    sourceFiles.from(fileTree("src/main/java/club/cred/brink/thirdparty") { include("*.kt") })
    sourceFiles.from(fileTree("src/main/res") { include("values*/brink_pc_*.xml") })
    outputDirectory.set(layout.buildDirectory.dir("generated/pocketcasts-ui-assets"))
}

abstract class PackageBrinkAppFunctions : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val indexFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun packageIndex() {
        val index = indexFile.get().asFile
        index.copyTo(outputDirectory.file(index.name).get().asFile, overwrite = true)
    }
}

androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(bundlePocketCastsUiSources, BundlePocketCastsUiSources::outputDirectory)
    val variantName = variant.name.replaceFirstChar(Char::uppercaseChar)
    val packageAppFunctions = tasks.register<PackageBrinkAppFunctions>("package${variantName}AppFunctions") {
        dependsOn("ksp${variantName}Kotlin")
        indexFile.set(layout.buildDirectory.file("generated/ksp/${variant.name}/resources/assets/brink_app_functions.xml"))
        outputDirectory.set(layout.buildDirectory.dir("generated/app-function-assets/${variant.name}"))
    }
    variant.sources.assets?.addGeneratedSourceDirectory(packageAppFunctions, PackageBrinkAppFunctions::outputDirectory)
}

// All distribution targets use the same externally supplied upload identity.
apply(from = rootProject.file("gradle/brink-release-signing.gradle"))
