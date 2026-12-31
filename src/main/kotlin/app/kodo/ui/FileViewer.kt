package app.kodo.ui

import app.kodo.ui.theme.Mo

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kodo.data.Desktop
import app.kodo.ui.kit.Ic
import app.kodo.ui.kit.Icon
import app.kodo.ui.kit.IconButton
import app.kodo.ui.kit.Txt
import app.kodo.ui.kit.hoverTap
import app.kodo.ui.theme.Oc
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Everything you and the agent send opens right in the app, like in Claude: pictures zoom, PDFs scroll page
 * by page, video and audio play, Markdown and web pages show rendered (their source a click away), tables as
 * tables, any text or code with line numbers. Only what the app can't show goes to the system's app.
 */
object FileView {
    var path by mutableStateOf<String?>(null)
    fun open(p: String) { path = p }
}

private enum class Kind { Image, Markdown, Csv, Text, Other }

private const val TEXT_LIMIT = 2_000_000

private val TEXT_EXT = setOf(
    "txt", "md", "json", "kt", "kts", "java", "py", "js", "mjs", "ts", "tsx", "jsx", "c", "h", "cpp", "hpp", "rs", "go", "sh", "bash", "zsh",
    "yml", "yaml", "toml", "xml", "css", "scss", "log", "ini", "conf", "cfg", "gradle", "sql", "rb", "php", "swift", "lua", "dart", "env", "diff", "patch",
)

private fun kindOf(f: File): Kind = when (val ext = f.extension.lowercase()) {
    "png", "jpg", "jpeg", "gif", "webp", "bmp" -> Kind.Image
    "md", "markdown" -> Kind.Markdown
    "csv", "tsv" -> Kind.Csv
    else -> if (ext in TEXT_EXT || looksLikeText(f)) Kind.Text else Kind.Other
}

/** No zero bytes in the first 4 KB and almost all of it valid UTF-8: show it as text. */
private fun looksLikeText(f: File): Boolean = runCatching {
    val b = f.inputStream().use { it.readNBytes(4096) }
    if (b.isEmpty()) return true
    if (b.any { it == 0.toByte() }) return false
    val s = String(b, Charsets.UTF_8)
    s.count { it == '�' } < s.length / 50 + 1
}.getOrDefault(false)

private fun readText(f: File): String {
    val s = String(f.inputStream().use { it.readNBytes(TEXT_LIMIT) }, Charsets.UTF_8)
    return if (f.length() > TEXT_LIMIT) s + "\n\n… (${human(f.length())}: only the first ${human(TEXT_LIMIT.toLong())} are shown)" else s // i18n-ignore
}

internal fun human(b: Long) = when { b >= 1_000_000_000 -> String.format(java.util.Locale.US, "%.1f GB", b / 1e9); b >= 1_000_000 -> String.format(java.util.Locale.US, "%.1f MB", b / 1e6); b >= 1000 -> "${b / 1000} KB"; else -> "$b B" }

private fun label(k: Kind, f: File) = when (k) {
    Kind.Image -> "Image"; Kind.Markdown -> "Markdown"
    Kind.Csv -> "Table"; Kind.Text, Kind.Other -> f.extension.uppercase().ifBlank { "File" }
}

/** Over everything (put in Main): the file in a card that grows from 96 %, Esc or a click outside closes it. */
@Composable
fun FileViewerHost() {
    val path = FileView.path ?: return
    val f = remember(path) { File(path) }
    val c = Oc.c
    val a = remember(path) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(path) { a.animateTo(1f, tween(Mo.SMALL, easing = Mo.Out)) }
    fun close() = scope.launch { a.animateTo(0f, tween(Mo.TAP, easing = Mo.Out)); FileView.path = null }
    DisposableEffect(path) { app.kodo.ui.kit.Overlay.count++; onDispose { app.kodo.ui.kit.Overlay.count-- } }
    val focus = remember { FocusRequester() }
    LaunchedEffect(path) { runCatching { focus.requestFocus() } }
    val kind = remember(path) { if (f.isFile) kindOf(f) else null }
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = a.value }.background(c.scrim.copy(alpha = 0.72f))
            .clickable(remember { MutableInteractionSource() }, null) { close() }
            .focusRequester(focus).focusable()
            .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { close(); true } else false },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(40.dp).widthIn(max = 1100.dp).fillMaxSize()
                .graphicsLayer { val s = 0.96f + 0.04f * a.value; scaleX = s; scaleY = s }
                .clip(Oc.round(16.dp)).background(c.bg).border(1.dp, c.border, Oc.round(16.dp))
                .clickable(remember { MutableInteractionSource() }, null) {},
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (kind == Kind.Image) Ic.Image else Ic.File, 18.dp, c.textDim)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Txt(f.name, size = 15.sp, weight = FontWeight.SemiBold, maxLines = 1)
                    Txt(if (kind == null) "Not found" else label(kind, f) + "  " + human(f.length()), size = 12.sp, color = c.textDim, maxLines = 1)
                }
                if (kind != null) {
                    IconButton(Ic.Download, { saveToDownloads(f) }, size = 32.dp, icon = 16.dp)
                    IconButton(Ic.Copy, { copyText(f.absolutePath) }, size = 32.dp, icon = 16.dp)
                    IconButton(Ic.Folder, { Desktop.open(f.parentFile?.absolutePath ?: f.absolutePath) }, size = 32.dp, icon = 16.dp)
                    IconButton(Ic.Expand, { Desktop.open(f.absolutePath) }, size = 32.dp, icon = 16.dp)
                }
                IconButton(Ic.Close, { close() }, size = 32.dp, icon = 16.dp)
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.border))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (kind) {
                    null -> Txt("This file is gone.", Modifier.align(Alignment.Center), color = c.textDim)
                    Kind.Image -> ZoomImage(f)
                    Kind.Markdown -> Rendered(f) { text -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 20.dp)) { SelectionContainer { Markdown(text) } } }
                    Kind.Csv -> CsvTable(f)
                    Kind.Text -> TextLines(readText(f))
                    Kind.Other -> OtherFile(f)
                }
            }
        }
    }
}

/** Markdown and web pages: rendered, with a switch to the source text. */
@Composable
private fun Rendered(f: File, view: @Composable (String) -> Unit) {
    val c = Oc.c
    val text = remember(f) { readText(f) }
    var source by remember(f) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(false to "View", true to "Source").forEach { (v, l) ->
                Txt(l, Modifier.hoverTap(Oc.round(8.dp), selected = source == v) { source = v }.padding(horizontal = 12.dp, vertical = 5.dp), size = 13.sp, color = if (source == v) c.text else c.textDim)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { if (source) TextLines(text) else view(text) }
    }
}

/** Numbered lines in a mono font, selectable; long lines wrap. */
@Composable
private fun TextLines(text: String) {
    val c = Oc.c
    val lines = remember(text) { text.split('\n') }
    val gutter = remember(lines.size) { lines.size.toString().length }
    val list = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(vertical = 10.dp)) {
                itemsIndexed(lines) { i, line ->
                    Row(Modifier.fillMaxWidth().padding(end = 20.dp)) {
                        Txt((i + 1).toString().padStart(gutter), Modifier.padding(start = 16.dp, end = 16.dp), size = 12.sp, color = c.textDim.copy(alpha = 0.6f), family = Oc.mono, lineHeight = 20.sp)
                        Txt(line.ifEmpty { " " }, Modifier.weight(1f), size = 13.sp, family = Oc.mono, lineHeight = 20.sp)
                    }
                }
            }
        }
        androidx.compose.foundation.VerticalScrollbar(
            androidx.compose.foundation.rememberScrollbarAdapter(list),
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(end = 3.dp, top = 4.dp, bottom = 4.dp),
            style = androidx.compose.foundation.defaultScrollbarStyle().copy(unhoverColor = c.border, hoverColor = c.textDim, thickness = 6.dp),
        )
    }
}

@Composable
private fun CsvTable(f: File) {
    val c = Oc.c
    val rows = remember(f) { parseCsv(readText(f), if (f.extension.lowercase() == "tsv") '\t' else ',').take(5000) }
    if (rows.isEmpty()) return TextLines("")
    val cols = rows.maxOf { it.size }
    val widths = remember(rows) { (0 until cols).map { i -> (rows.take(300).maxOf { it.getOrNull(i)?.length ?: 0 }.coerceIn(3, 40) * 8 + 28).dp } }
    Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
        LazyColumn(Modifier.width(widths.fold(0.dp) { a, w -> a + w }).fillMaxHeight(), contentPadding = PaddingValues(bottom = 20.dp)) {
            itemsIndexed(rows) { r, row ->
                Row(Modifier.background(if (r == 0) c.surfaceHigh else if (r % 2 == 0) c.surface else Color.Transparent)) {
                    (0 until cols).forEach { i ->
                        Txt(row.getOrNull(i).orEmpty(), Modifier.width(widths[i]).padding(horizontal = 14.dp, vertical = 7.dp), size = 13.sp,
                            weight = if (r == 0) FontWeight.SemiBold else null, maxLines = 2)
                    }
                }
            }
        }
    }
}

/** A plain CSV reader: quoted fields, doubled quotes, line breaks inside quotes. */
internal fun parseCsv(s: String, sep: Char): List<List<String>> {
    val rows = ArrayList<List<String>>()
    var row = ArrayList<String>()
    val cell = StringBuilder()
    var quoted = false
    var i = 0
    while (i < s.length) {
        val ch = s[i]
        when {
            quoted && ch == '"' && s.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
            ch == '"' -> quoted = !quoted
            !quoted && ch == sep -> { row.add(cell.toString()); cell.clear() }
            !quoted && (ch == '\n' || ch == '\r') -> {
                if (ch == '\r' && s.getOrNull(i + 1) == '\n') i++
                row.add(cell.toString()); cell.clear(); rows.add(row); row = ArrayList()
            }
            else -> cell.append(ch)
        }
        i++
    }
    if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString()); rows.add(row) }
    return rows.filterNot { it.size == 1 && it[0].isEmpty() }
}

/** The wheel zooms, dragging moves a zoomed picture, a double click fits it back. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun ZoomImage(f: File) {
    val img = rememberImage(f.absolutePath)
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.fillMaxSize().clip(androidx.compose.ui.graphics.RectangleShape)
            .onPointerEvent(PointerEventType.Scroll) { e ->
                val d = e.changes.first().scrollDelta.y
                val next = (scale * if (d < 0) 1.15f else 1f / 1.15f).coerceIn(1f, 10f)
                if (next == 1f) offset = Offset.Zero
                scale = next
            }
            .pointerInput(Unit) { detectDragGestures { ch, drag -> ch.consume(); if (scale > 1f) offset += drag } }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f }) }
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (img != null) Image(img, f.name, Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }, contentScale = ContentScale.Fit)
    }
}

@Composable
private fun OtherFile(f: File) {
    val c = Oc.c
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(84.dp).clip(Oc.round(20.dp)).background(c.surfaceHigh), contentAlignment = Alignment.Center) { Icon(Ic.File, 34.dp, c.textDim) }
        Spacer(Modifier.height(14.dp))
        Txt(f.name, size = 16.sp, weight = FontWeight.Medium)
        Spacer(Modifier.height(4.dp))
        Txt("kodo can't show this kind of file.", size = 13.sp, color = c.textDim)
        Spacer(Modifier.height(18.dp))
        Row(Modifier.clip(Oc.round(10.dp)).border(1.dp, c.border, Oc.round(10.dp)).hoverTap(Oc.round(10.dp)) { Desktop.open(f.absolutePath) }.padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Ic.Expand, 15.dp, c.text); Spacer(Modifier.width(8.dp)); Txt("Open with the system app", size = 14.sp)
        }
    }
}

private val VIDEO = setOf("mp4", "webm", "mov", "mkv", "avi")
private val AUDIO = setOf("mp3", "wav", "ogg", "flac", "m4a", "opus", "aac")
fun isMedia(path: String) = path.substringAfterLast('.').lowercase().let { it in VIDEO || it in AUDIO }

/** A video or a sound the agent sent, as a square tile like a picture: play sign, name; a click opens it. */
@Composable
internal fun MediaTile(path: String) {
    val c = Oc.c
    val f = remember(path) { File(path) }
    val video = f.extension.lowercase() in VIDEO
    val shape = Oc.round(18.dp)
    Box(
        Modifier.size(TILE).clip(shape).background(if (video) androidx.compose.ui.graphics.Color.Black else c.surface).border(1.dp, c.border, shape).hoverTap(shape) { FileView.open(path) },
        contentAlignment = Alignment.Center,
    ) {
        if (!video) androidx.compose.foundation.Canvas(Modifier.size(TILE).padding(horizontal = 14.dp, vertical = 30.dp)) {
            val bars = 14; val w = size.width / (bars * 2 - 1)
            for (i in 0 until bars) {
                val h = size.height * (0.25f + ((f.name.hashCode() shr (i % 16)) and 7) / 10f).coerceAtMost(1f)
                drawRoundRect(c.textDim.copy(alpha = 0.5f), androidx.compose.ui.geometry.Offset(i * 2 * w, (size.height - h) / 2), androidx.compose.ui.geometry.Size(w, h), androidx.compose.ui.geometry.CornerRadius(w / 2))
            }
        }
        Box(Modifier.size(34.dp).clip(androidx.compose.foundation.shape.CircleShape).background(if (video) androidx.compose.ui.graphics.Color(0xAA000000) else c.text), contentAlignment = Alignment.Center) {
            Icon(Ic.Play, 16.dp, if (video) androidx.compose.ui.graphics.Color.White else c.bg)
        }
        Txt(f.nameWithoutExtension, size = 11.sp, color = if (video) androidx.compose.ui.graphics.Color.White.copy(alpha = 0.8f) else c.textDim, maxLines = 1,
            modifier = Modifier.align(Alignment.BottomCenter).padding(start = 8.dp, end = 8.dp, bottom = 7.dp))
    }
}

/** A game rather than a page: it draws on a canvas or keeps a loop, and listens to keys or fingers. */
internal fun isGame(html: String): Boolean =
    ("requestAnimationFrame" in html || "setInterval" in html) && ("keydown" in html || "touchstart" in html || "pointerdown" in html) &&
        ("<canvas" in html || Regex("(?i)\\b(game over|score|highscore|игра окончена|счёт)\\b").containsMatchIn(html)) // i18n-ignore

/** What the page calls itself, else the file's name without the extension. */
internal fun pageTitle(head: String, file: String): String =
    Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE).find(head)?.groupValues?.get(1)?.replace(Regex("\\s+"), " ")?.trim()
        ?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")?.replace("&#39;", "'")?.replace("&amp;", "&")?.takeIf { it.isNotBlank() } ?: file.substringBeforeLast('.')

/** A file under a message: icon, name, type and size; a click opens it in the viewer. */
@Composable
internal fun FileCard(path: String) {
    val c = Oc.c
    val f = remember(path) { File(path) }
    val shape = Oc.round(14.dp)
    Row(
        Modifier.widthIn(max = 420.dp).clip(shape).background(c.surface).border(1.dp, c.border, shape).hoverTap(shape) { if (f.isDirectory) Desktop.open(path) else FileView.open(path) }
            .padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ExtBadge(f.name, f.isDirectory)
        Spacer(Modifier.width(12.dp))
        val page = f.extension.lowercase() in setOf("html", "htm")
        // a page or a game goes by its own name, and one button runs it
        val title = remember(path, f.lastModified()) { if (page && f.isFile) runCatching { pageTitle(f.bufferedReader().use { r -> CharArray(16_000).let { b -> String(b, 0, r.read(b).coerceAtLeast(0)) } }, f.name) }.getOrDefault(f.name) else f.name }
        Column(Modifier.weight(1f, fill = false)) {
            Txt(title, size = 14.sp, weight = FontWeight.Medium, maxLines = 1, raw = true)
            Txt(if (page) f.name + ", " + human(f.length()) else if (f.isDirectory) app.kodo.data.I18n.t("Folder") else f.extension.uppercase().ifBlank { "FILE" } + ", " + human(f.length()), size = 12.sp, color = c.textDim, maxLines = 1, raw = true) // i18n-ignore
        }
        if (page && f.isFile) { Spacer(Modifier.width(14.dp)); val game = remember(path, f.lastModified()) { f.length() < 3_000_000 && runCatching { isGame(f.readText()) }.getOrDefault(false) }
            Button(if (game) "Play" else "Open", onClick = { Nav.openUrl(f.toURI().toString()) }) }
        if (f.isFile) {
            Spacer(Modifier.width(if (page) 6.dp else 14.dp))
            // a copy in Downloads, where the browser's files go too
            Box(Modifier.size(30.dp).hoverTap(Oc.round(8.dp)) { saveToDownloads(f) }, contentAlignment = Alignment.Center) { Icon(Ic.Download, 16.dp, c.textDim) }
        }
    }
}

/** Copies [f] into the Downloads folder (a number is added if the name is taken) and says where. */
internal fun saveToDownloads(f: File) {
    val home = System.getProperty("user.home")
    val dir = runCatching { ProcessBuilder("xdg-user-dir", "DOWNLOAD").start().inputStream.bufferedReader().readText().trim() }.getOrNull()
        ?.takeIf { it.isNotBlank() && it != home } ?: listOf("$home/Загрузки", "$home/Downloads").firstOrNull { File(it).isDirectory } ?: "$home/Downloads"
    runCatching {
        val d = File(dir).apply { mkdirs() }
        var out = File(d, f.name)
        var i = 1
        while (out.exists()) out = File(d, "${f.nameWithoutExtension} (${i++})" + (if (f.extension.isNotEmpty()) ".${f.extension}" else ""))
        f.copyTo(out)
        app.kodo.Graph.hub.toasts.tryEmit("Saved to ${out.path.replace(home, "~")}")
    }.onFailure { app.kodo.Graph.hub.toasts.tryEmit("Couldn't save: ${it.message}") }
}
