package se.stegvis.assistant

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject

class Model(val slug: String, val label: String)

class Account(
    val id: String, val subject: String, val email: String, val identityToken: String = "",
    val access: String = "", val refresh: String = "", val expires: Long = 0,
    val scopes: String = "", val model: String = ""
) {
    val permitted get() = DIRECT in scopes.split(" ")
    val ready get() = permitted && access.isNotBlank() && model.isNotBlank()
    fun signedOut() = Account(id, subject, email)
    fun choose(slug: String) = Account(id, subject, email, identityToken, access, refresh, expires, scopes, slug)
    fun withTokens(json: JSONObject, address: String = email, initial: Boolean = false): Account {
        require(json.getString("token_type").equals("Bearer", true))
        val ttl = json.getLong("expires_in")
        val token = json.getString("access_token")
        val newScopes = if (initial) json.getString("scope") else json.optString("scope", scopes)
        val newRefresh = json.optString("refresh_token")
        require(ttl in 1..86400 && token.isNotBlank() &&
            ("offline_access" !in newScopes.split(" ") || newRefresh.isNotBlank()))
        return Account(id, subject, address, if (initial) json.getString("id_token") else identityToken,
            token, newRefresh, System.currentTimeMillis() + ttl * 1000, newScopes, if (initial) "" else model)
    }
    fun encode(): JSONObject = JSONObject().put("id", id).put("sub", subject).put("email", email)
        .put("identity", identityToken).put("access", access).put("refresh", refresh)
        .put("expires", expires).put("scope", scopes).put("model", model)
}

class Accounts(val entries: List<Account> = emptyList(), val selected: String = "") {
    val active get() = entries.singleOrNull { it.id == selected }
    fun update(account: Account, select: Boolean = false): Accounts {
        val existing = entries.singleOrNull { it.id == account.id }
        require(existing == null || existing.subject == account.subject)
        val updated = if (existing == null) entries + account
            else entries.map { if (it.id == account.id) account else it }
        return Accounts(updated, if (select) account.id else selected)
    }
    fun encode() = JSONObject().put("selected", selected)
        .put("list", JSONArray(entries.map { it.encode() })).toString()
    companion object {
        fun from(text: String): Accounts {
            val root = JSONObject(text)
            val rows = root.getJSONArray("list")
            return Accounts(List(rows.length()) {
                val r = rows.getJSONObject(it)
                Account(r.getString("id"), r.getString("sub"), r.getString("email"), r.getString("identity"),
                    r.getString("access"), r.getString("refresh"), r.getLong("expires"), r.getString("scope"),
                    r.getString("model"))
            }, root.getString("selected"))
        }
    }
}

private val http = OkHttpClient.Builder().callTimeout(50, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS)
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()

internal fun planError(status: Int, code: String): Handoff = Handoff(when {
    status == 429 || code == "subscription_sharing_usage_limit_exceeded" ->
        "ChatGPT-gränsen är nådd. Kontrollera Hantera användning."
    code == "invalid_grant" || status == 401 -> "Logga in på ChatGPT igen i Inställningar."
    status == 403 || code == "subscription_sharing_user_not_eligible" ->
        "ChatGPT tillåter inte användning för det här kontot, arbetsytan eller regionen."
    status == 503 -> "ChatGPT är tillfälligt otillgängligt. Försök senare."
    else -> "ChatGPT kunde inte slutföra begäran (HTTP $status). Kontrollera modell och konto."
})

private suspend fun <T> send(request: Request, read: (Response) -> T): T = suspendCancellableCoroutine { result ->
    val call = http.newCall(request)
    result.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            result.resumeWithException(Handoff("Anslutningen till OpenAI misslyckades."))
        }
        override fun onResponse(call: Call, response: Response) {
            result.resumeWith(runCatching {
                response.use {
                    if (!it.isSuccessful) {
                        val err = runCatching { JSONObject(it.peekBody(8192).string()) }.getOrNull()
                        val code = err?.optJSONObject("error")?.optString("code") ?: err?.optString("error").orEmpty()
                        throw planError(it.code, code)
                    }
                    read(it)
                }
            })
        }
    })
}

internal suspend fun planJson(url: String, body: FormBody? = null, bearer: String? = null): JSONObject {
    val req = Request.Builder().url(url)
    if (body != null) req.post(body)
    if (bearer != null) req.header("Authorization", "Bearer $bearer")
    return send(req.build()) { JSONObject(it.body!!.string()) }
}

internal fun catalog(json: JSONObject): List<Model> {
    val rows = json.getJSONArray("models")
    return (0 until rows.length()).map { rows.getJSONObject(it) }
        .filter { it.optString("visibility") == "list" && it.optString("slug").isNotBlank() }
        .map { Model(it.getString("slug"), it.optString("display_name").ifBlank { it.getString("slug") }) }
        .also { requireSafe(it.isNotEmpty(), "Inga tillgängliga ChatGPT-modeller för kontot.") }
}

private val sessionLock = Mutex()
internal suspend fun authorizePlan(store: Store, id: String): Account = withContext(Dispatchers.IO) {
    sessionLock.withLock {
        val all = store.accounts
        val current = all.entries.single { it.id == id }
        requireSafe(current.permitted && current.access.isNotEmpty(), "Godkänn användning av ChatGPT-planen först.")
        if (current.expires > System.currentTimeMillis() + 90_000) return@withLock current
        requireSafe(current.refresh.isNotBlank(), "Logga in på ChatGPT igen.")
        val body = FormBody.Builder().add("client_id", id).add("grant_type", "refresh_token")
            .add("refresh_token", current.refresh).add("resource", RESOURCE).build()
        // Finish a started rotation even if the user cancels the phone task.
        val next = withContext(NonCancellable) {
            current.withTokens(planJson(TOKEN, body)).also { store.accounts = all.update(it) }
        }
        requireSafe(next.permitted, "Åtkomst till ChatGPT-planen saknas.")
        next
    }
}

internal suspend fun signOut(store: Store, id: String): Boolean = withContext(Dispatchers.IO) {
    sessionLock.withLock {
        val all = store.accounts
        val account = all.entries.single { it.id == id }
        var revoked = account.refresh.isBlank()
        try {
            if (!revoked) {
                val endpoint = planJson("$ISSUER/.well-known/openid-configuration").getString("revocation_endpoint")
                require(endpoint.startsWith("$ISSUER/"))
                val form = FormBody.Builder().add("token", account.refresh).add("token_type_hint", "refresh_token")
                    .add("client_id", id).build()
                val req = Request.Builder().url(endpoint).post(form).build()
                for (i in 0..1) {
                    if (i > 0) delay(900)
                    revoked = runCatching { send(req) { it.code == 200 } }.getOrDefault(false)
                    if (revoked) break
                }
            }
        } catch (_: Exception) {
            revoked = false
        } finally {
            store.accounts = all.update(account.signedOut())
        }
        revoked
    }
}

internal fun responseBody(model: String, prompt: String): JSONObject = JSONObject()
    .put("model", model).put("instructions", RULES).put("store", false).put("stream", true)
    .put("input", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))

// Only a complete response can produce an action. Ignore reasoning events.
internal fun streamStep(source: BufferedSource): Step {
    val output = StringBuilder()
    while (!source.exhausted()) {
        val line = source.readUtf8LineStrict(1024 * 1024)
        if (!line.startsWith("data:")) continue
        val data = line.substring(5).trim()
        if (data == "[DONE]") break
        val event = JSONObject(data)
        when (event.optString("type")) {
            "response.output_text.delta" -> {
                output.append(event.getString("delta"))
                requireSafe(output.length <= 4096, "För långt svar från ChatGPT.")
            }
            "response.completed" -> {
                val status = event.optJSONObject("response")?.optString("status", "completed")
                requireSafe(status == null || status == "completed")
                return Protocol.step(output.toString())
            }
            "response.failed", "response.incomplete", "error" -> {
                val code = event.optJSONObject("response")?.optJSONObject("error")?.optString("code")
                    ?: event.optString("code")
                throw planError(200, code)
            }
        }
    }
    throw Handoff("ChatGPT-svaret avbröts. Inget steg utfördes.")
}

internal class PlanAi(private val store: Store, private val id: String, private val model: String) : AiProvider {
    override suspend fun next(task: Task, screen: Screen, history: List<Step>): Step {
        val account = authorizePlan(store, id)
        currentCoroutineContext().ensureActive()
        val body = responseBody(model, Protocol.prompt(task, screen, history))
        val req = Request.Builder().url("$RESOURCE/responses")
            .header("Authorization", "Bearer ${account.access}").header("Accept", "text/event-stream")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        return send(req) { streamStep(it.body!!.source()) }
    }
}
