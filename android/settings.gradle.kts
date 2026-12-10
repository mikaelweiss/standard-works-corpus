pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "StandardWorksCorpus"

include(":openchat-models")
include(":openchat-transports")
include(":openchat-core")
include(":openchat-ui")
include(":openchat-charts")
include(":openchat-maps")
include(":openchat-artifacts")
include(":openchat-mcp")
include(":openchat-voice")
include(":app")
