pluginManagement {
    repositories {
        maven("https://mirrors.cloud.tencent.com/nexus/repository/gradle-plugins/")
        maven("https://mirrors.tuna.tsinghua.edu.cn/maven/gradle-plugins/")
        maven ("https://mirrors.cloud.tencent.com/nexus/repository/maven-public/")

        maven {
            url = uri("https://mirrors.tuna.tsinghua.edu.cn/maven/gradle-plugins/")
        }
        maven {
            url = uri("https://mirrors.tuna.tsinghua.edu.cn/maven/google/")
        }
        maven {
            url = uri("https://mirrors.tuna.tsinghua.edu.cn/maven/central/")
        }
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

rootProject.name = "movsubhelper"
include(":app")
 