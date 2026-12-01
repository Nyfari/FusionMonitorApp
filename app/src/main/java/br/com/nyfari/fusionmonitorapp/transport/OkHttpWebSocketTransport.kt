package br.com.nyfari.fusionmonitorapp.transport

import br.com.nyfari.fusionmonitorapp.protocol.ProtocolConstants
import br.com.nyfari.fusionmonitorapp.protocol.WebSocketCloseCodes
import br.com.nyfari.fusionmonitorapp.session.AndroidSessionLogger
import br.com.nyfari.fusionmonitorapp.session.SessionLogger
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Implementação de [WebSocketTransport] baseada em `OkHttp 3.12.x` (compatível com Android 2.3+ / API 9+,
 * sem dependências de `java.nio.charset.StandardCharsets` ou APIs >= 19).
 *
 * Garantias:
 * - Valida estritamente se o host e todos os IPs resolvidos pertencem à LAN antes do socket (SE-01).
 * - Desabilita proxy HTTP (`Proxy.NO_PROXY`) para impedir desvio de tráfego local `ws://`.
 * - Envia `Sec-WebSocket-Protocol: nyfm.v1` no handshake (§4), aceitando também servidores sem eco.
 * - Mantém ping de controle WebSocket periódico (15 s) para detectar quedas silenciosas de Wi-Fi/PC.
 * - Registra diagnóstico completo na tag `NyFusionWS` sem expor segredos (SE-07).
 */
class OkHttpWebSocketTransport(
    private val logger: SessionLogger = AndroidSessionLogger,
    private val baseClient: OkHttpClient = defaultBaseClient,
    private val pingIntervalMs: Long = DEFAULT_PING_INTERVAL_MS,
    private val handshakeReadTimeoutMs: Long = DEFAULT_HANDSHAKE_READ_TIMEOUT_MS
) : WebSocketTransport {

    override fun connect(
        host: String,
        port: Int,
        path: String,
        connectTimeoutMs: Int,
        listener: WebSocketListener
    ): WebSocketConnection {
        val normalizedHost = LanAddressValidator.normalizeHost(host)
            ?: throw IllegalArgumentException("Host inválido: $host")
        require(port in 1..65535) { "Porta inválida: $port" }
        require(LanAddressValidator.isAllowedHost(normalizedHost)) {
            "Conexão bloqueada: endereço fora da rede local (LAN): $normalizedHost"
        }

        val normalizedPath = if (path.startsWith("/")) path else "/$path"
        val wsUrl = "ws://${LanAddressValidator.formatHostForUri(normalizedHost)}:$port$normalizedPath"

        val closedOrFailed = AtomicBoolean(false)
        val localCloseRequested = AtomicBoolean(false)
        val webSocketRef = AtomicReference<WebSocket?>(null)
        val remoteClosingRef = AtomicReference<Pair<Int, String>?>(null)

        val wrapper = object : WebSocketConnection {
            override val host: String = normalizedHost
            override val port: Int = port
            override val path: String = normalizedPath

            override fun send(text: String): Boolean {
                val ws = webSocketRef.get()
                if (ws == null || closedOrFailed.get()) {
                    logger.w(TAG, "send ignorado: socket fechado ($normalizedHost:$port)")
                    return false
                }
                return try {
                    ws.send(text)
                } catch (e: Exception) {
                    logger.w(TAG, "Falha ao enviar frame para $normalizedHost:$port", e)
                    false
                }
            }

            override fun close(code: Int, reason: String) {
                localCloseRequested.set(true)
                val ws = webSocketRef.get() ?: return
                if (code == WebSocketCloseCodes.NORMAL) {
                    val enqueued = try {
                        ws.close(code, reason)
                    } catch (_: Exception) {
                        false
                    }
                    if (!enqueued) {
                        ws.cancel()
                    }
                } else {
                    // Em timeouts (ex.: stale-pong-timeout / auth-timeout), aborta imediatamente
                    // para não aguardar até 60 s pelo close frame de um socket half-open morto.
                    try {
                        ws.close(code, reason)
                    } catch (_: Exception) {
                        // ignora código ou estado inválido antes do cancelamento imediato
                    }
                    ws.cancel()
                }
            }
        }

        val lanDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val all = InetAddress.getAllByName(hostname)
                val allowed = ArrayList<InetAddress>(all.size)
                for (addr in all) {
                    if (LanAddressValidator.isAllowedAddress(addr)) {
                        allowed.add(addr)
                    } else {
                        logger.w(TAG, "IP fora da LAN ignorado para '$hostname': ${addr.hostAddress}")
                    }
                }
                if (allowed.isEmpty()) {
                    val msg = "Endereço resolvido fora da LAN para '$hostname'"
                    logger.e(TAG, msg)
                    throw UnknownHostException(msg)
                }
                logger.d(TAG, "Host '$hostname' resolvido para ${allowed.first().hostAddress}")
                return allowed
            }
        }

        val client = baseClient.newBuilder()
            .connectTimeout(connectTimeoutMs.toLong().coerceAtLeast(100L), TimeUnit.MILLISECONDS)
            .readTimeout(handshakeReadTimeoutMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .writeTimeout(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .pingInterval(pingIntervalMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .dns(lanDns)
            .build()

        val request = Request.Builder()
            .url(wsUrl)
            .header("Sec-WebSocket-Protocol", ProtocolConstants.SUBPROTOCOL)
            .build()

        logger.d(TAG, "Conectando via OkHttp em $wsUrl (timeout=${connectTimeoutMs}ms, proto=${ProtocolConstants.SUBPROTOCOL})…")

        val okListener = object : okhttp3.WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val echoedProto = response.header("Sec-WebSocket-Protocol").orEmpty()
                logger.d(TAG, "WS aberto em $wsUrl (HTTP ${response.code()}, proto='$echoedProto')")
                if (!closedOrFailed.get()) {
                    listener.onOpen(wrapper)
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!closedOrFailed.get()) {
                    listener.onMessage(wrapper, text)
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                logger.d(TAG, "WS fechando pelo peer em $wsUrl: code=$code reason='$reason'")
                remoteClosingRef.compareAndSet(null, Pair(code, reason))
                try {
                    webSocket.close(code, reason)
                } catch (_: Exception) {
                    // ignora se já estiver fechando
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                val remote = !localCloseRequested.get()
                logger.w(TAG, "WS fechado em $wsUrl: code=$code remote=$remote reason='$reason'")
                if (closedOrFailed.compareAndSet(false, true)) {
                    listener.onClosed(wrapper, code, reason, remote)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val httpInfo = if (response != null) " (HTTP ${response.code()})" else ""
                logger.e(TAG, "WS falha em $wsUrl$httpInfo: ${t.javaClass.simpleName}: ${t.message}", t)
                if (closedOrFailed.compareAndSet(false, true)) {
                    val closing = remoteClosingRef.get()
                    if (closing != null) {
                        // Preserva o código protocolar (ex.: 4403/4409/1001) caso o TCP dê RST após onClosing
                        listener.onClosed(wrapper, closing.first, closing.second, true)
                    } else {
                        listener.onFailure(wrapper, t)
                    }
                }
            }
        }

        val webSocket = client.newWebSocket(request, okListener)
        webSocketRef.set(webSocket)
        return wrapper
    }

    companion object {
        private const val TAG = "NyFusionWS"
        private const val DEFAULT_PING_INTERVAL_MS = 15_000L
        private const val DEFAULT_HANDSHAKE_READ_TIMEOUT_MS = 5_000L
        private const val WRITE_TIMEOUT_MS = 10_000L

        private val defaultBaseClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .retryOnConnectionFailure(false)
                .build()
        }
    }
}
