pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositories {
        google(); mavenCentral()
        maven { setUrl("https://dl.frostwire.com/maven"); content { includeGroup("com.frostwire") } }
    }
}
rootProject.name = "MiTorrent"
include(":app")
