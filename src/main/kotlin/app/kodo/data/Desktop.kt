package app.kodo.data

import java.io.File

/** Small bits of the desktop: notifications, staying awake, starting with the session (Windows). */
object Desktop {
    /** Whether the window has focus (set by Main): no notifications while you're looking at it. */
    @Volatile var focused = true
    private var inhibitor: Process? = null

    fun notify(title: String, body: String) {
        runCatching { Tray.balloon(title, body.take(240)) }
    }

    /** While the agent works the computer doesn't fall asleep (SetThreadExecutionState via PowerShell, like Claude's "Keep computer awake"). */
    @Synchronized fun inhibit(on: Boolean) {
        if (on && inhibitor?.isAlive != true) {
            val pid = ProcessHandle.current().pid()
            inhibitor = runCatching {
                // it waits on our own pid, not forever: if kodo dies the lock goes with it
                ProcessBuilder(
                    "powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", // i18n-ignore
                    "\$s='[DllImport(\"kernel32.dll\")]public static extern uint SetThreadExecutionState(uint f);';" +
                        "\$t=Add-Type -MemberDefinition \$s -Name P -Namespace W -PassThru;\$t::SetThreadExecutionState(0x80000001)|Out-Null;Wait-Process -Id $pid",
                ).start()
            }.getOrNull()
        } else if (!on) { inhibitor?.destroy(); inhibitor = null }
    }

    private val home = System.getProperty("user.home")
    private val autostart = File(System.getenv("APPDATA") ?: "$home\\AppData\\Roaming", "Microsoft\\Windows\\Start Menu\\Programs\\Startup\\kodo.cmd") // i18n-ignore
    val startsWithSession get() = autostart.exists()

    fun runOnStartup(on: Boolean) {
        if (!on) { autostart.delete(); return }
        // the program that is running now: wherever it was installed
        val exe = ProcessHandle.current().info().command().orElse(null)?.takeIf { !it.endsWith("java") && !it.endsWith("java.exe") }
            ?: File(home, ".local/share/kodo-app/bin/kodo").absolutePath
        autostart.parentFile.mkdirs()
        autostart.writeText("@start \"\" \"$exe\"\r\n") // i18n-ignore
    }

    fun open(target: String) = Os.open(target)

    /** The address other devices on the network reach this computer at. */
    /**
     * Addresses a phone can reach this computer at, with what they are: the home network,
     * Tailscale (100.64.0.0/10, reachable from anywhere once both devices are in it), or another VPN.
     */
    fun addresses(): List<Pair<String, String>> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.name.startsWith("docker") && !it.name.startsWith("br-") && !it.name.startsWith("veth") }
            .flatMap { nif -> nif.inetAddresses.toList().filterIsInstance<java.net.Inet4Address>().map { nif.name to it } }
            .mapNotNull { (name, a) ->
                val b = a.address.map { it.toInt() and 0xff }
                when {
                    b[0] == 100 && b[1] in 64..127 -> a.hostAddress to "Tailscale: from anywhere"
                    a.isSiteLocalAddress && (name.startsWith("tun") || name.startsWith("wg") || name.startsWith("zt")) -> a.hostAddress to "VPN ($name)"
                    a.isSiteLocalAddress -> a.hostAddress to "Home network ($name)"
                    else -> null
                }
            }
            .sortedBy { if (it.second.startsWith("Home")) 0 else 1 }
    }.getOrDefault(emptyList())

    fun lanAddress(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual && !it.name.startsWith("docker") && !it.name.startsWith("br-") }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()
}
