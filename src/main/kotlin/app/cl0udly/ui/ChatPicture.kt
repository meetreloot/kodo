package app.cl0udly.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.cl0udly.Graph
import app.cl0udly.data.I18n
import app.cl0udly.data.Paths
import app.cl0udly.data.Portal
import app.cl0udly.ui.kit.Txt
import app.cl0udly.ui.theme.Mo
import app.cl0udly.ui.theme.Oc
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

/** The user's own picture behind the messages of every chat, the same as on the phone (ChatPicture there). */
object ChatPicture {
    const val LEAST = 30
    const val MOST = 90
    const val STEP = 5
    /** A window is rarely larger, and under the cover nobody sees the difference. */
    private const val EDGE = 2560

    private var image by mutableStateOf<ImageBitmap?>(null)
    private var name by mutableStateOf("")

    /** The picture in use once it is read from disk. */
    val shown: ImageBitmap? get() = image?.takeIf { name.isNotBlank() && name == Graph.prefs.chatBackground }

    fun cover(raw: String) = (raw.toIntOrNull() ?: 70).coerceIn(LEAST, MOST)

    private fun file(name: String) = File(Paths.data, File(name).name)

    suspend fun load() {
        val want = Graph.prefs.chatBackground
        if (want.isBlank() || want == name) return
        val f = file(want)
        val img = withContext(Dispatchers.IO) { runCatching { Image.makeFromEncoded(f.readBytes()).toComposeImageBitmap() }.getOrNull() }
        if (Graph.prefs.chatBackground != want) return
        if (img == null) { if (!f.exists()) Graph.prefs.chatBackground = ""; return }
        image = img; name = want
    }

    /** [bytes] as a JPEG no larger than [EDGE], on white where it was clear; Skia turns a photo the way it was held. */
    internal fun shrink(bytes: ByteArray): ByteArray {
        val img = Image.makeFromEncoded(bytes)
        val k = minOf(1f, EDGE.toFloat() / maxOf(img.width, img.height))
        val w = (img.width * k).roundToInt().coerceAtLeast(1); val h = (img.height * k).roundToInt().coerceAtLeast(1)
        val s = Surface.makeRasterN32Premul(w, h)
        s.canvas.clear(org.jetbrains.skia.Color.WHITE)
        s.canvas.drawImageRect(img, Rect.makeWH(img.width.toFloat(), img.height.toFloat()), Rect.makeWH(w.toFloat(), h.toFloat()), SamplingMode.MITCHELL, null, true)
        return s.makeImageSnapshot().encodeToData(org.jetbrains.skia.EncodedImageFormat.JPEG, 88)!!.bytes
    }

    /** False when the picture can't be read; the one before it stays then. */
    suspend fun set(from: File): Boolean {
        val made = withContext(Dispatchers.IO) {
            runCatching {
                Paths.data.mkdirs()
                val small = shrink(from.readBytes())
                File(Paths.data, "chat_bg_${System.currentTimeMillis()}.jpg").apply { writeBytes(small) }.name
            }.getOrNull()
        } ?: return false
        val was = Graph.prefs.chatBackground
        Graph.prefs.chatBackground = made
        if (was.isNotBlank()) file(was).delete()
        load()
        return true
    }

    /** Back to the plain page: the copy goes too, and the cover returns to its usual value. */
    fun clear() {
        val was = Graph.prefs.chatBackground
        Graph.prefs.chatBackground = ""; Graph.prefs.chatBgDim = "70"
        image = null; name = ""
        if (was.isNotBlank()) file(was).delete()
    }
}

/** Draws [ChatPicture] over the page, cut to fill it, fading in when it was not read yet. */
@Composable
fun Modifier.chatPicture(): Modifier {
    if (Graph.prefs.chatBackground.isBlank()) return this
    LaunchedEffect(Graph.prefs.chatBackground) { ChatPicture.load() }
    val img = ChatPicture.shown
    val seen = animateFloatAsState(if (img != null) 1f else 0f, tween(Mo.SMALL, easing = Mo.Out), label = "chatPicture")
    if (img == null) return this
    val bg = Oc.c.bg
    val cover = ChatPicture.cover(Graph.prefs.chatBgDim) / 100f
    return drawBehind {
        val k = maxOf(size.width / img.width, size.height / img.height)
        val sw = (size.width / k).toInt().coerceIn(1, img.width); val sh = (size.height / k).toInt().coerceIn(1, img.height)
        drawImage(img, IntOffset((img.width - sw) / 2, (img.height - sh) / 2), IntSize(sw, sh), dstSize = IntSize(size.width.toInt(), size.height.toInt()))
        drawRect(bg.copy(alpha = 1f - (1f - cover) * seen.value))
    }
}

/** Settings, Appearance: pick the picture, see how text reads over it, cover it more or less, take it away. */
@Composable
internal fun ChatPictureSettings() {
    val c = Oc.c
    val prefs = Graph.prefs
    val has = prefs.chatBackground.isNotBlank()
    fun failed() { Graph.hub.toasts.tryEmit("This picture can't be opened") }
    Group("Chat background") {
        SettingRow(if (has) "Change the picture" else "Pick a picture", "Behind the messages in every chat", last = !has) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button("Pick", primary = false) {
                    Portal.open(I18n.t("Pick a picture"), folders = false, multiple = false, start = null, onPick = { l ->
                        l.firstOrNull()?.let { p -> Graph.scope.launch { if (!ChatPicture.set(File(p))) failed() } }
                    }, onFail = ::failed)
                }
                if (has) Button("Remove the picture", primary = false) { ChatPicture.clear() }
            }
        }
        if (has) {
            Column(Modifier.fillMaxWidth().background(c.bg).chatPicture().padding(horizontal = 20.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.align(Alignment.End).clip(Oc.round(16.dp)).background(c.userBubble).padding(horizontal = 16.dp, vertical = 10.dp)) { Txt("Can you read this?", size = 15.sp) }
                Txt("If not, dim the picture a bit more.", size = 15.sp)
                Txt("Small grey text looks like this.", size = 13.sp, color = c.textDim)
            }
            val at = ChatPicture.cover(prefs.chatBgDim)
            SettingRow("Dim the chat background", last = true) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CoverSlider(at, Modifier.width(200.dp)) { if (it != at) prefs.chatBgDim = it.toString() }
                    Spacer(Modifier.width(12.dp))
                    Txt("$at%", Modifier.width(36.dp), size = 14.sp, color = c.textDim)
                }
            }
        }
    }
}

@Composable
private fun CoverSlider(value: Int, modifier: Modifier, onChange: (Int) -> Unit) {
    val c = Oc.c
    val change = rememberUpdatedState(onChange)
    val span = ChatPicture.MOST - ChatPicture.LEAST
    fun snap(v: Float) = ((v / ChatPicture.STEP).roundToInt() * ChatPicture.STEP).coerceIn(ChatPicture.LEAST, ChatPicture.MOST)
    val name = I18n.t("Dim the chat background")
    Box(
        modifier.height(32.dp)
            .semantics {
                contentDescription = name
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), ChatPicture.LEAST.toFloat()..ChatPicture.MOST.toFloat(), span / ChatPicture.STEP - 1)
                setProgress { change.value(snap(it)); true }
            }
            .pointerInput(Unit) {
                val r = 8.dp.toPx()
                fun at(x: Float) = snap(ChatPicture.LEAST + ((x - r) / (size.width - 2 * r)).coerceIn(0f, 1f) * span)
                awaitEachGesture {
                    val down = awaitFirstDown(); down.consume(); change.value(at(down.position.x))
                    drag(down.id) { it.consume(); change.value(at(it.position.x)) }
                }
            }
            .drawBehind {
                val r = 8.dp.toPx(); val h = 4.dp.toPx(); val y = size.height / 2
                val x = r + (size.width - 2 * r) * (value - ChatPicture.LEAST) / span
                drawRoundRect(c.border, Offset(0f, y - h / 2), Size(size.width, h), CornerRadius(h))
                drawRoundRect(c.text, Offset(0f, y - h / 2), Size(x, h), CornerRadius(h))
                drawCircle(c.text, r, Offset(x, y))
            },
    )
}
