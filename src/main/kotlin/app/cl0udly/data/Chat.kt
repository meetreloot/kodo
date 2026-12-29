package app.cl0udly.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.cl0udly.api.MessageInfo
import app.cl0udly.api.OcJson
import app.cl0udly.api.OpenCodeApi
import app.cl0udly.api.TimeInfo
import app.cl0udly.api.Part
import app.cl0udly.api.arr
import app.cl0udly.api.obj
import app.cl0udly.api.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** [key] is the list key: the server's copy of our message keeps the draft's, so the bubble stays put. */
class ChatMessage(val id: String, info: MessageInfo, val key: String = id) {
    var info by mutableStateOf(info)
    val parts = mutableStateListOf<Part>()

    fun upsertPart(p: Part) {
        val i = parts.indexOfFirst { it.id == p.id }
        if (i >= 0) { parts[i] = p; return }
        // the draft's text and pictures stand in until the server's parts come; each takes its stand-in's place.
        // A picture keeps showing the local copy, which is already loaded, so it does not blink.
        val stand = parts.indexOfFirst { it.id.startsWith("zzzz-local-") && it.type == p.type && p.raw.str("synthetic") != "true" }
        if (stand < 0) { parts.add(p); return }
        val preview = parts[stand].raw.str("url")
        parts[stand] = if (p.type == "file" && preview != null) Part(JsonObject(p.raw + ("preview" to JsonPrimitive(preview)))) else p
    }
}

data class Todo(val content: String, val status: String, val priority: String)

/** State of an open chat. All changes come from the main thread (SSE events and loading). */
class Chat(val id: String, private val api: OpenCodeApi) {
    var directory: String? = null
    val messages = mutableStateListOf<ChatMessage>()
    var loading by mutableStateOf(true)
    var loadError by mutableStateOf<String?>(null)
    var todos by mutableStateOf<List<Todo>>(emptyList())
    /** Messages that came with the initial load: they need no appear animation. */
    val initialIds = HashSet<String>()
    var live = false

    /** Shows a sent message right away, before the server confirms it. */
    fun addLocalUser(text: String, files: List<JsonObject> = emptyList()): String {
        val id = "zzzz-local-" + System.nanoTime()
        val raw = kotlinx.serialization.json.buildJsonObject {
            put("id", kotlinx.serialization.json.JsonPrimitive("$id-p")); put("messageID", kotlinx.serialization.json.JsonPrimitive(id))
            put("type", kotlinx.serialization.json.JsonPrimitive("text")); put("text", kotlinx.serialization.json.JsonPrimitive(text))
        }
        val m = ChatMessage(id, MessageInfo(id = id, sessionID = this.id, role = "user", time = TimeInfo(created = System.currentTimeMillis())))
        m.parts.add(Part(raw))
        files.forEachIndexed { i, f -> m.parts.add(Part(kotlinx.serialization.json.JsonObject(f + mapOf("id" to kotlinx.serialization.json.JsonPrimitive("$id-f$i"), "messageID" to kotlinx.serialization.json.JsonPrimitive(id))))) }
        messages.add(m)
        return id
    }

    /** Messages taken back (edited, sent again): the server lists them until the next one arrives, and showing them doubled it. */
    private val gone = HashSet<String>()

    fun takeBack(ids: Collection<String>) { gone.addAll(ids); messages.removeAll { it.id in gone } }

    /** An undo was undone: everything the server has shows again. */
    fun bringBack() = gone.clear()

    fun dropLocal(id: String) { messages.removeAll { it.id == id } }

    fun truncateFrom(messageId: String) { takeBack(messages.filter { it.id >= messageId && !it.id.startsWith("zzzz-local-") }.map { it.id }); messages.removeAll { it.id >= messageId } }

    suspend fun load() {
        if (messages.isEmpty()) loading = true
        try {
            val asked = System.currentTimeMillis()
            val list = api.messages(id, directory, 400)
            // what is on the screen now, read after the wait: replies went on growing while the list was on its way
            flushDeltas()
            val shown = messages.associateBy { it.id }
            val fresh = list.filter { it.info.id !in gone }.map { m -> merged(m, shown[m.info.id]) }
            val locals = messages.filter { it.id.startsWith("zzzz-local-") }
            // messages the events brought while the list was on its way: the list may be older than them, and
            // dropping them lost a just-sent message's parts
            val ids = fresh.mapTo(HashSet()) { it.id }
            val newer = messages.filter { !it.id.startsWith("zzzz-local-") && it.id !in ids && (it.info.time.created == 0L || it.info.time.created >= asked - 60_000) }
            messages.clear()
            messages.addAll(fresh)
            newer.forEach { insert(it) }
            // a message we showed right away and the server hasn't returned yet must not blink and vanish
            locals.forEach { l -> if (fresh.none { it.info.isUser && it.says(l.parts.firstOrNull()?.text.orEmpty()) && (it.info.time.created >= l.info.time.created - 5000) }) messages.add(l) }
            initialIds.clear(); initialIds.addAll(fresh.map { it.id })
            live = true
            loadError = null
            runCatching { api.todos(id, directory) }.getOrNull()?.let { todos = parseTodos(it) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message ?: "Could not load the chat"
        } finally {
            loading = false
        }
    }

    /**
     * The server's copy of a message that is already on the screen. It keeps its place in the list and the text that
     * came in as events: the server writes a reply down only when a piece of it ends, so its copy of one still being
     * written is older, and taking it cut the beginning off.
     */
    private fun merged(m: app.cl0udly.api.MessageWithParts, old: ChatMessage?): ChatMessage {
        val n = ChatMessage(m.info.id, m.info, old?.key ?: m.info.id)
        n.parts.addAll(m.parts)
        if (old == null || m.info.isUser || m.info.time.completed != null) return n
        old.parts.forEach { p ->
            val i = n.parts.indexOfFirst { it.id == p.id }
            // part ids grow over time, like the messages' own
            if (i < 0) { if (p.type == "text" || p.type == "reasoning") n.parts.add(n.parts.indexOfFirst { it.id > p.id }.let { if (it < 0) n.parts.size else it }, p) }
            else if (p.text.length > n.parts[i].text.length && p.text.startsWith(n.parts[i].text)) n.parts[i] = p
        }
        return n
    }

    private val pending = LinkedHashMap<Pair<String, String>, StringBuilder>()
    private var flushQueued = false
    private val flusher = javax.swing.Timer(24) { flushQueued = false; flushDeltas() }.apply { isRepeats = false }

    private fun flushDeltas() {
        if (pending.isEmpty()) return
        for ((key, sb) in pending) {
            val m = find(key.first) ?: continue
            val i = m.parts.indexOfFirst { it.id == key.second }
            if (i >= 0) m.parts[i] = m.parts[i].withText(m.parts[i].text + sb)
        }
        pending.clear()
    }

    fun onEvent(type: String, props: JsonObject) {
        // a late word about a message that was taken back must not put it on the screen again
        if (type == "message.updated" && props.obj("info")?.str("id") in gone) return
        if (type == "message.part.updated" && props.obj("part")?.str("messageID") in gone) return
        // any other part event must see the text accumulated so far
        if (type != "message.part.delta") flushDeltas()
        when (type) {
            "message.updated" -> {
                val info = props.obj("info")?.let { runCatching { OcJson.decodeFromJsonElement(MessageInfo.serializer(), it) }.getOrNull() } ?: return
                val m = find(info.id)
                if (m != null) {
                    m.info = info
                    if (info.role == "user") messages.removeAll { it.id.startsWith("zzzz-local-") }
                } else {
                    // the real user message replaces the "local" one (the one we showed right away): same list key,
                    // and the draft's parts until the server sends its own, so the bubble neither empties nor jumps
                    val local = if (info.role == "user") messages.firstOrNull { it.id.startsWith("zzzz-local-") } else null
                    if (info.role == "user") messages.removeAll { it.id.startsWith("zzzz-local-") }
                    insert(ChatMessage(info.id, info, local?.key ?: info.id).also { real -> local?.parts?.let { real.parts.addAll(it) } })
                }
            }
            "message.removed" -> props.str("messageID")?.let { mid -> messages.removeAll { it.id == mid } }
            "message.part.updated" -> {
                val part = props.obj("part")?.let(::Part) ?: return
                // a part can come before its message. A reply always opens with its step-start, so a message whose first
                // part is text or a file is one of ours: it takes the draft's place instead of showing as a reply
                // that repeats what you sent, pictures and all
                val m = find(part.messageID) ?: run {
                    if (part.type == "text" || part.type == "file") {
                        val local = messages.firstOrNull { it.id.startsWith("zzzz-local-") }
                        messages.removeAll { it.id.startsWith("zzzz-local-") }
                        val info = MessageInfo(id = part.messageID, sessionID = id, role = "user", time = local?.info?.time ?: TimeInfo(created = System.currentTimeMillis()))
                        insert(ChatMessage(part.messageID, info, local?.key ?: part.messageID).also { real -> local?.parts?.let { real.parts.addAll(it) } })
                    } else insert(ChatMessage(part.messageID, MessageInfo(id = part.messageID, sessionID = id, role = "assistant")))
                }
                m.upsertPart(part)
            }
            "message.part.delta" -> {
                if (props.str("field") != "text") return
                val mid = props.str("messageID") ?: return
                val pid = props.str("partID") ?: return
                // Tokens arrive dozens per second: buffer them and apply at most once per frame.
                pending.getOrPut(mid to pid) { StringBuilder() }.append(props.str("delta") ?: "")
                if (!flushQueued) { flushQueued = true; flusher.restart() }
            }
            "message.part.removed" -> {
                val m = find(props.str("messageID") ?: return) ?: return
                val pid = props.str("partID")
                m.parts.removeAll { it.id == pid }
            }
            "todo.updated" -> props.arr("todos")?.let { todos = parseTodos(it) }
        }
    }

    private fun find(mid: String) = messages.firstOrNull { it.id == mid }

    /** Message ids grow over time, so the order is lexicographic. */
    private fun insert(m: ChatMessage): ChatMessage {
        var i = messages.size
        while (i > 0 && messages[i - 1].id > m.id) i--
        messages.add(i, m)
        return m
    }

    private fun parseTodos(a: kotlinx.serialization.json.JsonArray) = a.mapNotNull {
        val o = it as? JsonObject ?: return@mapNotNull null
        Todo(o.str("content") ?: "", o.str("status") ?: "pending", o.str("priority") ?: "medium")
    }
}

/** This message of yours is that text; the files and hidden notes sent with it don't count. */
internal fun List<Part>.say(text: String) = text.isNotBlank() && any { it.type == "text" && it.text.trim() == text.trim() }
internal fun ChatMessage.says(text: String) = parts.toList().say(text)

/**
 * Your last message when it is [text] and nothing came of it, with the empty or failed replies after it: what has to go
 * before the same text is sent again. Empty when the agent already did something, or when it is another message.
 */
internal fun unanswered(list: List<app.cl0udly.api.MessageWithParts>, text: String): List<String> {
    val at = list.indexOfLast { it.info.isUser }
    if (at < 0 || !list[at].parts.say(text)) return emptyList()
    val after = list.drop(at + 1)
    if (after.any { m -> m.parts.any { it.type == "tool" || (it.type == "text" || it.type == "reasoning") && it.text.isNotBlank() } }) return emptyList()
    return (after.reversed() + list[at]).map { it.info.id }
}
