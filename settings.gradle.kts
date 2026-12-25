pluginManagement {
    repositories {
        // Keep SKIE metadata and artifacts on the same upstream repository.
        // A mirror selected for metadata does not fall back for missing JAR/KLIB files.
        exclusiveContent {
            forRepository {
                maven {
                    name = "skieMavenCentral"
                    url = uri("https://repo.maven.apache.org/maven2")
                }
            }
            filter { includeGroup("co.touchlab.skie") }
        }
        // Plugin markers (including KSP) and their implementation dependencies.
        // Prefer mainland mirrors for other modules; upstreams cover absent modules.
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/central")
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        google()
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
        // Also cover SKIE's compiler plugin and target-specific runtime dependencies.
        exclusiveContent {
            forRepository {
                maven {
                    name = "skieMavenCentral"
                    url = uri("https://repo.maven.apache.org/maven2")
                }
            }
            filter { includeGroup("co.touchlab.skie") }
        }
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/central")
        google()
        mavenCentral()
    }
}

rootProject.name = "mobile-client"
include(":shared")
include(":androidApp")

include(":android-sdk")
project(":android-sdk").projectDir = file("platform-sdk/android-sdk")

include(":tailcat-native")
project(":tailcat-native").projectDir = file("platform-sdk/android-tailcat")
