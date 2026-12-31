package app.kodo

import androidx.compose.animation.core.Animatable
import app.kodo.ui.Lightbox
import app.kodo.ui.LightboxHost
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.kodo.ui.Nav
import app.kodo.ui.QuickEntry
import app.kodo.ui.Screen
import app.kodo.ui.SearchOverlay
import app.kodo.ui.Shell
import app.kodo.ui.cloud.CloudIntro
import app.kodo.ui.cloud.Pointer
import app.kodo.ui.pickProject
import app.kodo.ui.PickerDialog
import app.kodo.ui.SettingsDialog
import app.kodo.ui.Pickers
import androidx.compose.ui.input.key.isAltPressed
import app.kodo.ui.theme.Oc
import app.kodo.ui.theme.OcTheme
import kotlinx.coroutines.flow.first

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    // already running (in the tray, say): bring that one up instead of starting a second copy
    if (app.kodo.data.Single.handOff()) return
    app.kodo.data.Single.listen()
    app.kodo.data.I18n.lang = Graph.prefs.language
    System.setProperty("skiko.renderApi", System.getProperty("skiko.renderApi") ?: "OPENGL") // i18n-ignore
    // menus and dialogs must draw over Swing/JavaFX panels
    System.setProperty("compose.interop.blending", "true")
    System.setProperty("compose.swing.render.on.graphics", "true")
    // the window class on X11/XWayland: without it Hyprland sees "java-lang-Thread" and the .desktop icon doesn't match
    runCatching {
        val tk = java.awt.Toolkit.getDefaultToolkit()
        tk.javaClass.getDeclaredField("awtAppClassName").apply { isAccessible = true }.set(tk, "kodo")
    }
    Graph.start()
    // a killed window must not leave its opencode server running
    Runtime.getRuntime().addShutdownHook(Thread { app.kodo.data.Tray.stop(); app.kodo.data.Desktop.inhibit(false); Graph.runtime.stop() })
    application {
        val state = rememberWindowState(size = androidx.compose.ui.unit.DpSize(1440.dp, 900.dp))
        val icon = remember { runCatching { BitmapPainter(Thread.currentThread().contextClassLoader.getResourceAsStream("icon.png")!!.use(::loadImageBitmap)) }.getOrNull() }
        fun quit() { app.kodo.data.Tray.stop(); Graph.runtime.stop(); exitApplication() }
        // with the tray icon there, closing only hides the window: the server and the agent keep working
        var shown by remember { mutableStateOf(true) }
        var bringUp by remember { mutableStateOf(0) }
        fun close() {
            if (!(app.kodo.data.Tray.active && Graph.prefs.closeToTray)) return quit()
            shown = false
            if (!Graph.prefs.trayHintShown) {
                Graph.prefs.trayHintShown = true
                app.kodo.data.Desktop.notify(app.kodo.data.I18n.t("kodo is still here"), app.kodo.data.I18n.t("It keeps working in the tray. Right-click the cloud to quit."))
            }
        }
        LaunchedEffect(Unit) {
            app.kodo.data.Tray.start(
                open = { shown = true; bringUp++ },
                quick = { shown = true; bringUp++; Nav.quick = true },
                quit = { java.awt.EventQueue.invokeLater { quit() } },
            )
        }
        // a second launch knocked: show the window
        LaunchedEffect(Unit) { androidx.compose.runtime.snapshotFlow { app.kodo.data.Single.asks }.collect { if (it > 0) { shown = true; bringUp++ } } }
        LaunchedEffect(Unit) { androidx.compose.runtime.snapshotFlow { Graph.hub.statuses.size }.collect { app.kodo.data.Tray.busy = it } }
        LaunchedEffect(Unit) { androidx.compose.runtime.snapshotFlow { Graph.hub.pick?.label.orEmpty() }.collect { app.kodo.data.Tray.plan = it } }
        LaunchedEffect(Unit) {
            Graph.usage.snapshot.collect { u ->
                // like Claude's "Usage: 98%": the fullest limit that is set, else this month's spend
                val w = listOf(u.fiveHour, u.week, u.month).filter { it.limit > 0 }.maxByOrNull { it.fraction }
                app.kodo.data.Tray.usage = app.kodo.data.I18n.t(if (w != null) "Usage: ${w.percent.toInt()}%" else "Usage: \$${"%.2f".format(u.totalMonth)} this month")
            }
        }
        // Quit (Ctrl+Q, the menu) while a chat is working would cut the agent off mid-answer: it goes to the tray instead
        Nav.quit = {
            if (Graph.hub.statuses.isNotEmpty() && app.kodo.data.Tray.active) {
                shown = false
                app.kodo.data.Desktop.notify(app.kodo.data.I18n.t("kodo is still working"), app.kodo.data.I18n.t("It went to the tray so the agent can finish. Quit from the cloud's menu to stop it."))
            } else quit()
        }
        Window(
            onCloseRequest = ::close, state = state, title = "kodo", icon = icon, undecorated = true,
            visible = shown, onPreviewKeyEvent = ::shortcut,
        ) {
            LaunchedEffect(bringUp) { if (bringUp > 0) { window.isVisible = true; window.toFront(); window.requestFocus() } }
            LaunchedEffect(Unit) {
                window.minimumSize = java.awt.Dimension(720, 560)
                window.addWindowFocusListener(object : java.awt.event.WindowFocusListener {
                    override fun windowGainedFocus(e: java.awt.event.WindowEvent?) { app.kodo.data.Desktop.focused = true }
                    override fun windowLostFocus(e: java.awt.event.WindowEvent?) { app.kodo.data.Desktop.focused = false }
                })
            }
            OcTheme {
                app.kodo.ui.WaylandCopy {
                Box(
                    Modifier.fillMaxSize().background(Oc.c.bg)
                        .onPointerEvent(PointerEventType.Move) { Pointer.pos = it.changes.firstOrNull()?.position }
                        .onPointerEvent(PointerEventType.Exit) { Pointer.pos = null },
                ) {
                    // the first Mega search shakes the window once before the risk notice
                    val shakeX = remember { androidx.compose.animation.core.Animatable(0f) }
                    LaunchedEffect(app.kodo.data.MegaSearch.shake) {
                        if (app.kodo.data.MegaSearch.shake == 0) return@LaunchedEffect
                        for (x in listOf(10f, -8f, 6f, -4f, 2f, 0f)) shakeX.animateTo(x, androidx.compose.animation.core.tween(40))
                    }
                    Box(Modifier.fillMaxSize().graphicsLayer { translationX = shakeX.value * density }) { Shell(onClose = ::close) }
                    SearchOverlay()
                    QuickEntry()
                    SettingsDialog()
                    app.kodo.ui.mega.MegaConsentDialog()
                    PickerDialog()
                    LightboxHost()
                    app.kodo.ui.PhotoEditorHost()
                    app.kodo.ui.FileViewerHost()
                    app.kodo.ui.HelperHost()
                    app.kodo.ui.WelcomeHost()
                    Intro()
                    app.kodo.ui.WhatsNewHost()
                    app.kodo.ui.TimelineHost()
                    app.kodo.ui.GitHost()
                    app.kodo.ui.AppAskHost()
                }
            }
            }
        }
    }
}

private fun shortcut(e: KeyEvent): Boolean {
    // Ctrl+, opens settings; the "," it also types must not land in the message field
    if (e.type != KeyEventType.KeyDown) return e.isCtrlPressed && !e.isAltPressed && (e.key == Key.Comma || e.utf16CodePoint == ','.code)
    val p = Graph.prefs
    if (e.isCtrlPressed && e.isShiftPressed) when (e.key) {
        Key.Spacebar -> { Nav.quick = !Nav.quick; return true }
        Key.D -> { Nav.toggle("diff"); return true }
        Key.E -> { Nav.toggle("files"); return true }
        Key.O -> { Pickers.openFile(); return true }
        Key.L -> return app.kodo.ui.MessageMenu.attachSelection()
        else -> {}
    } else if (e.isCtrlPressed && !e.isAltPressed) when (e.key) {
        Key.N -> { Nav.go(Screen.Home); return true }
        Key.K -> { Nav.search = !Nav.search; return true }
        Key.F -> if (Nav.screen is Screen.Chat && Nav.settings == null) { app.kodo.ui.ChatFind.open(); return true }
        Key.B -> { p.sidebarOpen = !p.sidebarOpen; return true }
        Key.Comma -> { Nav.settings = if (Nav.settings == null) "general" else null; return true }
        Key.O -> { pickProject(); return true }
        Key.I -> { Nav.toggle("context"); return true }
        Key.Q -> { Nav.quit(); return true }
        Key.LeftBracket -> { Nav.back(); return true }
        Key.RightBracket -> { Nav.forward(); return true }
        Key.Equals, Key.Plus -> { p.textSize = app.kodo.ui.stepText(p.textSize, 1); return true }
        Key.Minus -> { p.textSize = app.kodo.ui.stepText(p.textSize, -1); return true }
        else -> {}
    }
    if (e.key == Key.Escape) {
        if (Lightbox.src != null) { Lightbox.src = null; return true }
        if (app.kodo.ui.FileView.path != null) { app.kodo.ui.FileView.path = null; return true }
        if (Nav.picker != null) { Nav.picker = null; return true }
        if (Nav.settings != null) { Nav.settings = null; return true }
        if (Nav.search || Nav.quick) { Nav.search = false; Nav.quick = false; return true }
        if (app.kodo.ui.ChatFind.q != null && Nav.screen is Screen.Chat) { app.kodo.ui.ChatFind.close(); return true }
        (Nav.screen as? Screen.Chat)?.id?.let { id -> if (Graph.hub.statuses[id] != null) { Graph.hub.stop(id); return true } }
    }
    return false
}

/**
 * The phone's kodo splash, in a phone-sized box: the ridge opens, the little cloud lands,
 * the letters pop up. It plays while the server starts and dissolves into the home screen.
 * Only in the kodo look; a click skips it.
 */
@Composable
private fun Intro() {
    if (!Oc.look.clouds) return
    var done by remember { mutableStateOf(false) }
    if (done) return
    val t = remember { Animatable(0f) }
    val exit = remember { Animatable(0f) }
    val sky = Oc.look.sky
    LaunchedEffect(Unit) {
        // the classic splash takes 2.3 s, the new one 1.5 s
        t.animateTo(1f, tween(if (sky) 2300 else 1500, easing = LinearEasing))
        // hold on the last frame until the server answers (at most a few more seconds)
        kotlinx.coroutines.withTimeoutOrNull(4000) { Graph.runtime.state.first { it is app.kodo.runtime.RuntimeState.Running || it is app.kodo.runtime.RuntimeState.Failed } }
        exit.animateTo(1f, tween(420))
        done = true
        Graph.prefs.introSeen = true
    }
    Box(
        Modifier.fillMaxSize().background(Oc.c.bg.copy(alpha = 1f - exit.value))
            .clickable(remember { MutableInteractionSource() }, null) { done = true },
        contentAlignment = Alignment.Center,
    ) {
        if (sky) Box(Modifier.size(460.dp, 700.dp)) { CloudIntro(t.value, exit.value) }
        else AlmostIntro(t.value, exit.value)
    }
}

private fun seg(t: Float, a: Float, b: Float) = ((t - a) / (b - a)).coerceIn(0f, 1f)

/**
 * The new design's splash (as on the phone): the pixel cloud drops in, the letters of kodo rise one by one
 * and darken from the line color into ink, a 1px rule opens under them, "almost" shows at the bottom.
 */
@Composable
private fun AlmostIntro(t: Float, exit: Float) {
    val c = Oc.c
    Box(Modifier.fillMaxSize()) {
        androidx.compose.foundation.layout.Column(
            Modifier.align(Alignment.Center).graphicsLayer { translationY = -exit * 8.dp.toPx() },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val drop = 1f - (1f - seg(t, 0f, 0.3f)).let { it * it * it }
            app.kodo.ui.cloud.PixelCloud(
                Modifier.size(width = 124.dp, height = 88.dp).graphicsLayer { alpha = seg(t, 0f, 0.16f); translationY = -(1f - drop) * 28.dp.toPx() },
                watching = false,
            )
            androidx.compose.foundation.layout.Spacer(Modifier.height(28.dp))
            val word = "kodo"
            androidx.compose.foundation.layout.Row {
                word.forEachIndexed { i, ch ->
                    val k = seg(t, 0.22f + i * 0.045f, 0.42f + i * 0.045f)
                    val ink = if (i == word.lastIndex) c.textDim.copy(alpha = 0.55f) else c.text
                    androidx.compose.material3.Text(
                        ch.toString(),
                        Modifier.graphicsLayer { alpha = k; translationY = (1f - k) * 12.dp.toPx() },
                        color = androidx.compose.ui.graphics.lerp(c.border, ink, k), fontSize = androidx.compose.ui.unit.TextUnit(40f, androidx.compose.ui.unit.TextUnitType.Sp),
                        fontFamily = app.kodo.ui.theme.MarkFamily, letterSpacing = androidx.compose.ui.unit.TextUnit(app.kodo.ui.theme.MarkTracking.toFloat(), androidx.compose.ui.unit.TextUnitType.Em),
                    )
                }
            }
            androidx.compose.foundation.layout.Spacer(Modifier.height(14.dp))
            androidx.compose.foundation.Canvas(Modifier.width(72.dp).height(1.dp)) {
                val half = size.width / 2 * seg(t, 0.5f, 0.74f)
                drawRect(c.border, androidx.compose.ui.geometry.Offset(size.width / 2 - half, 0f), androidx.compose.ui.geometry.Size(half * 2, size.height.coerceAtLeast(1f)))
            }
        }
        androidx.compose.material3.Text(
            "almost", Modifier.align(Alignment.BottomCenter).padding(bottom = 56.dp).graphicsLayer { alpha = seg(t, 0.55f, 0.8f) },
            color = c.textDim, fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp), fontFamily = app.kodo.ui.theme.MarkFamily, letterSpacing = androidx.compose.ui.unit.TextUnit(app.kodo.ui.theme.MarkTracking.toFloat(), androidx.compose.ui.unit.TextUnitType.Em),
        )
    }
}
