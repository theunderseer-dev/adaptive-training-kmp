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
    systemProperty(
        "runPromptEvals",
        providers.gradleProperty("runPromptEvals").orElse("false").get(),
    )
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
