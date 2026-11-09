import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure Kotlin so the phone bridge and the watch decode exactly the same bounded wire format,
// and both sides can test it without Android or Play services.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
