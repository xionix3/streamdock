import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Gemeinsamer Code für Android und Desktop (Windows/Linux): Anbieter, Sync, Speicher, App-Logik.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(project(":core"))
    api("com.squareup.okhttp3:okhttp:4.12.0")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    // Streaming-JSON (gleiche API wie android.util.JsonReader)
    api("com.google.code.gson:gson:2.11.0")
    // QR-Codes für „Mit Handy anmelden“ (nur das Erzeugen, ohne Kamera)
    api("com.google.zxing:core:3.5.3")
    // org.json: auf Android Teil des Systems, am Desktop kommt dieselbe Implementierung als Bibliothek dazu
    compileOnly("com.vaadin.external.google:android-json:0.0.20131108.vaadin1")
}
