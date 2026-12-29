package app.cl0udly.data

import app.cl0udly.Graph
import app.cl0udly.api.OcJson
import app.cl0udly.api.ProviderInfo
import app.cl0udly.api.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * The free models OpenCode really serves today. The server takes its list from a catalog that comes with it and can be
 * weeks old until it is fetched anew: models switched off since then stayed in the menu, and a message to one was
 * retried for good ("Model is unavailable"). The phone has the same.
 */
object ZenLive {
    private const val URL = "https://opencode.ai/zen/v1/models"
    private const val FRESH = 6 * 60 * 60 * 1000L
    @Volatile private var live: Set<String> = emptySet()
    @Volatile private var at = 0L

    fun ids(json: String): Set<String> = runCatching {
        ((OcJson.parseToJsonElement(json) as JsonObject)["data"] as JsonArray).mapNotNull { (it as? JsonObject)?.str("id") }.toSet()
    }.getOrDefault(emptySet())

    /** Without the free models that are gone. Nothing known, or nothing would be left: the list as it is. */
    fun prune(list: List<ProviderInfo>, live: Set<String> = this.live): List<ProviderInfo> = if (live.isEmpty()) list else list.map { p ->
        if (p.id != "opencode") return@map p
        val left = p.models.filter { (id, _) -> !(id.endsWith("-free") && id !in live) }
        if (left.isEmpty() || left.size == p.models.size) p else p.copy(models = left)
    }

    /** Asks OpenCode in the background; [changed] when the answer is new. */
    fun refresh(changed: suspend () -> Unit) {
        val now = System.currentTimeMillis()
        if (now - at < FRESH) return
        at = now
        Graph.scope.launch {
            val got = withContext(Dispatchers.IO) { runCatching { Graph.api.http.newCall(okhttp3.Request.Builder().url(URL).build()).execute().use { ids(it.body.string()) } }.getOrDefault(emptySet()) }
            // no network yet: again with the next refresh
            if (got.isEmpty()) { at = 0L; return@launch }
            if (got != live) { live = got; changed() }
        }
    }
}
