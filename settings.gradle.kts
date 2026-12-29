pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven {
            url = uri(System.getenv("TVUI_MAVEN_REPO") ?: rootDir.resolve(".framework/maven"))
            content { includeGroup("dev.hermes.tvui") }
        }
        google()
        mavenCentral()
    }
}
rootProject.name = "lumen-live"
include(":app")
