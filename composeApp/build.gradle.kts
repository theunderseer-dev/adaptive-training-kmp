import co.touchlab.skie.configuration.SuspendInterop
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
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.skie)
}

@CacheableTask
abstract class SyncComposeCatalogTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceCatalogFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputResourcesDir: DirectoryProperty

    @TaskAction
    fun copyCatalog() {
        val targetFilesDir = outputResourcesDir.get().asFile.resolve("files")
        targetFilesDir.mkdirs()
        sourceCatalogFile.get().asFile.copyTo(
            target = targetFilesDir.resolve("exercise_catalog.json"),
            overwrite = true,
        )
    }
}

val syncComposeCatalog by tasks.registering(SyncComposeCatalogTask::class) {
    sourceCatalogFile.set(rootProject.layout.projectDirectory.file("data/exercise_catalog.json"))
    outputResourcesDir.set(layout.buildDirectory.dir("generated/composeCatalogResources"))
}

kotlin {
    android {
        namespace = "com.adaptivetraining.composeapp"
        compileSdk =
            libs.versions.android.compileSdk
                .get()
                .toInt()
        minSdk =
            libs.versions.android.minSdk
                .get()
                .toInt()
        androidResources {
            enable = true
        }
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
        }
    }

    listOf(
        iosArm64(),
        iosSimulatorArm64(),
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "ComposeApp"
            isStatic = true
            binaryOption("bundleId", "com.adaptivetraining.composeapp")
            export(projects.shared)
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.shared)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.components.resources)
            implementation(libs.androidx.lifecycle.viewmodel.compose)
            implementation(libs.androidx.lifecycle.runtime.compose)
            implementation(libs.koin.compose)
            implementation(libs.koin.compose.viewmodel)
        }
    }
}

compose.resources {
    publicResClass = false
    packageOfResClass = "com.adaptivetraining.composeapp.resources"
    customDirectory(
        sourceSetName = "commonMain",
        directoryProvider = syncComposeCatalog.flatMap { it.outputResourcesDir },
    )
}

skie {
    features {
        // LocalAssessmentEngine is implemented in Swift (SwiftLocalAssessmentEngine) and invoked from Kotlin.
        // Disabling SKIE's extension wrapper on this protocol preserves Clang's native `assess(...) async throws`
        // protocol witness in Swift 6 without exposing `__assess` double-underscore stubs.
        group("com.adaptivetraining.domain.ai.LocalAssessmentEngine") {
            SuspendInterop.Enabled(false)
        }
    }
}
