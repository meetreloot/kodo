plugins {
    kotlin("jvm") version "2.4.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
    kotlin("plugin.serialization") version "2.4.20"
    id("org.jetbrains.compose") version "1.12.1"
}

version = "0.0.1"

dependencies {
    // Windows x64 only: the plugin resolves this accessor to org.jetbrains.compose.desktop:desktop-jvm-windows-x64
    implementation(compose.desktop.windows_x64)
    // material3 has its own version line: 1.12.0-alpha03 is the one Compose Multiplatform 1.12.1 ships
    implementation("org.jetbrains.compose.material3:material3:1.12.0-alpha03")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.google.zxing:core:3.5.4")
    implementation("org.xerial:sqlite-jdbc:3.41.2.2")
}

compose.desktop {
    application {
        mainClass = "app.kodo.MainKt"
        jvmArgs += listOf("-Xmx256m", "-Dawt.useSystemAAFontSettings=on")
        nativeDistributions {
            targetFormats(org.jetbrains.compose.desktop.application.dsl.TargetFormat.Msi)
            packageName = "kodo"
            packageVersion = "0.0.1"
            windows {
                iconFile.set(project.file("packaging/icon.ico"))
                menu = true
                shortcut = true
                perUserInstall = true
                upgradeUuid = "6f1c2b0e-8a43-4d57-9a2e-c10d1e5b7a01"
            }
        }
    }
}
