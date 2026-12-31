package se.stegvis.assistant

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jwt.SignedJWT
import kotlinx.coroutines.*
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.buffer
import okio.source
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Date

internal const val ISSUER = "https://auth.openai.com"
internal const val RESOURCE = "https://api.openai.com/v1"
internal const val TOKEN = "$ISSUER/api/accounts/oauth/token"
internal const val DIRECT = "chatgpt.tokens.use.direct"
private const val DYNAMIC = "dynamic_agent_client"
private val random = SecureRandom()
private fun url64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
private fun secret() = url64(ByteArray(32).also { random.nextBytes(it) })

internal class Grant(val client: String, val code: String)
internal class Pending(val port: Int, val hostId: String, val prior: Account?) {
    val state = secret()
    val nonce = secret()
    val verifier = secret()
    val redirect = "http://127.0.0.1:$port/auth/callback"

    fun authorize(): HttpUrl {
        val endpoint = "$ISSUER/api/accounts/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", prior?.id ?: DYNAMIC)
            .addQueryParameter("ext_agent_host_id", hostId)
            .addQueryParameter("redirect_uri", redirect)
            .addQueryParameter("resource", RESOURCE)
            .addQueryParameter("scope", "openid profile email offline_access resource.invoke $DIRECT")
            .addQueryParameter("state", state)
            .addQueryParameter("nonce", nonce)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("code_challenge", url64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())))
        if (prior == null) endpoint.addQueryParameter("agent_name_hint", "Stegvis")
        else {
            if (prior.identityToken.isNotBlank()) endpoint.addQueryParameter("id_token_hint", prior.identityToken)
            if (prior.access.isNotEmpty() && !prior.permitted) endpoint.addQueryParameter("prompt", "consent")
        }
        return endpoint.build()
    }

    // Ignore unrelated local traffic. A matching state binds the code to this attempt.
    fun callback(path: String): Grant? {
        if (!path.startsWith("/auth/callback?")) return null
        val uri = "http://127.0.0.1:$port$path".toHttpUrlOrNull() ?: return null
        if (uri.queryParameterValues("state").singleOrNull() != state) return null
        if ("error" in uri.queryParameterNames) throw Handoff("ChatGPT-inloggningen nekades eller avbröts.")
        val code = uri.queryParameterValues("code").singleOrNull()
        val ids = uri.queryParameterValues("client_id")
        val client = if (ids.isEmpty()) prior?.id else ids.singleOrNull()
        requireSafe(!code.isNullOrBlank() && !client.isNullOrBlank() && client != DYNAMIC &&
            (prior == null || client == prior.id), "Ogiltig inloggning. Försök igen.")
        return Grant(client!!, code!!)
    }

    fun exchange(grant: Grant): FormBody = FormBody.Builder()
        .add("grant_type", "authorization_code").add("client_id", grant.client)
        .add("code", grant.code).add("code_verifier", verifier)
        .add("redirect_uri", redirect).add("resource", RESOURCE).build()

    fun verify(raw: String, client: String, jwks: String): Pair<String, String> {
        val jwt = SignedJWT.parse(raw)
        val header = jwt.header
        val key = JWKSet.parse(jwks).getKeyByKeyId(header.keyID ?: error("kid")) as? RSAKey
        require(header.algorithm == JWSAlgorithm.RS256 && key != null &&
            jwt.verify(RSASSAVerifier(key.toRSAPublicKey())))
        val claims = jwt.jwtClaimsSet
        val now = Date()
        require(claims.issuer == ISSUER && client in claims.audience &&
            (claims.audience.size == 1 || claims.getStringClaim("azp") == client) &&
            (claims.getStringClaim("azp") ?: client) == client &&
            claims.expirationTime?.after(now) == true && claims.notBeforeTime?.after(now) != true &&
            claims.getStringClaim("nonce") == nonce && !claims.subject.isNullOrBlank() &&
            (prior == null || prior.subject == claims.subject))
        return claims.subject to (claims.getStringClaim("email") ?: "ChatGPT")
    }
}

internal suspend fun ServerSocket.awaitGrant(attempt: Pending): Grant {
    soTimeout = 400
    while (true) {
        currentCoroutineContext().ensureActive()
        val connection = try { accept() } catch (_: SocketTimeoutException) { continue }
        connection.use { socket ->
            socket.soTimeout = 1500
            try {
                val input = socket.source().buffer()
                val pieces = input.readUtf8LineStrict(16384).split(' ')
                var host: String? = null
                var remaining = 32768L
                while (remaining > 0) {
                    val header = input.readUtf8LineStrict(remaining)
                    if (header.isEmpty()) break
                    if (header.startsWith("Host:", ignoreCase = true)) host = header.substringAfter(':').trim()
                    remaining -= header.length + 2
                }
                val grant = runCatching {
                    if (pieces.size == 3 && pieces.first() == "GET" && remaining > 0 &&
                        host == "127.0.0.1:${attempt.port}") attempt.callback(pieces[1]) else null
                }
                val valid = grant.getOrNull() != null
                val message = if (valid) "Gå tillbaka till Stegvis för att slutföra inloggningen."
                    else "Begäran kunde inte godkännas. Återgå till Stegvis."
                val status = if (valid) "200 OK" else "400 Bad Request"
                val reply = "HTTP/1.1 $status\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n" +
                    "Content-Type: text/plain; charset=utf-8\r\nConnection: close\r\n\r\n$message"
                runCatching { socket.getOutputStream().write(reply.toByteArray()) }
                grant.getOrThrow()?.let { return it }
            } catch (_: java.io.IOException) { /* Another local connection may have closed. */ }
        }
    }
}

internal suspend fun signIn(store: Store, prior: Account?, open: (String) -> Unit): Account = withContext(Dispatchers.IO) {
    val (attempt, grant) = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { socket ->
        val attempt = Pending(socket.localPort, store.hostId, prior)
        withContext(Dispatchers.Main) { open(attempt.authorize().toString()) }
        val grant = withTimeoutOrNull(240_000) { socket.awaitGrant(attempt) }
            ?: throw Handoff("Inloggningen tog för lång tid. Starta den igen.")
        attempt to grant
    }
    val response = planJson(TOKEN, attempt.exchange(grant))
    val keys = planJson("$ISSUER/.well-known/jwks.json")
    val (subject, email) = attempt.verify(response.getString("id_token"), grant.client, keys.toString())
    val base = prior ?: Account(grant.client, subject, email)
    base.withTokens(response, email, initial = true)
}
