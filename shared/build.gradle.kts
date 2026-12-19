import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Gemeinsamer Code für Android, Desktop (Windows/Linux/macOS) und iOS: Anbieter, Sync, Speicher, App-Logik.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

kotlin {
    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    iosArm64()
    iosSimulatorArm64()

    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":core"))
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
            api("com.squareup.okio:okio:3.9.1")
        }
        jvmMain.dependencies {
            api("com.squareup.okhttp3:okhttp:4.12.0")
            // QR-Codes für „Mit Handy anmelden“ (nur das Erzeugen, ohne Kamera)
            api("com.google.zxing:core:3.5.3")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

tasks.named<Test>("jvmTest") {
    testLogging { events("failed"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
