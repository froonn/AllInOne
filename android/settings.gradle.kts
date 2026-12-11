pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "AllInOne"

include(":app")
include(":core:model")
include(":core:common")
include(":core:bridge-api")
include(":core:data")
include(":core:ui")
include(":feature:metro")
include(":feature:bridge")
include(":feature:clipboard")
include(":feature:share")
include(":feature:notifications")
include(":feature:remote")
include(":feature:status")
