plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    // Applied by :app only when app/google-services.json is present (new-episode push).
    id("com.google.gms.google-services") version "4.6.0" apply false
}
