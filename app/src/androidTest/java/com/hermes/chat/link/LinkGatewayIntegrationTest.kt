package com.hermes.chat.link

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * E2E REALE verso il Link Gateway: NON parte senza argomenti, nessun mock.
 *
 *   ./gradlew connectedDebugAndroidTest \
 *     -Pandroid.testInstrumentationRunnerArguments.class=com.hermes.chat.link.LinkGatewayIntegrationTest \
 *     -Pandroid.testInstrumentationRunnerArguments.url=http://hermes.tail85940c.ts.net:8648 \
 *     -Pandroid.testInstrumentationRunnerArguments.key=<chiave gateway> \
 *     -Pandroid.testInstrumentationRunnerArguments.conv=int-e2e-<ts>
 *
 * Copre ciò che l'unit non può: sessione creata dal gateway, transport WS col
 * sid del gateway, hb/ack sotto lease reale, transizioni dichiarate dal
 * telefono fino ad ACTIVE. Gli op reali partono dall'host in parallelo alla
 * finestra di attesa (verifica del result lato host, exit code qui = transport).
 */
class LinkGatewayIntegrationTest {

    @Test
    fun realSessionLifecycleAgainstGateway() {
        val args = InstrumentationRegistry.getArguments()
        val baseUrl = args.getString("url") ?: return // senza argomenti: non eseguito, dichiarato
        val key = args.getString("key") ?: return
        val conv = args.getString("conv") ?: return

        val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).build()
        val jsonMt = "application/json; charset=utf-8".toMediaType()
        fun post(path: String, body: String): String {
            val req = Request.Builder().url("$baseUrl/$path")
                .header("Authorization", "Bearer $key")
                .post(body.toRequestBody(jsonMt)).build()
            http.newCall(req).execute().use { r ->
                assertTrue("HTTP ${r.code} su $path", r.isSuccessful)
                return r.body?.string().orEmpty()
            }
        }
        fun get(path: String): String {
            val req = Request.Builder().url("$baseUrl/$path")
                .header("Authorization", "Bearer $key").get().build()
            http.newCall(req).execute().use { r ->
                assertTrue("HTTP ${r.code} su $path", r.isSuccessful)
                return r.body?.string().orEmpty()
            }
        }

        // 1) Sessione dal gateway, non dal client.
        val created = post(
            "v1/link/sessions",
            """{"device_id":"and-e2e-test","conversation_id":"$conv","level":"diagnostics"}""",
        )
        val sid = Regex("\"sid\"\\s*:\\s*\"(ls-[0-9a-f]+)\"").find(created)?.groupValues?.get(1)
        assertNotNull("sid assente nella risposta di creazione: $created", sid)

        post("v1/link/sessions/$sid/state", """{"state":"PAIRING","reason":"phone"}""")
        post("v1/link/sessions/$sid/state", """{"state":"AWAITING_CONSENT","reason":"phone"}""")
        post("v1/link/sessions/$sid/state", """{"state":"CONNECTING","reason":"phone"}""")

        // 2) Transport WS con il sid del gateway + hb/ack sotto lease reale.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val opened = CountDownLatch(1)
        val acks = ConcurrentLinkedQueue<HlkEnvelope>()
        val ended = CountDownLatch(1)
        var endCode: HlkErrorCode? = null
        val handler = object : LinkClient.Handler {
            override fun onOpen() { opened.countDown() }
            override fun onServerFrame(env: HlkEnvelope) {
                if (env.type == HlkType.ACK) acks.add(env)
            }
            override fun onServerRequest(env: HlkEnvelope) = Unit
            override fun onSessionEnded(code: HlkErrorCode, reason: String?) {
                endCode = code; ended.countDown()
            }
        }
        val client = LinkClient(
            scope = scope,
            gatewaySid = sid,
            ops = PhoneOps(InstrumentationRegistry.getInstrumentation().targetContext),
        )
        client.connect(baseUrl, "and-e2e-test", key, handler)
        assertTrue("WS non aperto entro 10s", opened.await(10, TimeUnit.SECONDS))

        // 3) Il telefono dichiara le transizioni finali (punto di mediazione).
        post("v1/link/sessions/$sid/state", """{"state":"NEGOTIATING_CAPABILITIES","reason":"phone"}""")
        post("v1/link/sessions/$sid/state", """{"state":"ACTIVE","reason":"phone"}""")

        // 4) Il gateway deve vedere il transport connesso e vivo: l'binding
        // avviene con il primo hb (2s), quindi si polla con timeout, non sleep fisso.
        var status = ""
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            status = get("v1/link/status?conversation_id=$conv")
            if (status.contains("\"transport_connected\":true")) break
            Thread.sleep(500)
        }
        assertTrue("gateway non vede il transport connesso: $status",
            status.contains("\"transport_connected\":true"))

        // Finestra in cui l'host dispatcha op reali (device_info/resources) e
        // verifica i result lato suo; qui si attesta che nulla cade.
        val windowMs = args.getString("window")?.toLongOrNull() ?: 30_000L
        Thread.sleep(windowMs)

        // 5) Chiusura pulita: nessuna riconnessione automatica.
        client.closeCleanly("and-e2e-test")
        assertTrue("onSessionEnded non arrivato", ended.await(5, TimeUnit.SECONDS))
        assertEquals(HlkErrorCode.CANCELLED, endCode)
        assertTrue("nessun ack hb (heartbeat/lease rotti)", acks.isNotEmpty())

        post("v1/link/sessions/$sid/revoke", "{}")
        runBlocking { scope.cancel() }
    }
}
