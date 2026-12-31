package app.kodo.api

import app.kodo.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.withLock
import app.kodo.Graph
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** [broken]: the whole answer, when OpenCode says its settings are wrong. */
class ApiException(val code: Int, message: String, val broken: String? = null) : IOException(message)

/** [have] already says everything [want] does. */
internal fun covers(have: JsonObject, want: JsonObject): Boolean = want.all { (k, v) ->
    val h = have[k]
    if (v is JsonObject && h is JsonObject) covers(h, v) else h == v
}

/** [patch] laid over [base], objects merged key by key, the way OpenCode merges its config. */
internal fun merge(base: JsonObject, patch: JsonObject): JsonObject = JsonObject(base + patch.mapValues { (k, v) ->
    val b = base[k]
    if (v is JsonObject && b is JsonObject) merge(b, v) else v
})

/**
 * REST API client for the local `opencode serve` (OpenCode 1.x) and for OpenCode 2.x, whose server API
 * lives under /api, wraps every answer in { data: ... } and admits prompts asynchronously. The first
 * health check asks /api/info: JSON with a version → 2.x, HTML or an error → 1.x.
 */
class OpenCodeApi(private val prefs: Prefs) {
    /** Our own server, or another computer's when an address is set in Settings → Server. */
    val baseUrl get() = prefs.remoteUrl.trimEnd('/').ifBlank { "http://127.0.0.1:${prefs.serverPort}" }
    private val password get() = if (prefs.remoteUrl.isNotBlank()) prefs.remotePassword else prefs.serverPassword
    private val auth = Credentials.basic("opencode", password)
    private val jsonType = "application/json".toMediaType()

    /** 2.x once we've told the servers apart; false until the first health check. */
    private var v2: Boolean = false
    private var probed = false

    val http: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(okhttp3.Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 32 })
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    /** For everything asked of the server itself: a slow start may load providers for minutes. */
    private val patientHttp by lazy { http.newBuilder().readTimeout(15, TimeUnit.MINUTES).build() }

    /** SSE client: a heartbeat every 10 s, so 30 s of silence means a dropped connection and we reconnect. */
    val streamHttp: OkHttpClient = http.newBuilder().readTimeout(30, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build()

    /** Tells 2.x from 1.x by what /api/info answers. */
    internal suspend fun version2(): Boolean = runCatching {
        if (!probed) {
            probed = true
            val r = http.newCall(request("/api/info").header("Authorization", auth).build()).execute()
            val text = r.body.use { it.string() }
            val obj = OcJson.parseToJsonElement(text) as? JsonObject
            v2 = when {
                r.code == 503 -> true // 2.x answers 503 while it is still booting
                r.isSuccessful && obj?.str("version") != null -> true
                else -> false
            }
        }
        v2
    }.getOrDefault(false)

    /** A query that carries a folder: location[directory] for 2.x, ?directory= for 1.x. */
    private suspend fun dir(d: String?): Map<String, String?> =
        if (version2()) mapOf("location[directory]" to d) else mapOf("directory" to d)

    internal fun request(path: String, query: Map<String, String?> = emptyMap()): Request.Builder {
        val url = (baseUrl + path).toHttpUrl().newBuilder().apply {
            query.forEach { (k, v) -> if (v != null) addQueryParameter(k, v) }
        }.build()
        return Request.Builder().url(url).header("Authorization", auth)
    }

    /** 2.x: every real route lives under /api and answers { data: ... }. */
    private suspend fun apiPath(path: String) = if (version2() || path.startsWith("/api")) path else "/api$path"

    /** Unwraps the { data: ... } envelope 2.x wraps every answer in. */
    private suspend fun unwrap(el: JsonElement?): JsonElement? =
        if (version2() && el is JsonObject) el.obj("data") ?: el else el

    /**
     * Waits for the answer, [limit] ms at most. Giving up (a closed screen, the limit) does not hang up on the
     * server: OpenCode loads providers, config and plugins inside the first request that needs them, and when
     * that request is dropped it remembers "interrupted" as the result. Every model then fails with "All fibers
     * interrupted without error" until a restart, which slow phones hit on their first start. So the server
     * finishes, and the late answer is closed unread. [hangUp]: only for a sign-in you gave up on, nothing loads there.
     */
    private suspend fun Call.await(limit: Long = 90_000, hangUp: Boolean = false): Response =
        kotlinx.coroutines.withTimeoutOrNull(limit) { answer(hangUp) } ?: throw IOException("The server is taking too long to answer")

    /** Waits for the answer and hands it to [block], both off the main thread, then closes it there too. */
    private suspend fun <T> Call.read(limit: Long = 90_000, hangUp: Boolean = false, block: suspend (Response) -> T): T =
        withContext(Dispatchers.IO) { await(limit, hangUp).use { block(it) } }

    private suspend fun Call.answer(hangUp: Boolean): Response = suspendCancellableCoroutine { c ->
        if (hangUp) c.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (c.isActive) c.resumeWithException(e) }
            // closing may read what is left from the network, and whoever gave up is often the main thread: Android
            // closes the app for that (#46)
            override fun onResponse(call: Call, response: Response) { c.resume(response) { _, r, _ -> http.dispatcher.executorService.execute { runCatching { r.close() } } } }
        })
    }

    private suspend fun call(
        method: String,
        path: String,
        query: Map<String, String?> = emptyMap(),
        body: JsonElement? = null,
        limit: Long = 90_000,
    ): JsonElement? {
        val asked = System.currentTimeMillis()
        return try { once(method, path, query, body, limit) } catch (e: ApiException) {
            when {
                // a mistake in OpenCode's settings, and it answers nothing else: repaired, restarted and asked again
                e.broken != null -> if (!Graph.runtime.heal(e.broken, asked)) throw e
                // 499: loading this folder was cut off earlier (another program hung up, a reload) and the failure stuck
                // to it. Only a reload of that folder clears it, so do that and ask again.
                e.code == 499 && method == "GET" -> runCatching { once("POST", "/instance/dispose", query.filterKeys { it == "directory" }, null, 60_000) }
                else -> throw e
            }
            once(method, path, query, body, limit)
        }
    }

    private suspend fun once(method: String, path: String, query: Map<String, String?>, body: JsonElement?, limit: Long): JsonElement? {
        val rb = body?.let { OcJson.encodeToString(JsonElement.serializer(), it).toRequestBody(jsonType) }
            ?: if (method == "GET" || method == "DELETE" && body == null) null else "{}".toRequestBody(jsonType)
        if (Graph.prefs.remoteUrl.isBlank()) Graph.runtime.whenUp()
        val p = apiPath(path)
        val req = request(p, query).method(method, rb).build()
        return patientHttp.newCall(req).read(limit) { r ->
            if (!r.isSuccessful) {
                val text = r.body.string()
                throw ApiException(r.code, errorText(text, r.code), text.takeIf { "ConfigInvalidError" in it || "ConfigJsonError" in it })
            }
            withContext(Dispatchers.IO) { runCatching { SlimJson(r.body.charStream()).parse() }.getOrNull() }.let { unwrap(it) }
        }
    }

    private fun errorText(body: String, code: Int): String {
        val o = runCatching { OcJson.parseToJsonElement(body) as? JsonObject }.getOrNull()
        // 2.x errors: { "_tag": "...", "message": "..." }, InvalidRequestError { data: { issues: [{path}] } },
        // or the plain message fields 1.x uses
        val msg = o?.str("message") ?: (o?.obj("data"))?.str("message") ?: (o?.arr("error")?.firstOrNull() as? JsonObject)?.str("message") ?: o?.str("_tag")
        return msg ?: "HTTP $code" + body.take(200).let { if (it.isBlank()) "" else ": $it" }
    }

    // ---------- server ----------

    /** For readiness polling: a short timeout so a stuck request doesn't delay the next try. */
    private val healthHttp by lazy { http.newBuilder().callTimeout(2, TimeUnit.SECONDS).build() }

    /** The server's version; null while it is still booting (2.x answers 503 until it is ready). */
    suspend fun healthVersionOrThrow(): String? = runCatching {
        if (version2()) {
            val r = healthHttp.newCall(request("/api/info").header("Authorization", auth).build()).execute()
            val text = r.body.use { it.string() }
            if (!r.isSuccessful) throw IOException("health ${r.code}")
            (OcJson.parseToJsonElement(text) as? JsonObject)?.str("version") ?: throw IOException("health 200 but no version")
        } else {
            val r = healthHttp.newCall(request("/global/health").build()).execute()
            val text = r.body.use { it.string() }
            if (!r.isSuccessful) throw ApiException(r.code, "health ${r.code}")
            (OcJson.parseToJsonElement(text) as? JsonObject)?.takeIf { it.bool("healthy") == true }?.str("version")
        }
    }.getOrNull()

    /** Checks another server before switching to it: does it answer and does the password fit. null means fine, otherwise the reason. */
    suspend fun reachable(url: String, password: String): String? = try {
        val req = Request.Builder().url("$url/api/info").header("Authorization", Credentials.basic("opencode", password)).build()
        healthHttp.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).build().newCall(req).read { r ->
            when {
                r.code == 401 -> "Wrong password"
                !r.isSuccessful -> "Server answered ${r.code}"
                else -> null
            }
        }
    } catch (e: Exception) {
        if (e.message == "Wrong password" || e.message?.startsWith("Server answered") == true) e.message
        else "Not reachable. Is it on, on the same network, and is `opencode serve` running?"
    }

    suspend fun healthVersion(): String? = try {
        if (version2()) (call("GET", "/api/info") as? JsonObject)?.str("version") else
            (call("GET", "/global/health") as? JsonObject)?.takeIf { it.bool("healthy") == true }?.str("version")
    } catch (_: Exception) {
        null
    }

    /** Checks a remote server's address and password before saving; returns the OpenCode version or throws with the reason. */
    suspend fun probe(url: String, password: String): String {
        val req = Request.Builder().url(url.trimEnd('/') + "/api/info").header("Authorization", Credentials.basic("opencode", password)).build()
        return http.newCall(req).read { r ->
            val text = withContext(Dispatchers.IO) { r.body.string() }
            when {
                r.code == 401 -> throw ApiException(401, "Wrong password")
                !r.isSuccessful -> throw ApiException(r.code, "Server answered ${r.code}")
                else -> (runCatching { OcJson.parseToJsonElement(text) as? JsonObject }.getOrNull())?.str("version") ?: "unknown"
            }
        }
    }

    // ---------- sessions ----------

    /** [roots]: chats only, without the helper sessions their agents started (those count toward [limit] otherwise). */
    suspend fun listSessions(directory: String? = null, limit: Int = 300, search: String? = null, roots: Boolean = false): List<Session> = runCatching {
        val el = unwrap(call("GET", "/session", dir(directory) + mapOf("limit" to limit.toString(), "search" to search, "roots" to if (roots) "true" else null))) ?: JsonArray(emptyList())
        val arr = (el as? JsonArray) ?: JsonArray(emptyList())
        OcJson.decodeFromJsonElement(ListSerializer(Session.serializer()), el).mapIndexed { i, s ->
            var fixed = s
            val raw = arr.getOrNull(i) as? JsonObject
            val d = raw?.obj("location")?.str("directory") ?: raw?.str("directory")
            if (d != null && d.isNotBlank()) fixed = fixed.copy(directory = d)
            val created = raw?.long("created") ?: fixed.time.created
            val updated = raw?.long("updated") ?: fixed.time.updated
            if (created != 0L || updated != 0L) fixed = fixed.copy(time = TimeInfo(created = created, updated = updated))
            fixed
        }
    }.getOrDefault(emptyList())

    suspend fun createSession(directory: String, title: String? = null, permission: JsonArray? = null): Session {
        val body = buildJsonObject {
            putJsonObject("location") { put("directory", directory) }
            title?.let { put("title", it) }
            permission?.let { put("permission", it) }
        }
        return OcJson.decodeFromJsonElement(Session.serializer(), unwrap(call("POST", "/session", dir(directory), body))!!)
            .copy(directory = directory)
    }

    suspend fun getSession(id: String, directory: String?): Session =
        OcJson.decodeFromJsonElement(Session.serializer(), unwrap(call("GET", "/session/$id", dir(directory)))!!)

    suspend fun renameSession(id: String, directory: String?, title: String) {
        call("PATCH", "/session/$id", dir(directory), buildJsonObject { put("title", title) })
    }

    suspend fun archiveSession(id: String, directory: String?) {
        call("PATCH", "/session/$id", dir(directory), buildJsonObject { putJsonObject("time") { put("archived", System.currentTimeMillis()) } })
    }

    suspend fun setSessionPermission(id: String, directory: String?, rules: JsonArray) {
        call("PATCH", "/session/$id", dir(directory), buildJsonObject { put("permission", rules) })
    }

    suspend fun deleteSession(id: String, directory: String?) { call("DELETE", "/session/$id", dir(directory)) }

    suspend fun forkSession(id: String, directory: String?, messageID: String?): Session =
        OcJson.decodeFromJsonElement(
            Session.serializer(),
            unwrap(call("POST", "/session/$id/fork", dir(directory), buildJsonObject { messageID?.let { put("messageID", it) } }))!!,
        )

    suspend fun summarize(id: String, directory: String?, providerID: String, modelID: String) {
        call("POST", "/session/$id/summarize", dir(directory), buildJsonObject { put("providerID", providerID); put("modelID", modelID) }, limit = 15 * 60_000L)
    }

    suspend fun deleteMessage(id: String, directory: String?, messageID: String) { call("DELETE", "/session/$id/message/$messageID", dir(directory)) }

    suspend fun abort(id: String, directory: String?) { call("POST", "/session/$id/interrupt", dir(directory)) }

    suspend fun revert(id: String, directory: String?, messageID: String) {
        call("POST", "/session/$id/revert", dir(directory), buildJsonObject { put("messageID", messageID) })
    }

    suspend fun unrevert(id: String, directory: String?) { call("POST", "/session/$id/unrevert", dir(directory)) }

    suspend fun statuses(directory: String?): Map<String, JsonObject> = runCatching {
        val v2 = version2()
        val el = unwrap(call("GET", if (v2) "/session/active" else "/session/status", dir(directory))) as? JsonObject
        el?.mapNotNull { (k, v) ->
            val st = v as? JsonObject ?: return@mapNotNull null
            // 2.x: { sessionID, status: { type, message? } } -> the type goes to the top level
            val out = if (v2) JsonObject(st + ("type" to JsonPrimitive(st.obj("status")?.str("type") ?: "idle"))) else st
            k to out
        }?.toMap().orEmpty()
    }.getOrDefault(emptyMap())

    suspend fun messages(id: String, directory: String?, limit: Int = 300): List<MessageWithParts> =
        parseMessages(unwrap(call("GET", "/session/$id/message", dir(directory) + mapOf("limit" to limit.toString())) ?: JsonArray(emptyList()))!!)

    suspend fun todos(id: String, directory: String?): JsonArray =
        unwrap(call("GET", "/session/$id/todo", dir(directory))) as? JsonArray ?: JsonArray(emptyList())

    suspend fun diff(id: String, directory: String?): JsonArray =
        unwrap(call("GET", "/session/$id/diff", dir(directory))) as? JsonArray ?: JsonArray(emptyList())

    /** [parts] are ready-made parts: text and files (images as data: URLs). */
    suspend fun promptAsync(
        id: String,
        directory: String?,
        parts: JsonArray,
        providerID: String?,
        modelID: String?,
        agent: String?,
        variant: String?,
        system: String? = null,
    ) {
        val partObjs = parts.mapNotNull { it as? JsonObject }
        val textParts = partObjs.filter { it.str("type") == "text" }.mapNotNull { it.str("text")?.takeIf { t -> t.isNotBlank() } }.joinToString("\n")
        val fileParts = partObjs.filter { it.str("type") == "file" }.mapNotNull { p ->
            p.str("url")?.takeIf { it.isNotBlank() }?.let { url ->
                buildJsonObject {
                    put("url", url)
                    p.str("filename")?.let { put("name", it) }
                    p.str("mime")?.let { put("mime", it) }
                }
            }
        }
        val body = buildJsonObject {
            if (textParts.isNotBlank()) put("text", textParts)
            if (fileParts.isNotEmpty()) putJsonArray("files") { fileParts.forEach { add(it) } }
            if (!providerID.isNullOrBlank() && !modelID.isNullOrBlank()) {
                putJsonObject("model") { put("providerID", providerID); put("modelID", modelID) }
            }
            if (!agent.isNullOrBlank()) put("agent", agent)
            if (!variant.isNullOrBlank()) put("variant", variant)
            if (!system.isNullOrBlank()) put("system", system)
        }
        // the server answers "admitted" and only then loads what the message needs; when that fails nobody hears of it.
        // So the folder is loaded first, and no reload of the settings gets between the two.
        reload.withLock {
            if (prefs.remoteUrl.isBlank()) connectedProviders(directory)
            lastPrompt = System.currentTimeMillis()
            call("POST", "/session/$id/prompt", dir(directory), body)
        }
    }

    /** Held while the server rereads its settings and while a message is being handed over: a reload in between ends the reply. */
    private val reload = kotlinx.coroutines.sync.Mutex()
    @Volatile private var lastPrompt = 0L

    /** A reply is running (or was asked for a moment ago, before its status arrived): a reload would cut it off. */
    val busy get() = System.currentTimeMillis() - lastPrompt < 3_000 || Graph.hub.statuses.isNotEmpty()

    /** Forgets what the server loaded for [directory], for a reply that failed because loading was cut off. */
    suspend fun disposeInstance(directory: String?) = reload.withLock { call("POST", "/instance/dispose", dir(directory)); Unit }

    /** A slash command (/init, /review, a skill…): the server expands it and runs it in the session. */
    suspend fun command(id: String, directory: String?, command: String, arguments: String, providerID: String?, modelID: String?, agent: String?) {
        call("POST", "/session/$id/command", dir(directory), buildJsonObject {
            put("command", command); put("arguments", arguments)
            if (!agent.isNullOrBlank()) put("agent", agent)
            if (!providerID.isNullOrBlank() && !modelID.isNullOrBlank()) put("model", "$providerID/$modelID")
        })
    }

    // ---------- permissions and questions ----------

    suspend fun permissions(directory: String?): List<PermissionReq> =
        if (runCatching { version2() }.getOrDefault(false)) emptyList() else
            (call("GET", "/permission", dir(directory)) as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::parsePermission) }

    suspend fun replyPermission(directory: String?, requestId: String, sessionId: String?, reply: String) {
        val path = if (sessionId != null) "/session/$sessionId/permission/$requestId/reply" else "/permission/$requestId/reply"
        call("POST", path, dir(directory), buildJsonObject { put("decision", reply) })
    }

    suspend fun questions(directory: String?): List<QuestionReq> =
        if (runCatching { version2() }.getOrDefault(false)) emptyList() else
            (call("GET", "/question", dir(directory)) as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::parseQuestion) }

    suspend fun replyQuestion(requestId: String, directory: String?, answers: List<List<String>>) {
        call("POST", "/form/$requestId/reply", dir(directory), buildJsonObject {
            putJsonObject("answer") { answers.flatten().forEachIndexed { i, v -> put("a$i", v) } }
        })
    }

    suspend fun rejectQuestion(requestId: String, directory: String?) { call("DELETE", "/form/$requestId", dir(directory)) }

    // ---------- providers and models ----------

    /** The first call after a start loads the providers, minutes on a weak phone, hence the long limit. */
    suspend fun connectedProviders(directory: String? = null): ProvidersResponse {
        if (runCatching { version2() }.getOrDefault(false)) return providersV2(directory)
        return OcJson.decodeFromJsonElement(ProvidersResponse.serializer(), call("GET", "/config/providers", dir(directory), limit = 5 * 60_000L) ?: throw IOException("Empty answer from the server"))
    }

    /** 2.x: providers from /api/provider, their models from /api/model, the default model from /api/model/default. */
    private suspend fun providersV2(directory: String?): ProvidersResponse {
        val q = dir(directory)
        val prov = call("GET", "/provider", q) as? JsonArray ?: JsonArray(emptyList())
        val models = (call("GET", "/model", q) as? JsonArray ?: JsonArray(emptyList())).mapNotNull { it as? JsonObject }
        val byProvider = models.groupBy { it.str("providerID") ?: it.str("provider") ?: "" }
        val providers = prov.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            ProviderInfo(
                id = o.str("id") ?: "",
                name = o.str("name") ?: o.str("id") ?: "",
                env = o.arr("env")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty(),
                models = (byProvider[o.str("id") ?: ""] ?: emptyList()).associate { m ->
                    (m.str("id") ?: "") to OcJson.decodeFromJsonElement(ModelInfo.serializer(), m)
                },
            )
        }
        val default = call("GET", "/model/default", q) as? JsonObject
        val defaults = buildMap {
            default?.str("providerID")?.let { put(it, default.str("modelID") ?: "") }
        }
        return ProvidersResponse(providers, defaults)
    }

    suspend fun allProviders(): AllProvidersResponse =
        OcJson.decodeFromJsonElement(AllProvidersResponse.serializer(), unwrap(call("GET", "/provider", limit = 5 * 60_000L)) ?: throw IOException("Empty answer from the server"))

    suspend fun providerAuthMethods(): Map<String, List<AuthMethod>> =
        OcJson.decodeFromJsonElement(
            MapSerializer(String.serializer(), ListSerializer(AuthMethod.serializer())),
            call("GET", "/provider/auth") ?: JsonObject(emptyMap()),
        )

    suspend fun setApiKey(providerId: String, key: String) {
        call("PUT", "/auth/$providerId", body = buildJsonObject { put("type", "api"); put("key", key) })
    }

    suspend fun removeAuth(providerId: String) { call("DELETE", "/auth/$providerId") }

    /** Returns the sign-in link and a hint; method is an index from [providerAuthMethods]. */
    suspend fun oauthAuthorize(providerId: String, method: Int, inputs: Map<String, String> = emptyMap()): JsonObject =
        call("POST", "/provider/$providerId/oauth/authorize", body = buildJsonObject {
            put("method", method)
            if (inputs.isNotEmpty()) putJsonObject("inputs") { inputs.forEach { (k, v) -> put(k, v) } }
        }) as? JsonObject ?: JsonObject(emptyMap())

    /** Device-code sign-in waits for the user to confirm in the browser, hence the long timeout. */
    private val longHttp by lazy { http.newBuilder().readTimeout(10, TimeUnit.MINUTES).callTimeout(0, TimeUnit.MILLISECONDS).build() }

    suspend fun oauthCallback(providerId: String, method: Int, code: String?) {
        val body = OcJson.encodeToString(JsonElement.serializer(), buildJsonObject { put("method", method); code?.let { put("code", it) } }).toRequestBody(jsonType)
        val req = request("/provider/$providerId/oauth/callback").post(body).build()
        longHttp.newCall(req).read(10 * 60_000L, hangUp = true) { r ->
            val text = withContext(Dispatchers.IO) { r.body.string() }
            if (!r.isSuccessful) throw ApiException(r.code, errorText(text, r.code))
        }
    }

    /** After keys change, instances must be recreated to see the new providers. */
    suspend fun disposeAll() = reload.withLock { call("POST", "/global/dispose"); Unit }

    // ---------- config, agents, MCP ----------

    suspend fun config(): JsonObject = unwrap(call("GET", "/config")) as? JsonObject ?: JsonObject(emptyMap())

    /** Global config (~/.config/opencode): the server writes the file itself and applies changes without a restart. */
    suspend fun patchGlobalConfig(patch: JsonObject): JsonObject = reload.withLock { patchLocked(patch) }

    private suspend fun patchLocked(patch: JsonObject): JsonObject {
        val cfgPath = if (runCatching { version2() }.getOrDefault(false)) "/config" else "/global/config"
        val now = runCatching { call("GET", cfgPath) as? JsonObject }.getOrNull()
        // already so: writing it again would only make the server reload
        if (now != null && covers(now, patch)) return now
        val r = call("PATCH", cfgPath, body = patch) as? JsonObject ?: JsonObject(emptyMap())
        // the server answers first and reloads in the background, and a message sent right after died in it:
        // this waits until the reload is over
        runCatching { call("POST", "/global/dispose") }
        runCatching { call("GET", "/config"); Graph.runtime.settingsWork() }
        return r
    }

    /** The same, but not under a running reply: waits until the chats are quiet (ten minutes at most, then it is left out). */
    suspend fun patchWhenQuiet(patch: JsonObject): Boolean {
        val until = System.currentTimeMillis() + 600_000
        while (System.currentTimeMillis() < until) {
            if (busy) { kotlinx.coroutines.delay(1_000); continue }
            // looked at again under the lock: a message may have gone out in between
            reload.withLock { if (!busy) return runCatching { patchLocked(patch) }.isSuccess }
        }
        return false
    }

    suspend fun patchConfig(patch: JsonObject): JsonObject = call("PATCH", "/config", body = patch) as? JsonObject ?: JsonObject(emptyMap())

    suspend fun agents(): List<AgentInfo> =
        OcJson.decodeFromJsonElement(ListSerializer(AgentInfo.serializer()), unwrap(call("GET", "/agent")) ?: JsonArray(emptyList()))

    suspend fun commands(): List<NamedItem> =
        OcJson.decodeFromJsonElement(ListSerializer(NamedItem.serializer()), unwrap(call("GET", "/command")) ?: JsonArray(emptyList()))

    suspend fun skills(): List<NamedItem> =
        OcJson.decodeFromJsonElement(ListSerializer(NamedItem.serializer()), call("GET", "/skill") ?: JsonArray(emptyList()))

    /** Tools the server gives the model (built-in and MCP), with descriptions and parameter schemas. */
    suspend fun tools(providerId: String, modelId: String, directory: String?): JsonArray =
        unwrap(call("GET", "/experimental/tool", mapOf("provider" to providerId, "model" to modelId, "directory" to directory))) as? JsonArray ?: JsonArray(emptyList())

    suspend fun mcpStatus(): JsonObject = unwrap(call("GET", "/mcp")) as? JsonObject ?: JsonObject(emptyMap())

    suspend fun mcpConnect(name: String) { call("POST", "/mcp/$name/connect") }
    suspend fun mcpDisconnect(name: String) { call("POST", "/mcp/$name/disconnect") }

    suspend fun mcpAdd(name: String, config: JsonObject) {
        call("POST", "/mcp", body = buildJsonObject { put("name", name); put("config", config) })
    }

    /** The server's default working directory (for a remote device, where the app has no projects of its own). */
    suspend fun serverDirectory(): String? = (unwrap(call("GET", "/path")) as? JsonObject)?.str("directory")

    suspend fun projects(): JsonArray = unwrap(call("GET", "/project")) as? JsonArray ?: JsonArray(emptyList())

    suspend fun findFiles(query: String, directory: String?): List<String> =
        (unwrap(call("GET", "/find/file", dir(directory) + mapOf("query" to query, "limit" to "20"))) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }

    private fun JsonArray?.orEmpty() = this ?: JsonArray(emptyList())
}
