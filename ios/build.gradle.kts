// iPhone/iPad: Oberfläche (Compose Multiplatform) und Plattform-Teile; ergibt das Framework StreamDockKit,
// das die Xcode-App in iosApp/ einbindet.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "StreamDockKit"
            isStatic = true
        }
    }

    sourceSets {
        iosMain.dependencies {
            implementation(project(":shared"))
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.materialIconsExtended)
            implementation(compose.ui)
            implementation("io.coil-kt.coil3:coil-compose:3.0.4")
            implementation("io.coil-kt.coil3:coil-network-ktor3:3.0.4")
            implementation("io.ktor:ktor-client-darwin:3.0.3")
            // Sortieren per Ziehen (Favoriten)
            implementation("sh.calvin.reorderable:reorderable:2.4.3")
        }
    }
}
