@file:Suppress("FunctionName", "unused")

package app.kodo.data



/**
 * The icon in the panel's tray, like Claude's: the mascot's silhouette in flat white with its eyes cut
 * out. It sits in Windows' tray (AWT). A click opens the window, the right click has a small menu.
 * While it's there, closing the window only hides it, so the agent keeps working.
 */
object Tray {
    @Volatile var active = false
        private set

    private lateinit var onOpen: () -> Unit
    private lateinit var onQuick: () -> Unit
    /** The lines under the separator: the model in use and how much of the limit is gone. */
    @Volatile var plan = ""
    @Volatile var usage = ""
    private lateinit var onQuit: () -> Unit
    /** How many chats are working right now: the tooltip and the Quit item say so. */
    @Volatile var busy = 0

    fun start(open: () -> Unit, quick: () -> Unit, quit: () -> Unit) {
        onOpen = open; onQuick = quick; onQuit = quit
        awtStart()
    }

    fun stop() {
        awtIcon?.let { i -> runCatching { java.awt.SystemTray.getSystemTray().remove(i) } }; awtIcon = null
        active = false
    }

    // ---------- Windows and macOS: the system tray of AWT ----------

    private var awtIcon: java.awt.TrayIcon? = null

    private fun awtStart() = java.awt.EventQueue.invokeLater {
        runCatching {
            if (!java.awt.SystemTray.isSupported()) return@runCatching
            val img = javax.imageio.ImageIO.read(Tray::class.java.getResourceAsStream("/icon.png"))
            val menu = java.awt.PopupMenu().apply {
                add(java.awt.MenuItem(app.kodo.data.I18n.t("Show App")).apply { addActionListener { onOpen() } })
                add(java.awt.MenuItem(app.kodo.data.I18n.t("Open Quick Entry")).apply { addActionListener { onQuick() } })
                addSeparator()
                add(java.awt.MenuItem(app.kodo.data.I18n.t("Quit")).apply { addActionListener { onQuit() } })
            }
            val icon = java.awt.TrayIcon(img, "kodo", menu).apply { isImageAutoSize = true; addActionListener { onOpen() } }
            java.awt.SystemTray.getSystemTray().add(icon)
            awtIcon = icon; active = true
        }.onFailure { System.err.println("tray: $it") }
    }

    /** A notification from the tray icon (Windows shows it as a toast). */
    fun balloon(title: String, text: String) { awtIcon?.displayMessage(title, text, java.awt.TrayIcon.MessageType.NONE) }

}
