import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKmpLibrary)
    alias(libs.plugins.kotlinSerialization)
}

@CacheableTask
abstract class GenerateBundledCatalogTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val catalogJsonFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val rawJson = catalogJsonFile.get().asFile.readText(Charsets.UTF_8)
        val escaped =
            rawJson
                .replace("\\", "\\\\")
                .replace("$", "\\$")
                .replace("\"", "\\\"")
                .replace("\r\n", "\n")
                .replace("\n", "\\n")

        val pkgDir = outputDir.get().asFile.resolve("com/adaptivetraining/data/catalog")
        pkgDir.mkdirs()
        pkgDir.resolve("BundledCatalogResource.kt").writeText(
            buildString {
                appendLine("package com.adaptivetraining.data.catalog")
                appendLine()
                appendLine("internal object BundledCatalogResource {")
                appendLine("    const val EXERCISE_CATALOG_JSON: String = \"$escaped\"")
                appendLine("}")
            },
            Charsets.UTF_8,
        )
    }
}

val generateBundledCatalog by tasks.registering(GenerateBundledCatalogTask::class) {
    catalogJsonFile.set(rootProject.layout.projectDirectory.file("data/exercise_catalog.json"))
    outputDir.set(layout.buildDirectory.dir("generated/catalog/commonMain/kotlin"))
}

kotlin {
    android {
        namespace = "com.adaptivetraining.shared"
        compileSdk =
            libs.versions.android.compileSdk
                .get()
                .toInt()
        minSdk =
            libs.versions.android.minSdk
                .get()
                .toInt()
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain {
            kotlin.srcDir(generateBundledCatalog)
            dependencies {
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.datetime)
                implementation(libs.androidx.lifecycle.viewmodel)
                implementation(libs.koin.core)
                implementation(libs.koin.core.viewmodel)
                implementation(libs.multiplatform.settings)
                implementation(libs.ktor.client.core)
                implementation(libs.ktor.client.content.negotiation)
                implementation(libs.ktor.serialization.kotlinx.json)
            }
        }

        androidMain.dependencies {
            implementation(libs.koin.android)
            implementation(libs.ktor.client.cio)
        }

        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }

        jvmMain.dependencies {
            implementation(libs.ktor.client.cio)
        }

        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.turbine)
            implementation(libs.multiplatform.settings.test)
            implementation(libs.koin.test)
            implementation(libs.ktor.client.mock)
        }
    }
}
