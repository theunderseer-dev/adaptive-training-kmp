import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.kotlinSerialization)
    application
}

application {
    mainClass.set("com.adaptivetraining.server.ApplicationKt")
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

tasks.processResources {
    from(rootProject.layout.projectDirectory.file("data/exercise_catalog.json"))
}

tasks.test {
    val runPromptEvals = providers.gradleProperty("runPromptEvals").orElse("false").get()
    val evalsEnabled = runPromptEvals.equals("true", ignoreCase = true)
    systemProperty("runPromptEvals", runPromptEvals)
    outputs.upToDateWhen { !evalsEnabled }

    if (evalsEnabled) {
        testLogging {
            showStandardStreams = true
        }
        val dotEnvFile =
            rootProject.layout.projectDirectory
                .file(".env")
                .asFile
        if (System.getenv("GEMINI_API_KEY").isNullOrBlank() && dotEnvFile.isFile) {
            dotEnvFile
                .readLines()
                .map(String::trim)
                .filter { it.isNotEmpty() && !it.startsWith("#") && '=' in it }
                .forEach { line ->
                    val key =
                        line
                            .substringBefore('=')
                            .trim()
                            .removePrefix("export")
                            .trim()
                    val value =
                        line
                            .substringAfter('=')
                            .trim()
                            .removeSurrounding("\"")
                            .removeSurrounding("'")
                    if ((key == "GEMINI_API_KEY" || key == "GEMINI_MODEL") && value.isNotEmpty()) {
                        environment(key, value)
                    }
                }
        }
    }
}

dependencies {
    implementation(projects.shared) {
        exclude(group = "androidx.lifecycle")
        exclude(group = "androidx.savedstate")
        exclude(group = "io.insert-koin", module = "koin-core-viewmodel")
        exclude(group = "io.insert-koin", module = "koin-core-viewmodel-jvm")
        exclude(group = "org.jetbrains.androidx.lifecycle")
        exclude(group = "org.jetbrains.androidx.savedstate")
    }
    implementation(libs.koog.agents)
    implementation(libs.koog.google.client)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.sse)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.logback.classic)

    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.content.negotiation)
}
