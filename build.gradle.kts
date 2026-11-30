import dev.detekt.gradle.Detekt
import dev.detekt.gradle.extensions.DetektExtension
import org.jlleitschuh.gradle.ktlint.KtlintExtension

plugins {
    alias(libs.plugins.androidApplication) apply false
    alias(libs.plugins.androidKmpLibrary) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.kotlinJvm) apply false
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.kotlinSerialization) apply false
    alias(libs.plugins.skie) apply false
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt) apply false
}

val ktlintCliVersion =
    libs.versions.ktlint.cli
        .get()

allprojects {
    apply(plugin = "org.jlleitschuh.gradle.ktlint")

    configure<KtlintExtension> {
        version.set(ktlintCliVersion)
        android.set(false)
        outputToConsole.set(true)
        filter {
            exclude { element ->
                val fullPath = element.file.invariantSeparatorsPath
                fullPath.contains("/build/") ||
                    fullPath.contains("/generated/") ||
                    element.path.contains("generated")
            }
        }
    }
}

subprojects {
    apply(plugin = "dev.detekt")

    configure<DetektExtension> {
        buildUponDefaultConfig.set(true)
        allRules.set(false)
        parallel.set(true)
        config.setFrom(rootProject.files("config/detekt/detekt.yml"))
        basePath.set(rootProject.layout.projectDirectory)
    }

    tasks.withType<Detekt>().configureEach {
        jvmTarget.set("21")
        exclude { element ->
            val path = element.file.invariantSeparatorsPath
            path.contains("/build/") || path.contains("/generated/")
        }
    }

    tasks.matching { it.name == "detekt" }.configureEach {
        dependsOn(tasks.withType<Detekt>().matching { it.name != "detekt" })
    }
}
