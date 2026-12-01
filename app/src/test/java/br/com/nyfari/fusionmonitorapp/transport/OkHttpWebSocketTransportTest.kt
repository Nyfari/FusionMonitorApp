package br.com.nyfari.fusionmonitorapp.transport

import br.com.nyfari.fusionmonitorapp.protocol.ProtocolConstants
import br.com.nyfari.fusionmonitorapp.protocol.WebSocketCloseCodes
import br.com.nyfari.fusionmonitorapp.session.NoOpSessionLogger
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.Charset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Testes de integração em loopback (`127.0.0.1`) para [OkHttpWebSocketTransport], validando o
 * handshake RFC 6455 real (`ws://<host>:<port>/nyfm`, `Sec-WebSocket-Protocol: nyfm.v1`),
 * troca de JSON UTF-8, proteção LAN (SE-01), propagação de close codes e cancelamento rápido.
 */
class OkHttpWebSocketTransportTest {

    @Test
    fun connect_sendsSubprotocolHeaderAndExchangesUtf8JsonFrames() {
        val capturedRequestLine = AtomicReference<String>()
        val capturedProtocolHeader = AtomicReference<String>()
        val receivedOnServer = AtomicReference<String>()
        val serverDone = CountDownLatch(1)

        val server = startSingleClientWsServer(echoProtocol = true) { reqLine, headers, input, output ->
            capturedRequestLine.set(reqLine)
            capturedProtocolHeader.set(headers["sec-websocket-protocol"])

            // Envia hello UTF-8 ao cliente
            writeServerTextFrame(output, """{"type":"hello","machine":"PC-Núcleo","serverId":"srv-1"}""")
            // Lê resposta do cliente
            receivedOnServer.set(readClientTextFrame(input))
            // Encerra normalmente
            writeServerCloseFrame(output, WebSocketCloseCodes.NORMAL, "done")
            serverDone.countDown()
        }

        try {
            val openLatch = CountDownLatch(1)
            val messageLatch = CountDownLatch(1)
            val closeLatch = CountDownLatch(1)
            val receivedOnClient = AtomicReference<String>()
            val closedCode = AtomicInteger(-1)

            val transport = OkHttpWebSocketTransport(logger = NoOpSessionLogger)
            val conn = transport.connect(
                host = "127.0.0.1",
                port = server.localPort,
                path = ProtocolConstants.DEFAULT_PATH,
                connectTimeoutMs = 2_500,
                listener = object : WebSocketListener {
                    override fun onOpen(connection: WebSocketConnection) {
                        openLatch.countDown()
                    }

                    override fun onMessage(connection: WebSocketConnection, text: String) {
                        receivedOnClient.set(text)
                        connection.send("""{"type":"hello","client":"NyFusion Mobile"}""")
                        messageLatch.countDown()
                    }

                    override fun onClosed(connection: WebSocketConnection, code: Int, reason: String, remote: Boolean) {
                        closedCode.set(code)
                        closeLatch.countDown()
                    }

                    override fun onFailure(connection: WebSocketConnection, error: Throwable) {
                        fail("Falha inesperada na conexão loopback: ${error.message}")
                    }
                }
            )

            assertTrue("onOpen deveria disparar", openLatch.await(5, TimeUnit.SECONDS))
            assertTrue("onMessage deveria disparar", messageLatch.await(5, TimeUnit.SECONDS))
            assertTrue("servidor deveria completar", serverDone.await(5, TimeUnit.SECONDS))
            assertTrue("onClosed deveria disparar", closeLatch.await(5, TimeUnit.SECONDS))

            assertEquals("GET /nyfm HTTP/1.1", capturedRequestLine.get())
            assertEquals(ProtocolConstants.SUBPROTOCOL, capturedProtocolHeader.get())
            assertEquals("""{"type":"hello","machine":"PC-Núcleo","serverId":"srv-1"}""", receivedOnClient.get())
            assertEquals("""{"type":"hello","client":"NyFusion Mobile"}""", receivedOnServer.get())
            assertEquals(WebSocketCloseCodes.NORMAL, closedCode.get())
            assertFalse(conn.send("after-close"))
        } finally {
            server.close()
        }
    }

    @Test
    fun connect_succeedsWhenServerOmitsSubprotocolHeader() {
        val server = startSingleClientWsServer(echoProtocol = false) { _, _, _, output ->
            writeServerTextFrame(output, """{"type":"pong"}""")
            writeServerCloseFrame(output, WebSocketCloseCodes.NORMAL, "ok")
        }

        try {
            val messageLatch = CountDownLatch(1)
            val transport = OkHttpWebSocketTransport(logger = NoOpSessionLogger)
            transport.connect(
                host = "127.0.0.1",
                port = server.localPort,
                path = "/nyfm",
                connectTimeoutMs = 2_500,
                listener = object : WebSocketListener {
                    override fun onOpen(connection: WebSocketConnection) = Unit
                    override fun onMessage(connection: WebSocketConnection, text: String) {
                        if (text.contains("pong")) messageLatch.countDown()
                    }
                    override fun onClosed(connection: WebSocketConnection, code: Int, reason: String, remote: Boolean) = Unit
                    override fun onFailure(connection: WebSocketConnection, error: Throwable) {
                        fail("Não deveria falhar quando o servidor omite Sec-WebSocket-Protocol: ${error.message}")
                    }
                }
            )
            assertTrue(messageLatch.await(5, TimeUnit.SECONDS))
        } finally {
            server.close()
        }
    }

    @Test
    fun connect_rejectsNonLanHostsBeforeOpeningSocket() {
        val transport = OkHttpWebSocketTransport(logger = NoOpSessionLogger)
        val dummyListener = object : WebSocketListener {
            override fun onOpen(connection: WebSocketConnection) = Unit
            override fun onMessage(connection: WebSocketConnection, text: String) = Unit
            override fun onClosed(connection: WebSocketConnection, code: Int, reason: String, remote: Boolean) = Unit
            override fun onFailure(connection: WebSocketConnection, error: Throwable) = Unit
        }

        for (blocked in listOf("8.8.8.8", "example.com", "1.1.1.1")) {
            try {
                transport.connect(blocked, 47800, "/nyfm", 1_000, dummyListener)
                fail("Deveria rejeitar host público: $blocked")
            } catch (_: IllegalArgumentException) {
                // esperado (SE-01)
            }
        }
    }

    @Test
    fun remoteCloseCode_isPropagatedEvenWhenPeerDropsTcpImmediately() {
        val server = startSingleClientWsServer(echoProtocol = true) { _, _, _, output ->
            writeServerCloseFrame(output, WebSocketCloseCodes.DEVICE_REVOKED, "revoked")
            // Encerra o socket TCP imediatamente sem esperar eco de close do cliente
        }

        try {
            val closedLatch = CountDownLatch(1)
            val closedCode = AtomicInteger(-1)
            val closedRemote = AtomicReference<Boolean>()

            val transport = OkHttpWebSocketTransport(logger = NoOpSessionLogger)
            transport.connect(
                host = "127.0.0.1",
                port = server.localPort,
                path = "/nyfm",
                connectTimeoutMs = 2_500,
                listener = object : WebSocketListener {
                    override fun onOpen(connection: WebSocketConnection) = Unit
                    override fun onMessage(connection: WebSocketConnection, text: String) = Unit
                    override fun onClosed(connection: WebSocketConnection, code: Int, reason: String, remote: Boolean) {
                        closedCode.set(code)
                        closedRemote.set(remote)
                        closedLatch.countDown()
                    }
                    override fun onFailure(connection: WebSocketConnection, error: Throwable) {
                        fail("Deveria entregar onClosed(4403), mas recebeu onFailure: ${error.message}")
                    }
                }
            )

            assertTrue(closedLatch.await(5, TimeUnit.SECONDS))
            assertEquals(WebSocketCloseCodes.DEVICE_REVOKED, closedCode.get())
            assertEquals(true, closedRemote.get())
        } finally {
            server.close()
        }
    }

    @Test
    fun nonNormalLocalClose_abortsPromptlyWithout60sHang() {
        val holdOpen = CountDownLatch(1)
        val server = startSingleClientWsServer(echoProtocol = true) { _, _, _, _ ->
            // Simula servidor congelado/half-open que nunca responde ao close frame
            holdOpen.await(10, TimeUnit.SECONDS)
        }

        try {
            val openLatch = CountDownLatch(1)
            val terminalLatch = CountDownLatch(1)
            val transport = OkHttpWebSocketTransport(logger = NoOpSessionLogger)

            val conn = transport.connect(
                host = "127.0.0.1",
                port = server.localPort,
                path = "/nyfm",
                connectTimeoutMs = 2_500,
                listener = object : WebSocketListener {
                    override fun onOpen(connection: WebSocketConnection) {
                        openLatch.countDown()
                    }
                    override fun onMessage(connection: WebSocketConnection, text: String) = Unit
                    override fun onClosed(connection: WebSocketConnection, code: Int, reason: String, remote: Boolean) {
                        terminalLatch.countDown()
                    }
                    override fun onFailure(connection: WebSocketConnection, error: Throwable) {
                        terminalLatch.countDown()
                    }
                }
            )

            assertTrue(openLatch.await(5, TimeUnit.SECONDS))
            val startMs = System.currentTimeMillis()
            conn.close(WebSocketCloseCodes.GOING_AWAY, "stale-pong-timeout")
            assertTrue("Cancelamento de socket travado deveria concluir rápido", terminalLatch.await(3, TimeUnit.SECONDS))
            val elapsedMs = System.currentTimeMillis() - startMs
            assertTrue("Fechamento demorou demais (${elapsedMs}ms)", elapsedMs < 3_000L)
        } finally {
            holdOpen.countDown()
            server.close()
        }
    }

    private fun startSingleClientWsServer(
        echoProtocol: Boolean,
        handler: (String, Map<String, String>, InputStream, OutputStream) -> Unit
    ): ServerSocket {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val t = Thread({
            var client: Socket? = null
            try {
                client = server.accept()
                client.soTimeout = 5_000
                val input = BufferedInputStream(client.getInputStream())
                val output = client.getOutputStream()

                val requestLine = readAsciiLine(input)
                val headers = LinkedHashMap<String, String>()
                while (true) {
                    val line = readAsciiLine(input)
                    if (line.isEmpty()) break
                    val sep = line.indexOf(':')
                    if (sep > 0) {
                        headers[line.substring(0, sep).trim().lowercase()] = line.substring(sep + 1).trim()
                    }
                }

                val key = headers["sec-websocket-key"] ?: error("Sem Sec-WebSocket-Key")
                val accept = ByteString.encodeUtf8(key + WS_GUID).sha1().base64()
                val protoLine = if (echoProtocol && headers["sec-websocket-protocol"] != null) {
                    "Sec-WebSocket-Protocol: ${headers["sec-websocket-protocol"]}\r\n"
                } else {
                    ""
                }
                val response = "HTTP/1.1 101 Switching Protocols\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Accept: $accept\r\n" +
                    protoLine +
                    "\r\n"
                output.write(response.toByteArray(UTF8))
                output.flush()

                handler(requestLine, headers, input, output)
            } catch (_: Throwable) {
                // encerramento esperado no teardown do teste
            } finally {
                try {
                    client?.close()
                } catch (_: Exception) {
                }
            }
        }, "test-ws-server")
        t.isDaemon = true
        t.start()
        return server
    }

    private fun readAsciiLine(input: InputStream): String {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) break
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
        }
        return String(buf.toByteArray(), UTF8)
    }

    private fun writeServerTextFrame(output: OutputStream, text: String) {
        val payload = text.toByteArray(UTF8)
        output.write(0x81) // FIN + text frame
        writePayloadLength(output, payload.size)
        output.write(payload)
        output.flush()
    }

    private fun writeServerCloseFrame(output: OutputStream, code: Int, reason: String) {
        val reasonBytes = reason.toByteArray(UTF8)
        val payload = ByteArray(2 + reasonBytes.size)
        payload[0] = ((code ushr 8) and 0xFF).toByte()
        payload[1] = (code and 0xFF).toByte()
        System.arraycopy(reasonBytes, 0, payload, 2, reasonBytes.size)
        output.write(0x88) // FIN + close frame
        writePayloadLength(output, payload.size)
        output.write(payload)
        output.flush()
    }

    private fun writePayloadLength(output: OutputStream, length: Int) {
        if (length < 126) {
            output.write(length)
        } else {
            output.write(126)
            output.write((length ushr 8) and 0xFF)
            output.write(length and 0xFF)
        }
    }

    private fun readClientTextFrame(input: InputStream): String {
        val b0 = input.read()
        require(b0 and 0x0F == 0x01) { "Esperado frame de texto, recebido 0x${b0.toString(16)}" }
        val b1 = input.read()
        val masked = (b1 and 0x80) != 0
        var len = b1 and 0x7F
        if (len == 126) {
            len = ((input.read() and 0xFF) shl 8) or (input.read() and 0xFF)
        }
        val mask = ByteArray(4)
        if (masked) {
            readFully(input, mask)
        }
        val payload = ByteArray(len)
        readFully(input, payload)
        if (masked) {
            for (i in 0 until len) {
                payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            }
        }
        return String(payload, UTF8)
    }

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read == -1) error("EOF inesperado ao ler frame WebSocket")
            offset += read
        }
    }

    companion object {
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private val UTF8: Charset = Charset.forName("UTF-8")
    }
}
