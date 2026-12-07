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
        maven("https://www.jitpack.io")
    }
}
rootProject.name = "AntiPainClone"
include(":app", ":Bcore", ":black-reflection", ":compiler")
project(":Bcore").projectDir = file("vendor/MaxCloner/Bcore")
project(":black-reflection").projectDir = file("vendor/MaxCloner/black-reflection")
project(":compiler").projectDir = file("vendor/MaxCloner/compiler")
