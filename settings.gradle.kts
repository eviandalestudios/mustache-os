pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "SpotKiosk"
include(":app")      // Mustache OS, on the player
include(":parent")   // Mustache Parent, on the grown-up's phone
include(":link")     // shared by both
