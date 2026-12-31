import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// kodo для ПК: тот же клиент OpenCode, что на телефоне, но в рамке Claude desktop.
// Облака, маскот и разбор API перенесены из opencode-mobile (Compose переносится как есть).
// Сборка только под Windows и только для OpenCode 2.x; без встроенного терминала,
// браузера и PDF-просмотрщика — чтобы жрать как можно меньше памяти.
plugins {
    kotlin("jvm") version "2.4.20"
    kotlin("plugin.compose") version "2.4.20"
    kotlin("plugin.serialization") version "2.4.20"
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
    // QR code for Remote control (the phone scans it)
    implementation("com.google.zxing:core:3.5.4")
    // search through message text: OpenCode keeps chats in SQLite, read without touching the server
    implementation("org.xerial:sqlite-jdbc:3.41.2.2")
}

compose.desktop {
    application {
        mainClass = "app.kodo.MainKt"
        jvmArgs += listOf("-Xmx256m", "-Dawt.useSystemAAFontSettings=on")
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "kodo"
            packageVersion = "0.0.1"
            modules("java.net.http", "jdk.httpserver", "jdk.unsupported", "jdk.jsobject", "java.scripting", "jdk.xml.dom", "jdk.unsupported.desktop", "jdk.security.auth", "java.sql")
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

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "kodo-desktop"
org.gradle.jvmargs=-Xmx512m -XX:MaxMetaspaceSize=256m
kotlin.daemon.jvmargs=-Xmx512m
org.gradle.parallel=false
