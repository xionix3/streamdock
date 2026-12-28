import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release-Schlüssel kommt aus Umgebungsvariablen (in der CI aus GitHub-Secrets), nie aus dem Repository.
// Ohne Schlüssel wird mit dem Debug-Schlüssel signiert (nur zum Testen, nicht veröffentlichen).
val keystoreFile: String? = System.getenv("ANDROID_KEYSTORE_FILE")?.takeIf { it.isNotBlank() && file(it).exists() }

android {
    namespace = "at.streamdock.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "at.streamdock.app"
        minSdk = 21
        targetSdk = 36   // Google Play verlangt seit 31. 8. 2026 Android 16 (API 36)
        // Version 1.1.<Build> – Build kommt aus der CI (STREAMDOCK_BUILD), immer dreistellig und steigend
        val build = System.getenv("STREAMDOCK_BUILD")?.toIntOrNull() ?: 1
        versionCode = build
        versionName = System.getenv("STREAMDOCK_VERSION") ?: "1.1.$build"
    }

    // direct = GitHub/Sync-Server (aktualisiert sich selbst), play = Google Play (Updates nur über Play)
    flavorDimensions += "vertrieb"
    productFlavors {
        create("direct") {
            dimension = "vertrieb"
            isDefault = true
        }
        create("play") {
            dimension = "vertrieb"
            // Automatischer Schutz von Google Play verlangt mindestens Android 7.0
            minSdk = 24
        }
    }

    signingConfigs {
        if (keystoreFile != null) create("release") {
            storeFile = file(keystoreFile)
            storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: "streamdock"
            keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (keystoreFile != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        // Läuft in der CI: Aufrufe, die es in den ältesten unterstützten Fassungen (Android 5) noch nicht gibt – nur dort stürzte die App ab
        checkOnly += "NewApi"
        abortOnError = true
        checkReleaseBuilds = false
    }

    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":shared"))

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.tv:tv-material:1.0.0")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    // Sortieren per Ziehen (Favoriten) – gleiche Bibliothek wie am PC
    implementation("sh.calvin.reorderable:reorderable:2.4.3")
    // „Gerät hinzufügen“: QR-Code scannen über die Google-Dienste (kein Kamera-Recht nötig)
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // play-services-base zieht sonst androidx.fragment 1.0.0 (Play Console: „SDK-Version veraltet“)
    implementation("androidx.fragment:fragment-ktx:1.8.5")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
