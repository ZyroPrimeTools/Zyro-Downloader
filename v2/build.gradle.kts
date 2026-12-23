// Zyro Downloader v2 — pure-JVM core module (Phase 1–4 logic, fully testable).
// The Android app module (Compose UI, foreground service, Room DB wiring)
// builds on top of this core; see README.md in this folder.
plugins {
    kotlin("jvm") version "2.0.20"
    application
}

group = "com.zyro.downloader"
version = "2.0.0-SNAPSHOT"

application {
    mainClass.set("com.zyro.downloader.v2.MainKt")
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

kotlin {
    jvmToolchain(21)
}
