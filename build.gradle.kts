plugins {
    kotlin("jvm") version "2.4.20"
    kotlin("plugin.serialization") version "2.4.20"
    kotlin("plugin.compose") version "2.4.20"
    id("org.jetbrains.compose") version "1.12.1"
}

kotlin { jvmToolchain(21) }

version = "0.0.1"

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.google.zxing:core:3.5.4")
    implementation("org.xerial:sqlite-jdbc:3.41.2.2")
}

compose.desktop {
    application {
        mainClass = "app.kodo.MainKt"
        jvmArgs.set(listOf("-Xmx256m", "-Dawt.useSystemAAFontSettings=on"))
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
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
