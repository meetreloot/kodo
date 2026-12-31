plugins {
    kotlin("jvm") version "2.4.20"
    kotlin("plugin.serialization") version "2.4.20"
    kotlin("plugin.compose") version "2.4.20"
    id("org.jetbrains.compose") version "1.12.1"
}

kotlin { jvmToolchain(17) }

version = "0.0.1"

dependencies {
    implementation("org.jetbrains.compose.desktop:desktop-current-os:1.12.1")
    implementation("org.jetbrains.compose.material3:material3:1.12.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.google.zxing:core:3.5.4")
    implementation("org.xerial:sqlite-jdbc:3.41.2.2")
}

compose.desktop {
    application {
        mainClass = "app.kodo.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "kodo"
            packageVersion = "0.0.1"
        }
    }
}
