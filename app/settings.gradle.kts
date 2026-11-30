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

rootProject.name = "binocucom"
include(":app")

// This project lives on Google Drive, so build output must go to a local folder.
// Windows: %LOCALAPPDATA%\BinocucomBuild   Linux: ~/BinocucomBuild
// The project cache dir (.gradle) is redirected by the gradlew scripts.
val localBuildRoot = System.getenv("LOCALAPPDATA")
    ?.let { File(it, "BinocucomBuild") }
    ?: File(System.getProperty("user.home"), "BinocucomBuild")

gradle.beforeProject {
    val name = if (path == ":") "root" else path.removePrefix(":").replace(':', '/')
    layout.buildDirectory.set(File(localBuildRoot, "build/$name"))
    extensions.extraProperties.set(
        "kotlin.project.persistent.dir",
        File(localBuildRoot, "kotlin").absolutePath,
    )
}
