package br.com.nyfari.fusionmonitorapp.transport

/**
 * Abstração de conexão WebSocket para desacoplar o [br.com.nyfari.fusionmonitorapp.session.SessionManager]
 * da biblioteca concreta (`OkHttp 3.12.x`), viabilizando testes determinísticos em JVM e futuros transportes.
 */
interface WebSocketConnection {
    val host: String
    val port: Int
    val path: String

    fun send(text: String): Boolean
    fun close(code: Int = 1000, reason: String = "")
}

/**
 * Eventos de ciclo de vida entregues por uma conexão WebSocket ativa.
 */
interface WebSocketListener {
    fun onOpen(connection: WebSocketConnection)
    fun onMessage(connection: WebSocketConnection, text: String)
    fun onClosed(connection: WebSocketConnection, code: Int, reason: String, remote: Boolean)
    fun onFailure(connection: WebSocketConnection, error: Throwable)
}

/**
 * Fábrica de conexões WebSocket para o endpoint `ws://<host>:<port><path>`.
 */
interface WebSocketTransport {
    fun connect(
        host: String,
        port: Int,
        path: String,
        connectTimeoutMs: Int,
        listener: WebSocketListener
    ): WebSocketConnection
}
