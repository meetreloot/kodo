package app.kodo.api

import app.kodo.Graph
import app.kodo.runtime.RuntimeController
import app.kodo.runtime.RuntimeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** One global SSE connection to `/global/event`: events of all projects and sessions. */
class EventHub(private val api: OpenCodeApi, private val runtime: RuntimeController) {
    data class Event(val directory: String?, val type: String, val props: JsonObject)

    val events = MutableSharedFlow<Event>(extraBufferCapacity = 1024)
    val connected = MutableStateFlow(false)
    /** Grows on every (re)connect: subscribers must reload their state. */
    val generation = MutableStateFlow(0)

    fun start(scope: CoroutineScope) {
        scope.launch {
            // Connect to the local server when it runs, or to the selected remote device.
            combine(runtime.state, Graph.remote) { s, d -> if (d.isNotEmpty()) "remote:$d" else if (s is RuntimeState.Running) "local" else "" }
                .distinctUntilChanged()
                .collectLatest { target ->
                    if (target.isNotEmpty()) connectLoop() else connected.value = false
                }
        }
    }

    private suspend fun connectLoop() {
        var backoff = 500L
        while (currentCoroutineContext().isActive) {
            try {
                withContext(Dispatchers.IO) { stream { backoff = 500L } }
            } catch (_: Exception) { }
            connected.value = false
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(8000)
        }
    }

    /** /api/event for OpenCode 2.x, /global/event for 1.x. */
    private suspend fun eventsPath() = if (runCatching { api.version2() }.getOrDefault(false)) "/api/event" else "/global/event"

    private suspend fun stream(onOpen: () -> Unit) {
        val call = api.streamHttp.newCall(api.request(eventsPath()).header("Accept", "text/event-stream").build())
        val handle = currentCoroutineContext().job.invokeOnCompletion { call.cancel() }
        try {
            call.execute().use { r ->
                if (!r.isSuccessful) return
                onOpen()
                connected.value = true
                generation.value++
                val src = r.body.source()
                val data = StringBuilder()
                while (true) {
                    val line = src.readUtf8Line() ?: break
                    if (line.isEmpty()) {
                        if (data.isNotEmpty()) { dispatch(data.toString()); data.setLength(0) }
                    } else if (line.startsWith("data:")) {
                        data.append(line.removePrefix("data:").removePrefix(" "))
                    }
                }
            }
        } finally { handle.dispose() }
    }

    /** Waits when the app can't keep up: dropped events left chats "working" for good. */
    private suspend fun dispatch(json: String) {
        val o = runCatching { (if (json.length > 400_000) SlimJson(json.reader()).parse() else OcJson.parseToJsonElement(json)) as? JsonObject }.getOrNull() ?: return
        // 2.x sends the event itself ({ type, data }); 1.x wraps it ({ payload: { type, properties } })
        val payload = o.obj("payload") ?: o
        val type = payload.str("type") ?: return
        val directory = o.str("directory") ?: o.obj("location")?.str("directory") ?: payload.str("directory") ?: payload.obj("location")?.str("directory")
        val properties = payload.obj("data") ?: payload.obj("properties") ?: JsonObject(emptyMap())
        events.emit(Event(directory, type, properties))
    }
}
