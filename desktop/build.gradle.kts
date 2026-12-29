import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// StreamDock für Windows, macOS und Linux: Compose Desktop + libmpv (Wiedergabe-Engine wie Fladder/media_kit)
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("net.java.dev.jna:jna:5.15.0")
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    // Sortieren per Ziehen (Favoriten)
    implementation("sh.calvin.reorderable:reorderable:2.4.3")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
}

// MSI verlangt MAJOR.MINOR.BUILD (BUILD <= 65535)
val appVersion = (findProperty("appVersion") as String?)?.takeIf { it.isNotBlank() } ?: "1.0.0"

compose.desktop {
    application {
        mainClass = "at.streamdock.desktop.MainKt"
        jvmArgs += listOf("-Xss2m", "-XX:+UseG1GC", "-Dfile.encoding=UTF-8")

        buildTypes.release.proguard {
            isEnabled.set(false)
        }

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Dmg)
            packageName = "StreamDock"
            packageVersion = appVersion
            description = "IPTV-Player – Favoriten, die bleiben"
            vendor = "StreamDock"
            copyright = "StreamDock"
            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))
            modules(
                "java.desktop", "java.logging", "java.management", "java.naming", "java.prefs",
                "java.sql", "jdk.crypto.ec", "jdk.unsupported", "jdk.net",
            )
            windows {
                menuGroup = "StreamDock"
                shortcut = true
                menu = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "7c1a4d2e-5b3f-4e8a-9d61-2f0c8b7a5e14"
                iconFile.set(project.file("icons/streamdock.ico"))
            }
            macOS {
                // Mac App Store: gleiche App-ID wie iPhone/iPad (eine App in App Store Connect), sonst die eigene des dmg
                bundleID = (findProperty("mac.bundleId") as String?) ?: "at.streamdock.desktop"
                packageName = "StreamDock"
                dockName = "StreamDock"
                appCategory = "public.app-category.entertainment"
                minimumSystemVersion = "12.0"
                iconFile.set(project.file("icons/streamdock.icns"))
                // macOS verlangt für die Version X.Y.Z mit X > 0
                packageVersion = appVersion
                // Nur Deutsch: sonst sind Systemmenüs und -dialoge in der App englisch
                infoPlist { extraKeysRawXml = "<key>CFBundleLocalizations</key><array><string>de</string></array>" }
                // Signieren/Beglaubigen: per Gradle-Eigenschaften aus der CI (compose.desktop.mac.sign …)
            }
            linux {
                packageName = "streamdock"
                debMaintainer = "streamdock@localhost"
                menuGroup = "AudioVideo"
                appCategory = "Video"
                shortcut = true
                iconFile.set(project.file("icons/streamdock.png"))
            }
        }
    }
}

// Bedienungstest der echten App (src/test/…/PcTest.kt): ./gradlew :desktop:pcTest -Pout=<Ordner> -PmpvDir=windows|macos|common
tasks.register<JavaExec>("pcTest") {
    mainClass.set("at.streamdock.desktop.PcTest")
    classpath = sourceSets["test"].runtimeClasspath
    args((findProperty("out") as String?) ?: "pc-test")
    jvmArgs("-Xss2m", "-Dfile.encoding=UTF-8")
    // Wie unter Windows mit 150 % Skalierung: -Pscale=1.5
    (findProperty("scale") as String?)?.takeIf { it != "1" }?.let { jvmArgs("-Dsun.java2d.uiScale=$it") }
    // Nur einzelne Teile: -Pnur=archiv,aufnahme
    (findProperty("nur") as String?)?.let { systemProperty("nur", it) }
    systemProperty("compose.application.resources.dir", file("resources/" + (findProperty("mpvDir") as String? ?: "common")).absolutePath)
}

// Selbsttest der Bildausgabe in den Speicher (macOS-Weg), ohne Bildschirm: ./gradlew :desktop:mpvSmoke [-Purl=…]
tasks.register<JavaExec>("mpvSmoke") {
    mainClass.set("at.streamdock.desktop.MpvSmokeKt")
    classpath = sourceSets["main"].runtimeClasspath
    (findProperty("url") as String?)?.let { args(it) }
    systemProperty("compose.application.resources.dir", file("resources/" + (findProperty("mpvDir") as String? ?: "common")).absolutePath)
}
