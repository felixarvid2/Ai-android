package se.stegvis.assistant

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import okio.Buffer
import java.net.ServerSocket
import java.net.InetAddress
import java.net.Socket
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64
import java.util.Date

class PlanTest {
    private val first = Pending(43210, "urn:uuid:95581c94-c989-49a6-8a3d-69d27460c7ac", null)
    private val saved = Account("clientA", "subject", "test@example.com", "identity", "access", "refresh",
        0L, "openid offline_access $DIRECT", "model1")

    @Test fun registrationUsesPkceAndTheIssuedClientForExchange() {
        val url = first.authorize()
        assertEquals("auth.openai.com", url.host)
        assertEquals("dynamic_agent_client", url.queryParameter("client_id"))
        assertEquals("Stegvis", url.queryParameter("agent_name_hint"))
        assertEquals("http://127.0.0.1:43210/auth/callback", url.queryParameter("redirect_uri"))
        val hash = MessageDigest.getInstance("SHA-256").digest(first.verifier.toByteArray())
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(hash), url.queryParameter("code_challenge"))
        val grant = first.callback("/auth/callback?state=${first.state}&client_id=clientA&code=ok")!!
        val body = first.exchange(grant)
        val fields = (0 until body.size).associate { body.name(it) to body.value(it) }
        assertEquals("clientA", fields["client_id"])
        assertEquals(first.verifier, fields["code_verifier"])
        assertEquals(first.redirect, fields["redirect_uri"])
        assertFalse(fields.containsKey("client_secret"))
    }

    @Test fun callbackRejectsInvalidOrDeclinedAuthorization() {
        assertNull(first.callback("/auth/callback?state=wrong&code=x&client_id=other"))
        assertNull(first.callback("/callback?state=${first.state}&code=x&client_id=other"))
        assertNull(first.callback("/auth/callback?state=${first.state}&state=a&code=x&client_id=other"))
        for (query in listOf("error=access_denied", "code=abc", "client_id=z", "client_id=dynamic_agent_client&code=x")) {
            assertThrows(Handoff::class.java) { first.callback("/auth/callback?state=${first.state}&$query") }
        }
    }

    @Test fun browserCallbackIsLoopbackOnlyAndIgnoresUnrelatedRequests() = runBlocking {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val pending = Pending(server.localPort, first.hostId, null)
            val result = async(Dispatchers.IO) { withTimeout(7000) { server.awaitGrant(pending) } }
            fun get(state: String): String = Socket(server.inetAddress, server.localPort).use {
                it.soTimeout = 4000
                val path = "/auth/callback?state=$state&client_id=clientA&code=sampleCode"
                val request = "GET $path HTTP/1.1\r\nHost: 127.0.0.1:${server.localPort}\r\n\r\n"
                it.getOutputStream().write(request.toByteArray())
                it.getInputStream().bufferedReader().readText()
            }
            assertTrue(get("wrong").contains("400 Bad Request"))
            val response = get(pending.state)
            assertTrue(response.contains("200 OK"))
            assertFalse(response.contains("sampleCode"))
            assertEquals("clientA", result.await().client)
        }
    }

    @Test fun reauthorizationBindsTheOriginalAccount() {
        val again = Pending(54321, first.hostId, saved)
        assertNotEquals(first.state, again.state)
        assertNotEquals(first.verifier, again.verifier)
        assertEquals("clientA", again.authorize().queryParameter("client_id"))
        assertNull(again.authorize().queryParameter("agent_name_hint"))
        assertEquals("identity", again.authorize().queryParameter("id_token_hint"))
        val path = "/auth/callback?state=${again.state}&code=abc"
        assertEquals(saved.id, again.callback(path)!!.client)
        assertThrows(Handoff::class.java) { again.callback("$path&client_id=other") }
    }

    @Test fun signedIdentityRequiresCorrectKeyIssuerAudienceNonceAndLifetime() {
        val key = RSAKeyGenerator(2048).keyID("test").generate()
        val jwks = JWKSet(key.toPublicJWK()).toString()
        fun token(nonce: String = first.nonce, issuer: String = ISSUER, audience: String = saved.id,
                  expires: Long = System.currentTimeMillis() + 60000): String {
            val claims = JWTClaimsSet.Builder().subject(saved.subject).issuer(issuer).audience(audience)
                .expirationTime(Date(expires)).claim("nonce", nonce).claim("email", saved.email).build()
            return SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims)
                .apply { sign(RSASSASigner(key)) }.serialize()
        }
        assertEquals(saved.subject to saved.email, first.verify(token(), saved.id, jwks))
        for (invalid in listOf(token("wrong"), token(issuer = "https://example.com"),
            token(audience = "other"), token(expires = 0))) {
            assertThrows(Exception::class.java) { first.verify(invalid, saved.id, jwks) }
        }
        assertThrows(Exception::class.java) { first.verify(token(), saved.id, JWKSet().toString()) }
    }

    @Test fun rotationAndLogoutArePerRegistrationAndNeverGrantMissingScopes() {
        val result = JSONObject().put("access_token", "new").put("refresh_token", "next")
            .put("token_type", "Bearer").put("expires_in", 3600)
        val rotated = saved.withTokens(result)
        assertTrue(rotated.ready)
        assertEquals("next", rotated.refresh)
        assertEquals("model1", rotated.model)
        assertFalse(rotated.withTokens(result.put("scope", "openid")).ready)
        val second = Account("clientB", "subject2", saved.email)
        val all = Accounts().update(rotated, true).update(second)
        assertEquals(rotated.id, Accounts.from(all.encode()).active!!.id)
        assertEquals(2, all.entries.size)
        val loggedOut = all.update(rotated.signedOut())
        assertFalse(loggedOut.active!!.ready)
        assertTrue(loggedOut.active!!.identityToken.isEmpty())
        assertEquals(rotated.id, loggedOut.active!!.id)
        assertFalse(loggedOut.encode().contains("next"))
        assertThrows(Exception::class.java) { all.update(Account(saved.id, "different", "other")) }
    }

    @Test fun catalogAndUsageAreRestrictedToTheAccount() {
        val models = catalog(JSONObject("""{"models":[{"slug":"hide","visibility":"hidden"},
            {"slug":"m","display_name":"Model","visibility":"list"}]}"""))
        assertEquals("m", models.single().slug)
        val req = responseBody("m", "hello")
        assertFalse(req.getBoolean("store"))
        assertTrue(req.getBoolean("stream"))
        assertEquals("user", req.getJSONArray("input").getJSONObject(0).getString("role"))
        assertTrue(planError(429, "").reason.contains("Hantera användning"))
    }

    @Test fun streamingRequiresCompletionBeforeAnyAction() {
        val text = "data: " + JSONObject().put("type", "response.output_text.delta")
            .put("delta", """{"op":"back"}""") + "\n\n"
        assertEquals(Op.BACK, streamStep(Buffer().writeUtf8(text + "data: {\"type\":\"response.completed\"}\n")).op)
        for (type in listOf("error", "response.failed", "response.incomplete", "response.created")) {
            assertThrows(Handoff::class.java) {
                streamStep(Buffer().writeUtf8(text + "data: {\"type\":\"$type\"}\n"))
            }
        }
    }
}
