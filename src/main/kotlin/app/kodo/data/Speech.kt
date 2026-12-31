package app.kodo.data

import app.kodo.Graph
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Reading a reply aloud with the Windows speech engine (SAPI, started through PowerShell).
 * Nothing runs until the first press, so it costs no memory while idle.
 */
object Speech {
    private var now: Process? = null
    /** What is being read right now, so the same button stops it. */
    var reading by androidx.compose.runtime.mutableStateOf<String?>(null)
        private set

    /** Starts reading [text] or stops it if it's the one being read. */
    fun toggle(text: String) {
        val was = reading
        stop()
        if (was == text) return
        val p = say(text) ?: run { Graph.hub.toasts.tryEmit(missing()); return }
        now = p; reading = text
        Thread { runCatching { p.waitFor() }; if (now === p) { now = null; reading = null } }.apply { isDaemon = true }.start()
    }

    fun stop() { now?.let { it.descendants().forEach { d -> d.destroy() }; it.destroy() }; now = null; reading = null }

    fun missing(): String = "Reading aloud is not available: Windows speech could not start."

    /** Reads [text] aloud; null when it could not start. The text travels in an environment variable, so quotes in it are safe. */
    fun say(text: String): Process? {
        val clean = text.replace(Regex("```[\\s\\S]*?```"), " ").replace(Regex("[`*#>_|\\[\\]]"), "").replace(Regex("\\((/|https?://)[^)]*\\)"), "").take(4000).trim()
        if (clean.isEmpty()) return null
        val script = "Add-Type -AssemblyName System.Speech; (New-Object System.Speech.Synthesis.SpeechSynthesizer).Speak(\$env:KODO_SAY)"
        return runCatching {
            ProcessBuilder("powershell", "-NoProfile", "-Command", script)
                .apply { environment()["KODO_SAY"] = clean }
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
        }.getOrNull()
    }
}
