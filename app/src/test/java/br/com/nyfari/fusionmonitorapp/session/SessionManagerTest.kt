package br.com.nyfari.fusionmonitorapp.session

import br.com.nyfari.fusionmonitorapp.protocol.ProtocolErrorCodes
import br.com.nyfari.fusionmonitorapp.protocol.WebSocketCloseCodes
import br.com.nyfari.fusionmonitorapp.storage.InMemoryCredentialStore
import br.com.nyfari.fusionmonitorapp.storage.SavedPc
import br.com.nyfari.fusionmonitorapp.transport.WebSocketConnection
import br.com.nyfari.fusionmonitorapp.transport.WebSocketListener
import br.com.nyfari.fusionmonitorapp.transport.WebSocketTransport
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionManagerTest {

    private class FakeClock(var currentMs: Long = 1_700_000_000_000L) : SessionClock {
        override fun nowMs(): Long = currentMs
    }

    private class ImmediateFakeScheduler(private val clock: FakeClock) : SessionScheduler {
        data class Entry(val runAtMs: Long, val action: () -> Unit, var cancelled: Boolean = false)

        val scheduled = ArrayList<Entry>()

        override fun schedule(delayMs: Long, action: () -> Unit): CancellableTask {
            val entry = Entry(clock.currentMs + delayMs, action)
            scheduled.add(entry)
            return object : CancellableTask {
                override fun cancel() {
                    entry.cancelled = true
                }
            }
        }

        override fun execute(action: () -> Unit) {
            action()
        }

        override fun shutdown() {
            scheduled.forEach { it.cancelled = true }
        }

        fun advanceBy(deltaMs: Long) {
            clock.currentMs += deltaMs
            while (true) {
                val next = scheduled
                    .filter { !it.cancelled && it.runAtMs <= clock.currentMs }
                    .minByOrNull { it.runAtMs } ?: break
                next.cancelled = true
                next.action()
            }
        }
    }

    private class FakeWebSocketConnection(
        override val host: String,
        override val port: Int,
        override val path: String,
        val listener: WebSocketListener
    ) : WebSocketConnection {
        val sentMessages = ArrayList<String>()
        var closedCode: Int? = null

        override fun send(text: String): Boolean {
            sentMessages.add(text)
            return true
        }

        override fun close(code: Int, reason: String) {
            closedCode = code
            listener.onClosed(this, code, reason, false)
        }

        fun simulateOpen() = listener.onOpen(this)
        fun simulateMessage(json: String) = listener.onMessage(this, json)
        fun simulateRemoteClose(code: Int, reason: String = "") = listener.onClosed(this, code, reason, true)
        fun simulateFailure(err: Throwable) = listener.onFailure(this, err)
    }

    private class FakeTransport : WebSocketTransport {
        val connections = ArrayList<FakeWebSocketConnection>()

        override fun connect(
            host: String,
            port: Int,
            path: String,
            connectTimeoutMs: Int,
            listener: WebSocketListener
        ): WebSocketConnection {
            val conn = FakeWebSocketConnection(host, port, path, listener)
            connections.add(conn)
            return conn
        }
    }

    private fun helloJson(serverId: String = "srv-1", pairingOpen: Boolean = true): String = """
        {"type":"hello","protocol":1,"schema":1,"app":"NyFusion Monitor","appVersion":"0.2.0",
         "machine":"DRAGON","serverId":"$serverId","auth":["token","pin","code"],
         "pairingOpen":$pairingOpen,"intervalsMs":[500,750,1000,1500,2000],
         "defaultIntervalMs":1000,"currentIntervalMs":1000,"authTimeoutMs":10000}
    """.trimIndent()

    private fun snapshotJson(seq: Long, intervalMs: Int = 1000): String = """
        {"type":"snapshot","intervalMs":$intervalMs,"data":{
          "schema":1,"seq":$seq,"ts":1796011452316,"hardwareValid":true,
          "cpu":{"name":"Xeon","usage":25,"freqMHz":2600,"tempC":null,"pkgTempC":null,"powerW":null,
                 "dramPowerW":null,"cores":12,"threads":24,"coreTempsC":[],"fans":[],"perThread":[],"source":""},
          "gpu":{"vendor":"AMD","model":"RX 6750 XT","usage":50,"tempC":52,"hotspotC":58,"freqMHz":1800,
                 "powerW":120,"fanRpm":0,"voltageMv":950,"vramUsedMB":4096,"vramTotalMB":12272,"driver":"1.0"},
          "memory":{"totalBytes":34195185664,"usedBytes":13759090688,"freeBytes":20436094976,"usage":40.2},
          "frame":{"active":true,"pid":100,"process":"game.exe","api":"Direct3D 12",
                   "fps":90,"frameTimeMs":11.1,"frameTimeP99Ms":12.5,"presentMode":"Flip","source":"ETW","status":""}}}
    """.trimIndent()

    @Test
    fun pairByCode_fallsBackToSecondHostPersistsTokenAndReceivesSnapshot() {
        val clock = FakeClock()
        val scheduler = ImmediateFakeScheduler(clock)
        val transport = FakeTransport()
        val store = InMemoryCredentialStore()
        val manager = SessionManager(transport, store, scheduler = scheduler, clock = clock, jitterSupplier = { 0.0 })

        manager.connect(
            SessionTarget.PairByCode(
                hosts = listOf("172.27.16.1", "192.168.0.30"),
                port = 47800,
                expectedServerId = "srv-1",
                code = "CODE123",
                deviceName = "Tablet Mesa",
                pcNameHint = "DRAGON"
            )
        )

        // Primeiro host (vEthernet) falha -> deve saltar automaticamente para 192.168.0.30
        assertEquals("172.27.16.1", transport.connections[0].host)
        transport.connections[0].simulateFailure(RuntimeException("timeout"))

        assertEquals(2, transport.connections.size)
        val conn = transport.connections[1]
        assertEquals("192.168.0.30", conn.host)

        conn.simulateOpen()
        conn.simulateMessage(helloJson(serverId = "srv-1", pairingOpen = true))

        val pairSent = conn.sentMessages.map { JSONObject(it) }.first { it.getString("type") == "pair" }
        assertEquals("code", pairSent.getString("method"))
        assertEquals("CODE123", pairSent.getString("code"))

        conn.simulateMessage(
            """
            {"type":"authOk","deviceId":"dev-1","deviceName":"Tablet Mesa","newPairing":true,
             "token":"TOK-SECRET","serverId":"srv-1","intervalMs":1000,"intervalsMs":[500,750,1000,1500,2000]}
            """.trimIndent()
        )

        val saved = store.getByServerId("srv-1")
        assertNotNull(saved)
        assertEquals("TOK-SECRET", saved!!.token)
        assertEquals("192.168.0.30", saved.lastHost)
        assertEquals(ConnectionStatus.ONLINE, manager.currentState.status)

        conn.simulateMessage(snapshotJson(seq = 1, intervalMs = 500))
        assertEquals(500, manager.currentState.effectiveIntervalMs)
        assertEquals(90.0, manager.currentState.latestSnapshot!!.frame.fps!!, 0.01)
    }

    @Test
    fun reconnectSaved_rejectsWrongServerIdAndNeverLeaksToken() {
        val clock = FakeClock()
        val scheduler = ImmediateFakeScheduler(clock)
        val transport = FakeTransport()
        val store = InMemoryCredentialStore()
        val pc = SavedPc(
            serverId = "srv-expected",
            deviceId = "dev-1",
            token = "SECRET-TOKEN",
            pcName = "DRAGON",
            lastHost = "192.168.0.30",
            lastPort = 47800,
            knownHosts = listOf("192.168.0.30", "192.168.0.31")
        )
        store.save(pc)
        val manager = SessionManager(transport, store, scheduler = scheduler, clock = clock, jitterSupplier = { 0.0 })

        manager.connect(SessionTarget.ReconnectSaved(pc))
        val first = transport.connections[0]
        first.simulateOpen()
        // Outro PC assumiu o IP via DHCP!
        first.simulateMessage(helloJson(serverId = "srv-OTHER-PC"))

        // Token NÃO pode ter sido enviado para o PC errado
        assertTrue(first.sentMessages.none { it.contains("SECRET-TOKEN") })
        assertEquals(2, transport.connections.size)
        assertEquals("192.168.0.31", transport.connections[1].host)
    }

    @Test
    fun deviceRevokedAndSessionReplaced_neverAutoReconnectAndClearCredentialsOnRevoke() {
        val clock = FakeClock()
        val scheduler = ImmediateFakeScheduler(clock)
        val transport = FakeTransport()
        val store = InMemoryCredentialStore()
        val pc = SavedPc("srv-1", "dev-1", "TOK", "DRAGON", "192.168.0.30", 47800)
        store.save(pc)
        val manager = SessionManager(transport, store, scheduler = scheduler, clock = clock, jitterSupplier = { 0.0 })

        manager.connect(SessionTarget.ReconnectSaved(pc))
        val conn = transport.connections[0]
        conn.simulateOpen()
        conn.simulateMessage(helloJson("srv-1"))
        conn.simulateMessage(
            """{"type":"authOk","deviceId":"dev-1","deviceName":"App","newPairing":false,
                "serverId":"srv-1","intervalMs":1000,"intervalsMs":[500,1000]}"""
        )

        // Revogação durante a sessão (DEVICE_REVOKED + 4403)
        conn.simulateMessage("""{"type":"error","code":"DEVICE_REVOKED","message":"revoked","fatal":true}""")
        conn.simulateRemoteClose(WebSocketCloseCodes.DEVICE_REVOKED)

        assertEquals(ConnectionStatus.REVOKED, manager.currentState.status)
        assertEquals(ProtocolErrorCodes.DEVICE_REVOKED, manager.currentState.errorCode)
        assertNull(store.getByServerId("srv-1"))

        // Avançar 60s não deve reconectar
        scheduler.advanceBy(60_000L)
        assertEquals(1, transport.connections.size)

        // Testar 4409 (sessão substituída): não apaga credenciais e não reconecta
        store.save(pc)
        manager.connect(SessionTarget.ReconnectSaved(pc))
        val conn2 = transport.connections[1]
        conn2.simulateOpen()
        conn2.simulateMessage(helloJson("srv-1"))
        conn2.simulateMessage(
            """{"type":"authOk","deviceId":"dev-1","deviceName":"App","newPairing":false,
                "serverId":"srv-1","intervalMs":1000,"intervalsMs":[500,1000]}"""
        )
        conn2.simulateRemoteClose(WebSocketCloseCodes.REPLACED_BY_NEW_SESSION)
        assertEquals(ConnectionStatus.ERROR, manager.currentState.status)
        assertNotNull(store.getByServerId("srv-1"))
        scheduler.advanceBy(60_000L)
        assertEquals(2, transport.connections.size)
    }

    @Test
    fun staleWatchdogAndBackoffReconnect_followProtocolSection12_1() {
        val clock = FakeClock()
        val scheduler = ImmediateFakeScheduler(clock)
        val transport = FakeTransport()
        val store = InMemoryCredentialStore()
        val pc = SavedPc("srv-1", "dev-1", "TOK", "DRAGON", "192.168.0.30", 47800, preferredIntervalMs = 500)
        store.save(pc)
        val manager = SessionManager(transport, store, scheduler = scheduler, clock = clock, jitterSupplier = { 0.0 })

        manager.connect(SessionTarget.ReconnectSaved(pc))
        val conn = transport.connections[0]
        conn.simulateOpen()
        conn.simulateMessage(helloJson("srv-1"))
        conn.simulateMessage(
            """{"type":"authOk","deviceId":"dev-1","deviceName":"App","newPairing":false,
                "serverId":"srv-1","intervalMs":1000,"intervalsMs":[500,750,1000,1500,2000]}"""
        )

        // Deve reenviar setInterval=500 conforme preferência salva
        assertTrue(conn.sentMessages.any { it.contains("\"setInterval\"") && it.contains("500") })
        conn.simulateMessage("""{"type":"intervalAck","id":"iv-1","requestedMs":500,"effectiveMs":500}""")
        assertEquals(500, manager.currentState.effectiveIntervalMs)

        // Watchdog stale: 3 * 500 + 2000 = 3500 ms sem snapshot
        scheduler.advanceBy(3_500L)
        assertEquals(ConnectionStatus.STALE, manager.currentState.status)

        // Sem pong em 5000 ms -> fecha e agenda reconexão com backoff 1s
        scheduler.advanceBy(5_000L)
        assertEquals(ConnectionStatus.RECONNECTING, manager.currentState.status)
        assertEquals(1, manager.currentState.reconnectDelaySec)

        // Após 1000 ms tenta reconectar
        scheduler.advanceBy(1_000L)
        assertEquals(2, transport.connections.size)
    }

    @Test
    fun reconnectBackoff_staysStrictlyBetween1sAnd30sUnderExtremeJitterAndResetsAfterAuthOk() {
        for (extremeJitter in listOf(-0.2, 0.2)) {
            val clock = FakeClock()
            val scheduler = ImmediateFakeScheduler(clock)
            val transport = FakeTransport()
            val store = InMemoryCredentialStore()
            val pc = SavedPc("srv-1", "dev-1", "TOK", "DRAGON", "192.168.0.30", 47800)
            store.save(pc)
            val manager = SessionManager(
                transport = transport,
                credentialStore = store,
                scheduler = scheduler,
                clock = clock,
                jitterSupplier = { extremeJitter }
            )

            manager.connect(SessionTarget.ReconnectSaved(pc))

            // Simula 8 falhas consecutivas (ex.: PC reiniciando ou Wi-Fi fora do ar)
            val observedDelaysMs = ArrayList<Long>()
            for (attempt in 0 until 8) {
                val beforeMs = clock.currentMs
                transport.connections.last().simulateFailure(RuntimeException("Connection refused"))
                assertEquals(ConnectionStatus.RECONNECTING, manager.currentState.status)
                val nextTask = scheduler.scheduled.last { !it.cancelled }
                val delayMs = nextTask.runAtMs - beforeMs
                assertTrue(
                    "Delay $delayMs ms fora da faixa [1000, 30000] (jitter=$extremeJitter, attempt=$attempt)",
                    delayMs in 1_000L..30_000L
                )
                observedDelaysMs.add(delayMs)
                scheduler.advanceBy(delayMs)
                assertEquals(attempt + 2, transport.connections.size)
            }

            // No platô máximo deve cravar em no máximo 30 s
            assertTrue(observedDelaysMs.last() <= 30_000L)

            // Quando o PC voltar, autentica e reseta o backoff para 1 s na próxima queda
            val recovered = transport.connections.last()
            recovered.simulateOpen()
            recovered.simulateMessage(helloJson("srv-1"))
            recovered.simulateMessage(
                """{"type":"authOk","deviceId":"dev-1","deviceName":"HP 7.1","newPairing":false,
                    "serverId":"srv-1","intervalMs":1000,"intervalsMs":[500,1000]}"""
            )
            assertEquals(ConnectionStatus.ONLINE, manager.currentState.status)

            val beforeDropMs = clock.currentMs
            recovered.simulateFailure(RuntimeException("Wi-Fi dropped"))
            val resetDelayMs = scheduler.scheduled.last { !it.cancelled }.runAtMs - beforeDropMs
            assertTrue("Backoff deveria reiniciar perto de 1 s, obtido $resetDelayMs ms", resetDelayMs in 1_000L..1_200L)
        }
    }

    @Test
    fun serverRebootWithByeShutdown_autoReconnectsAndResumesSnapshots() {
        val clock = FakeClock()
        val scheduler = ImmediateFakeScheduler(clock)
        val transport = FakeTransport()
        val store = InMemoryCredentialStore()
        val pc = SavedPc("srv-1", "dev-1", "TOK", "DRAGON", "192.168.0.30", 47800)
        store.save(pc)
        val manager = SessionManager(transport, store, scheduler = scheduler, clock = clock, jitterSupplier = { 0.0 })

        manager.connect(SessionTarget.ReconnectSaved(pc))
        val first = transport.connections[0]
        first.simulateOpen()
        first.simulateMessage(helloJson("srv-1"))
        first.simulateMessage(
            """{"type":"authOk","deviceId":"dev-1","deviceName":"HP 7.1","newPairing":false,
                "serverId":"srv-1","intervalMs":1000,"intervalsMs":[500,1000]}"""
        )
        first.simulateMessage(snapshotJson(seq = 10, intervalMs = 1000))
        assertEquals(ConnectionStatus.ONLINE, manager.currentState.status)

        // PC reinicia enviando bye(shutdown) + close 1001
        first.simulateMessage("""{"type":"bye","reason":"shutdown"}""")
        first.simulateRemoteClose(WebSocketCloseCodes.GOING_AWAY, "server shutdown")
        assertEquals(ConnectionStatus.RECONNECTING, manager.currentState.status)
        assertEquals(1, manager.currentState.reconnectDelaySec)

        // 1ª tentativa após 1 s: PC ainda desligado
        scheduler.advanceBy(1_000L)
        assertEquals(2, transport.connections.size)
        transport.connections[1].simulateFailure(RuntimeException("No route to host"))
        assertEquals(ConnectionStatus.RECONNECTING, manager.currentState.status)
        assertEquals(2, manager.currentState.reconnectDelaySec)

        // 2ª tentativa após 2 s: PC voltou!
        scheduler.advanceBy(2_000L)
        assertEquals(3, transport.connections.size)
        val reconnected = transport.connections[2]
        reconnected.simulateOpen()
        reconnected.simulateMessage(helloJson("srv-1"))
        reconnected.simulateMessage(
            """{"type":"authOk","deviceId":"dev-1","deviceName":"HP 7.1","newPairing":false,
                "serverId":"srv-1","intervalMs":1000,"intervalsMs":[500,1000]}"""
        )
        // seq reiniciou para 1 após reboot do PC
        reconnected.simulateMessage(snapshotJson(seq = 1, intervalMs = 1000))
        assertEquals(ConnectionStatus.ONLINE, manager.currentState.status)
        assertEquals(1L, manager.currentState.latestSnapshot?.seq)
    }
}
