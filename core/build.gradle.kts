import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Kernlogik für alle Plattformen: JVM (Android, Desktop) und iOS (iPhone/iPad).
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
        jvmTest.dependencies {
            implementation("junit:junit:4.13.2")
        }
    }
}

tasks.named<Test>("jvmTest") {
    systemProperty("spec.dir", rootProject.file("spec").absolutePath)
    testLogging { events("failed"); showStandardStreams = true }
}
