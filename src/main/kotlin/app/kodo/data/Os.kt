package app.kodo.data

import java.io.File

/**
 * Which system the app runs on, and the few things that differ: where data lives, which OpenCode
 * build to download, how to open a file. kodo for PC is Windows-only.
 */
object Os {
    private val name = System.getProperty("os.name").lowercase()
    val isWindows = name.contains("win")
    private val arm = System.getProperty("os.arch").lowercase().let { it.contains("aarch64") || it.contains("arm64") }

    /** The OpenCode release archive for this system (Windows only). */
    val ocAsset: String = if (arm) "opencode-windows-arm64.zip" else "opencode-windows-x64.zip"

    /** The OpenCode program's file name. */
    val ocExe = "opencode.exe"

    /** Opens a file, a folder or a link with what the system uses for it. */
    fun open(target: String) {
        runCatching { ProcessBuilder("cmd", "/c", "start", "", target).start() } // i18n-ignore
    }

    /** Where the app keeps its data and its settings. */
    val dataHome: File get() = File(System.getenv("LOCALAPPDATA") ?: "${System.getProperty("user.home")}\\AppData\\Local") // i18n-ignore
    val configHome: File get() = File(System.getenv("APPDATA") ?: "${System.getProperty("user.home")}\\AppData\\Roaming") // i18n-ignore
}
