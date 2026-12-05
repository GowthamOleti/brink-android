pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google\\.android.*")
                includeGroupByRegex("com\\.google\\.firebase.*")
                includeGroupByRegex("com\\.google\\.testing\\.platform.*")
                includeGroupByRegex("com\\.google\\.gms.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com\\.google\\.android.*")
                includeGroupByRegex("com\\.google\\.mlkit.*")
                // Jetpack XR SceneCore's renderer (com.google.ar:impress).
                includeGroupByRegex("com\\.google\\.ar.*")
                includeGroupByRegex("com\\.google\\.firebase.*")
                includeGroupByRegex("com\\.google\\.testing\\.platform.*")
                includeGroupByRegex("com\\.google\\.gms.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "Brink"
include(":app")
// Wear OS client and the pure-Kotlin wire protocol it shares with the phone bridge.
include(":wear", ":wear:protocol")
include(":automotive")
include(":tv")
// Android XR: the phone UI in a spatial panel with Material XR orbiters.
include(":xr")
