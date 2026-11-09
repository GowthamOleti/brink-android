import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.ConfigurableFileCollection

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "club.cred.brink"
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "club.cred.brink"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // Sign in with Google needs the project's *Web* OAuth client ID as the token audience.
        // There is no Brink backend: the ID token never leaves the phone. Supply the ID via
        // ~/.gradle/gradle.properties (brink.googleWebClientId=...) or BRINK_GOOGLE_WEB_CLIENT_ID.
        val googleWebClientId = providers.gradleProperty("brink.googleWebClientId")
            .orElse(providers.environmentVariable("BRINK_GOOGLE_WEB_CLIENT_ID")).orElse("").get().trim()
        require(googleWebClientId.isEmpty() || googleWebClientId.matches(Regex("[0-9]+-[a-z0-9]+\\.apps\\.googleusercontent\\.com"))) {
            "brink.googleWebClientId must be a Web OAuth client ID ending in .apps.googleusercontent.com"
        }
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
    }

    buildTypes {
        release {
            // R8: Compose/Material3/Media3 rely on it for release speed and size on low-end phones.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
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
    implementation("com.google.android.gms:play-services-auth:22.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    // Sign in with Google through Credential Manager; identity only, Drive access stays a separate grant.
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.2.1")
    implementation("androidx.work:work-runtime-ktx:2.11.1")
    // QR codes for share links (encoder only; Apache 2.0, notice in assets/licenses/zxing).
    implementation("com.google.zxing:core:3.5.3")
    // Google Play in-app review prompt (Play decides whether it appears) and Engage "Continue listening".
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
    // Google Cast to the Default Media Receiver (no Brink receiver app or backend).
    implementation("androidx.media3:media3-cast:1.11.1")
    // Already pulled in by mediarouter; declared for the Cast picker's AppCompat dialog theme.
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(project(":wear:protocol"))
    implementation(libs.play.services.wearable)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("org.json:json:20240303")
    testImplementation("net.sf.kxml:kxml2:2.3.0")
    testImplementation("xmlpull:xmlpull:1.1.3.1")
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
    outputDirectory.set(layout.buildDirectory.dir("generated/pocketcasts-ui-assets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(bundlePocketCastsUiSources, BundlePocketCastsUiSources::outputDirectory)
}
