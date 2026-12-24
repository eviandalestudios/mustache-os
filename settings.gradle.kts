pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "SpotKiosk"
include(":app")      // Mustache OS, on the player
include(":parent")   // Mustache OS Parent Controls, on the grown-up's phone
include(":link")     // shared by both

// A stand-in music app, only for tools/parent-test.py
if (providers.gradleProperty("testMusic").isPresent) {
    include(":test-music")
    project(":test-music").projectDir = file("tools/test-music")
}
