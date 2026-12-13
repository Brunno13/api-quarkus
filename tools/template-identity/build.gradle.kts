import org.gradle.api.artifacts.dsl.LockMode

plugins {
    kotlin("jvm") version "2.4.10"
    id("com.diffplug.spotless") version "8.10.4"
    id("dev.detekt") version "2.0.0-alpha.6"
}

repositories {
    mavenCentral()
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation("com.fasterxml.jackson.core:jackson-core:2.21.7")
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
}

// Keep the independent build's runtime and test inventory reproducible.
dependencyLocking {
    lockMode.set(LockMode.STRICT)
}

configurations.configureEach {
    if (name == "runtimeClasspath" || name == "testRuntimeClasspath") {
        resolutionStrategy.activateDependencyLocking()
    }
}

spotless {
    kotlin {
        target("src/main/kotlin/**/*.kt", "src/test/kotlin/**/*.kt")
        ktlint("1.8.0")
    }
}

tasks.test {
    useJUnitPlatform()
}

fun JavaExec.identityTool() {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("template.identity.IdentityCliKt")
    workingDir(layout.projectDirectory.dir("../.."))
}

val validateIdentity = tasks.register<JavaExec>("validateIdentity") {
    group = "verification"
    description = "Validate the public template identity manifest."
    identityTool()
    args("--validate")
}

tasks.register<JavaExec>("run") {
    group = "application"
    description = "Check, preview or apply a public project identity."
    identityTool()
}

val checkIdentity = tasks.register<JavaExec>("checkIdentity") {
    group = "verification"
    description = "Verify that managed project files match the identity manifest."
    identityTool()
    args("--check")
}

tasks.check {
    dependsOn(validateIdentity, checkIdentity)
}
