package br.com.nyfari.fusionmonitorapp.session

import br.com.nyfari.fusionmonitorapp.storage.InMemoryCredentialStore
import br.com.nyfari.fusionmonitorapp.storage.SavedPc
import br.com.nyfari.fusionmonitorapp.transport.WebSocketConnection
import br.com.nyfari.fusionmonitorapp.transport.WebSocketListener
import br.com.nyfari.fusionmonitorapp.transport.WebSocketTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class MultiPcSessionPoolTest {

    private class ImmediateScheduler : SessionScheduler {
        var scheduledCount = 0
        var shutdownCalled = false

        override fun schedule(delayMs: Long, action: () -> Unit): CancellableTask {
            scheduledCount++
            return object : CancellableTask {
                override fun cancel() = Unit
            }
        }

        override fun execute(action: () -> Unit) {
            if (!shutdownCalled) action()
        }

        override fun shutdown() {
            shutdownCalled = true
        }
    }

    private class FakeConn(
        override val host: String,
        override val port: Int,
        override val path: String,
        val listener: WebSocketListener
    ) : WebSocketConnection {
        val sent = ArrayList<String>()
        var closed = false

        override fun send(text: String): Boolean {
            if (closed) return false
            sent.add(text)
            return true
        }

        override fun close(code: Int, reason: String) {
            closed = true
        }

        fun open() = listener.onOpen(this)
        fun receive(json: String) = listener.onMessage(this, json)
        fun fail(err: Throwable) = listener.onFailure(this, err)
    }

    private class PoolFakeTransport : WebSocketTransport {
        val connectionsByHost = LinkedHashMap<String, MutableList<FakeConn>>()

        override fun connect(
            host: String,
            port: Int,
            path: String,
            connectTimeoutMs: Int,
            listener: WebSocketListener
        ): WebSocketConnection {
            val conn = FakeConn(host, port, path, listener)
            connectionsByHost.getOrPut(host) { ArrayList() }.add(conn)
            return conn
        }

        fun latestFor(host: String): FakeConn = connectionsByHost[host]!!.last()
        fun countFor(host: String): Int = connectionsByHost[host]?.size ?: 0
    }

    private fun pc(id: String, name: String, host: String): SavedPc = SavedPc(
        serverId = id,
        deviceId = "dev-$id",
        token = "token-$id",
        pcName = name,
        lastHost = host,
        lastPort = 47800
    )

    private fun helloJson(id: String, name: String): String =
        """{"type":"hello","protocol":1,"schema":1,"app":"NyFusion Monitor","appVersion":"0.2.0","machine":"$name","serverId":"$id","auth":["token"],"pairingOpen":false,"intervalsMs":[500,1000],"defaultIntervalMs":1000,"currentIntervalMs":1000,"authTimeoutMs":10000}"""

    private fun authOkJson(id: String): String =
        """{"type":"authOk","deviceId":"dev-$id","deviceName":"Tab","newPairing":false,"serverId":"$id","intervalMs":1000,"intervalsMs":[500,1000]}"""

    @Test
    fun syncMonitoredPcs_maintainsIndependentConnections_andDoesNotRestartExistingOnlineSession() {
        val transport = PoolFakeTransport()
        val store = InMemoryCredentialStore()
        var now = 10_000L
        val clock = object : SessionClock {
            override fun nowMs(): Long = now
        }
        val pool = MultiPcSessionPool { _ ->
            SessionManager(
                transport = transport,
                credentialStore = store,
                scheduler = ImmediateScheduler(),
                clock = clock,
                jitterSupplier = { 0.0 }
            )
        }

        val pc1 = pc("pc-1", "Node1", "192.168.0.11")
        val pc2 = pc("pc-2", "Node2", "192.168.0.12")
        val pc3 = pc("pc-3", "Node3", "192.168.0.13")

        // Abre primeiro só o pc1 (simulando DashboardActivity individual)
        pool.acquireLease("single")
        val session1 = pool.ensureConnected(pc1, 1000)
        val conn1 = transport.latestFor("192.168.0.11")
        conn1.open()
        conn1.receive(helloJson("pc-1", "Node1"))
        conn1.receive(authOkJson("pc-1"))
        assertEquals(ConnectionStatus.ONLINE, session1.currentState.status)
        assertEquals(1, transport.countFor("192.168.0.11"))

        // Abre tela Multi-PC com os 3 PCs: pc1 NÃO pode reconectar!
        pool.acquireLease("multi")
        pool.syncMonitoredPcs(listOf(pc1, pc2, pc3)) { 1000 }

        assertSame(session1, pool.getSession("pc-1"))
        assertEquals(1, transport.countFor("192.168.0.11"))
        assertFalse(conn1.closed)
        assertEquals(1, transport.countFor("192.168.0.12"))
        assertEquals(1, transport.countFor("192.168.0.13"))

        // PC 2 fica online; PC 3 cai com IOException sem afetar PC 1 nem PC 2
        val conn2 = transport.latestFor("192.168.0.12")
        conn2.open()
        conn2.receive(helloJson("pc-2", "Node2"))
        conn2.receive(authOkJson("pc-2"))

        val conn3 = transport.latestFor("192.168.0.13")
        conn3.fail(IOException("Connection refused"))

        assertEquals(ConnectionStatus.ONLINE, pool.getSession("pc-1")!!.currentState.status)
        assertEquals(ConnectionStatus.ONLINE, pool.getSession("pc-2")!!.currentState.status)
        assertEquals(ConnectionStatus.RECONNECTING, pool.getSession("pc-3")!!.currentState.status)

        // Renomeação via mDNS atualiza o nome sem reconectar
        pool.updateDiscoveredEndpoint(
            serverId = "pc-2",
            hosts = listOf("192.168.0.12"),
            port = 47800,
            path = "/nyfm",
            discoveredName = "Node2-Renamed"
        )
        assertEquals("Node2-Renamed", pool.getSession("pc-2")!!.currentState.pcName)
        assertEquals(1, transport.countFor("192.168.0.12"))

        // Ao sair do Dashboard individual mas continuar no Multi-PC, conexões seguem vivas
        pool.releaseLease("single")
        assertTrue(pool.hasActiveLeases())
        assertFalse(conn1.closed)
        assertNotNull(pool.getSession("pc-1"))

        // Ao liberar o último lease, encerra todas as conexões de forma limpa sem vazamento
        pool.releaseLease("multi")
        assertFalse(pool.hasActiveLeases())
        assertTrue(conn1.closed)
        assertTrue(conn2.closed)
        assertNull(pool.getSession("pc-1"))
    }
}
