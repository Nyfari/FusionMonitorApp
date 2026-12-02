package br.com.nyfari.fusionmonitorapp.session

import br.com.nyfari.fusionmonitorapp.history.MetricsHistoryBuffer
import br.com.nyfari.fusionmonitorapp.protocol.ClientMessage
import br.com.nyfari.fusionmonitorapp.protocol.MetricsSnapshot
import br.com.nyfari.fusionmonitorapp.protocol.ProtocolCodec
import br.com.nyfari.fusionmonitorapp.protocol.ProtocolConstants
import br.com.nyfari.fusionmonitorapp.protocol.ProtocolErrorCodes
import br.com.nyfari.fusionmonitorapp.protocol.ProtocolParseException
import br.com.nyfari.fusionmonitorapp.protocol.ServerMessage
import br.com.nyfari.fusionmonitorapp.protocol.WebSocketCloseCodes
import br.com.nyfari.fusionmonitorapp.storage.CredentialStore
import br.com.nyfari.fusionmonitorapp.storage.SavedPc
import br.com.nyfari.fusionmonitorapp.transport.LanAddressValidator
import br.com.nyfari.fusionmonitorapp.transport.WebSocketConnection
import br.com.nyfari.fusionmonitorapp.transport.WebSocketListener
import br.com.nyfari.fusionmonitorapp.transport.WebSocketTransport
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToLong

/**
 * Ouvinte de mudanças de estado e novos snapshots emitidos pelo [SessionManager].
 */
interface SessionObserver {
    fun onStateChanged(state: SessionState)
    fun onSnapshotReceived(snapshot: MetricsSnapshot) {}
}

/**
 * Gerencia todo o ciclo de vida da conexão WebSocket com o NyFusion Monitor (§6, §7, §8, §9, §12):
 * - Fallback sequencial de hosts LAN (`hosts` do QR/mDNS antes de `<pc>.local`).
 * - Validação obrigatória de `hello.serverId` antes de enviar token/código.
 * - Pareamento (QR/PIN) e reautenticação por token com persistência segura por `serverId`.
 * - Intervalo efetivo conduzido pelo desktop (`intervalAck`, `intervalChanged`, `snapshot.intervalMs`).
 * - Watchdog de dados desatualizados (`3 × intervalMs + 2 s` → `ping` → 5 s).
 * - Reconexão com backoff exponencial `1, 2, 4, 8, 15, 30 s` (±20% jitter) e bloqueio em `4401/4403/4406/4409`.
 */
class SessionManager(
    private val transport: WebSocketTransport,
    private val credentialStore: CredentialStore,
    private val historyBuffer: MetricsHistoryBuffer = MetricsHistoryBuffer(),
    private val scheduler: SessionScheduler = ExecutorSessionScheduler(),
    private val clock: SessionClock = SystemSessionClock,
    private val clientVersion: String = "1.0",
    private val jitterSupplier: () -> Double = { (Math.random() * 0.4) - 0.2 }, // [-20%, +20%]
    private val logger: SessionLogger = NoOpSessionLogger
) {

    private val observers = CopyOnWriteArrayList<SessionObserver>()
    private val requestIdCounter = AtomicInteger(1)

    @Volatile
    var currentState: SessionState = SessionState()
        private set

    private var activeTarget: SessionTarget? = null
    private var activeSavedPc: SavedPc? = null
    private var candidateHosts: List<String> = emptyList()
    private val hostAttemptErrors = ArrayList<String>()
    private var currentHostIndex: Int = 0
    private var currentPort: Int = ProtocolConstants.DEFAULT_PORT
    private var currentPath: String = ProtocolConstants.DEFAULT_PATH

    private var connection: WebSocketConnection? = null
    private var isAuthenticated: Boolean = false
    private var manualDisconnect: Boolean = false
    private var lastByeReason: String? = null
    private var reconnectAttempt: Int = 0
    private var consecutiveDisabledFailures: Int = 0
    private var desiredIntervalMs: Int? = null

    private var authTimeoutTask: CancellableTask? = null
    private var staleWatchdogTask: CancellableTask? = null
    private var pongTimeoutTask: CancellableTask? = null
    private var reconnectTask: CancellableTask? = null
    private var periodicPingTask: CancellableTask? = null

    fun addObserver(observer: SessionObserver) {
        observers.addIfAbsent(observer)
        observer.onStateChanged(currentState)
    }

    fun removeObserver(observer: SessionObserver) {
        observers.remove(observer)
    }

    fun getHistoryBuffer(): MetricsHistoryBuffer = historyBuffer

    /**
     * Inicia conexão ou pareamento para o [target] informado.
     */
    fun connect(target: SessionTarget) {
        scheduler.execute {
            startConnectionInternal(target)
        }
    }

    /**
     * Garante que a sessão esteja conectada ou em tentativa ativa para o [target] salvo sem
     * derrubar nem reiniciar uma conexão já estabelecida ou em andamento para o mesmo `serverId`.
     */
    fun ensureConnected(target: SessionTarget.ReconnectSaved) {
        scheduler.execute {
            val sameServer = activeSavedPc?.serverId == target.pc.serverId ||
                currentState.serverId == target.pc.serverId
            val isAliveOrTrying = !manualDisconnect && (
                currentState.status == ConnectionStatus.ONLINE ||
                    currentState.status == ConnectionStatus.CONNECTING ||
                    currentState.status == ConnectionStatus.AUTHENTICATING ||
                    currentState.status == ConnectionStatus.STALE ||
                    currentState.status == ConnectionStatus.RECONNECTING
                )

            if (sameServer && isAliveOrTrying) {
                activeSavedPc = target.pc
                if (target.pc.pcName.isNotBlank() && currentState.pcName.isBlank()) {
                    updateState(currentState.copy(pcName = target.pc.pcName))
                }
                return@execute
            }

            startConnectionInternal(target)
        }
    }

    private fun startConnectionInternal(target: SessionTarget) {
        closeCurrentInternal(code = WebSocketCloseCodes.NORMAL, reason = "switching-target")
        cancelAllTimers()

        manualDisconnect = false
        isAuthenticated = false
        lastByeReason = null
        reconnectAttempt = 0
        consecutiveDisabledFailures = 0
        activeTarget = target
        activeSavedPc = (target as? SessionTarget.ReconnectSaved)?.pc
        desiredIntervalMs = (target as? SessionTarget.ReconnectSaved)?.requestedIntervalMs

        val validHosts = target.hosts
            .mapNotNull { LanAddressValidator.normalizeHost(it) }
            .filter { LanAddressValidator.isAllowedHost(it) }
            .distinct()

        val initialLastSeen = (target as? SessionTarget.ReconnectSaved)
            ?.pc
            ?.lastConnectedAtMs
            ?.takeIf { it > 0L }

        if (validHosts.isEmpty()) {
            updateState(
                SessionState(
                    status = ConnectionStatus.ERROR,
                    pcName = pcNameHintFor(target),
                    serverId = expectedServerIdFor(target),
                    lastMessageAtMs = initialLastSeen,
                    errorCode = "INVALID_HOST",
                    errorMessage = "Nenhum endereço de rede local válido informado."
                )
            )
            return
        }

        candidateHosts = validHosts
        hostAttemptErrors.clear()
        currentHostIndex = 0
        currentPort = target.port
        currentPath = target.path
        historyBuffer.clear()
        logger.d(TAG, "Iniciando sessão: target=${target.javaClass.simpleName}, hosts=$validHosts, port=$currentPort, path=$currentPath")

        updateState(
            SessionState(
                status = ConnectionStatus.CONNECTING,
                pcName = pcNameHintFor(target),
                serverId = expectedServerIdFor(target),
                lastMessageAtMs = initialLastSeen
            )
        )
        openNextHost()
    }

    /**
     * Solicita um novo intervalo de amostragem (ms) ao desktop (§7.9).
     */
    fun requestInterval(intervalMs: Int) {
        scheduler.execute {
            desiredIntervalMs = intervalMs
            val saved = activeSavedPc
            if (saved != null) {
                val updated = saved.copy(preferredIntervalMs = intervalMs)
                activeSavedPc = updated
                credentialStore.save(updated)
            }
            val conn = connection
            if (isAuthenticated && conn != null) {
                val reqId = "iv-${requestIdCounter.getAndIncrement()}"
                conn.send(ProtocolCodec.encode(ClientMessage.SetInterval(intervalMs = intervalMs, id = reqId)))
            }
        }
    }

    /**
     * Solicita o último snapshot disponível (útil ao retornar do background, §7.11 e §12.10).
     */
    fun requestSnapshot() {
        scheduler.execute {
            val conn = connection
            if (isAuthenticated && conn != null) {
                val reqId = "snap-${requestIdCounter.getAndIncrement()}"
                conn.send(ProtocolCodec.encode(ClientMessage.GetSnapshot(id = reqId)))
            }
        }
    }

    /**
     * Envia `ping` de aplicação para medir RTT (§7.12).
     */
    fun sendPing() {
        scheduler.execute {
            val conn = connection
            if (conn != null) {
                val reqId = "p-${requestIdCounter.getAndIncrement()}"
                conn.send(ProtocolCodec.encode(ClientMessage.Ping(clientTs = clock.nowMs(), id = reqId)))
            }
        }
    }

    /**
     * Solicita `unpair` ao desktop e remove as credenciais locais (§7.13).
     */
    fun unpairCurrentPc() {
        scheduler.execute {
            manualDisconnect = true
            cancelAllTimers()
            val conn = connection
            val sid = activeSavedPc?.serverId ?: currentState.serverId
            if (isAuthenticated && conn != null) {
                conn.send(ProtocolCodec.encode(ClientMessage.Unpair))
            } else {
                closeCurrentInternal(WebSocketCloseCodes.NORMAL, "unpair-offline")
            }
            if (sid != null) {
                credentialStore.remove(sid)
            }
            activeSavedPc = null
            activeTarget = null
            isAuthenticated = false
            historyBuffer.clear()
            updateState(
                currentState.copy(
                    status = ConnectionStatus.UNPAIRED,
                    reconnectDelaySec = null,
                    errorCode = null,
                    errorMessage = null
                )
            )
        }
    }

    /**
     * Tenta reconexão imediata (ex.: toque em "Tentar agora" ou retorno do Wi-Fi, §12.1).
     */
    fun reconnectNow() {
        scheduler.execute {
            val saved = activeSavedPc ?: return@execute
            manualDisconnect = false
            reconnectTask?.cancel()
            reconnectTask = null
            reconnectAttempt = 0
            candidateHosts = saved.orderedHosts().filter { LanAddressValidator.isAllowedHost(it) }
            currentHostIndex = 0
            currentPort = saved.lastPort
            currentPath = saved.path
            activeTarget = SessionTarget.ReconnectSaved(saved, desiredIntervalMs)
            closeCurrentInternal(WebSocketCloseCodes.NORMAL, "manual-retry")
            updateState(
                currentState.copy(
                    status = ConnectionStatus.CONNECTING,
                    reconnectDelaySec = null,
                    errorCode = null,
                    errorMessage = null
                )
            )
            openNextHost()
        }
    }

    /**
     * Atualiza a lista de hosts e, opcionalmente, o nome anunciado pelo mDNS quando a redescoberta
     * encontra o mesmo `serverId` em novo IP/porta ou renomeado (§12.1), sem derrubar uma sessão online.
     */
    fun updateDiscoveredEndpoint(
        serverId: String,
        hosts: List<String>,
        port: Int,
        path: String,
        discoveredName: String? = null
    ) {
        scheduler.execute {
            val saved = activeSavedPc ?: return@execute
            if (saved.serverId != serverId) return@execute
            val valid = hosts
                .mapNotNull { LanAddressValidator.normalizeHost(it) }
                .filter { LanAddressValidator.isAllowedHost(it) }
                .distinct()
            val cleanName = discoveredName?.trim().orEmpty()
            val effectiveName = cleanName.ifEmpty { saved.pcName }

            val mergedHosts = if (valid.isNotEmpty()) {
                LinkedHashSet<String>().apply {
                    addAll(valid)
                    addAll(saved.orderedHosts())
                }.toList()
            } else {
                saved.orderedHosts()
            }

            val updated = saved.copy(
                pcName = effectiveName,
                lastHost = valid.firstOrNull() ?: saved.lastHost,
                lastPort = if (port in 1..65535) port else saved.lastPort,
                path = path.ifBlank { saved.path },
                knownHosts = mergedHosts
            )
            val nameChanged = cleanName.isNotEmpty() && cleanName != currentState.pcName
            activeSavedPc = updated
            credentialStore.save(updated)

            if (nameChanged) {
                updateState(currentState.copy(pcName = cleanName))
            }

            if (valid.isNotEmpty() &&
                (currentState.status == ConnectionStatus.RECONNECTING || currentState.status == ConnectionStatus.STALE)
            ) {
                reconnectNow()
            }
        }
    }

    /**
     * Encerra a sessão de forma limpa (ex.: app indo para segundo plano ou troca de tela).
     */
    fun disconnect() {
        scheduler.execute {
            manualDisconnect = true
            isAuthenticated = false
            cancelAllTimers()
            closeCurrentInternal(WebSocketCloseCodes.NORMAL, "client-disconnect")
            updateState(
                currentState.copy(
                    status = ConnectionStatus.IDLE,
                    reconnectDelaySec = null
                )
            )
        }
    }

    fun release() {
        disconnect()
        observers.clear()
        scheduler.shutdown()
    }

    private fun openNextHost() {
        if (manualDisconnect) return
        if (currentHostIndex >= candidateHosts.size) {
            handleAllHostsExhausted()
            return
        }

        val host = candidateHosts[currentHostIndex]
        val listener = object : WebSocketListener {
            override fun onOpen(connection: WebSocketConnection) {
                scheduler.execute {
                    if (this@SessionManager.connection !== connection) return@execute
                    updateState(
                        currentState.copy(
                            status = ConnectionStatus.AUTHENTICATING,
                            connectedHost = connection.host,
                            connectedPort = connection.port
                        )
                    )
                    scheduleAuthTimeout(connection)
                }
            }

            override fun onMessage(connection: WebSocketConnection, text: String) {
                scheduler.execute {
                    if (this@SessionManager.connection !== connection) return@execute
                    handleIncomingText(connection, text)
                }
            }

            override fun onClosed(connection: WebSocketConnection, code: Int, reason: String, remote: Boolean) {
                scheduler.execute {
                    if (this@SessionManager.connection !== connection) return@execute
                    handleConnectionClosed(code, reason)
                }
            }

            override fun onFailure(connection: WebSocketConnection, error: Throwable) {
                scheduler.execute {
                    if (this@SessionManager.connection !== connection) return@execute
                    handleConnectionFailure(error)
                }
            }
        }

        try {
            connection = transport.connect(
                host = host,
                port = currentPort,
                path = currentPath,
                connectTimeoutMs = CONNECT_TIMEOUT_MS,
                listener = listener
            )
        } catch (t: Throwable) {
            handleConnectionFailure(t)
        }
    }

    private fun handleIncomingText(conn: WebSocketConnection, rawText: String) {
        val message = try {
            ProtocolCodec.decode(rawText)
        } catch (e: ProtocolParseException) {
            logger.e(TAG, "Falha ao decodificar frame do servidor: ${e.message}", e)
            return
        }

        if (message !is ServerMessage.Snapshot) {
            logger.d(TAG, "Recebido do servidor: $message")
        }

        when (message) {
            is ServerMessage.Hello -> handleHello(conn, message)
            is ServerMessage.AuthOk -> handleAuthOk(conn, message)
            is ServerMessage.Snapshot -> handleSnapshot(message)
            is ServerMessage.IntervalAck -> handleIntervalUpdated(message.effectiveMs)
            is ServerMessage.IntervalChanged -> handleIntervalUpdated(message.effectiveMs)
            is ServerMessage.Pong -> handlePong(message)
            is ServerMessage.Unpaired -> handleUnpaired(message)
            is ServerMessage.Error -> handleError(conn, message)
            is ServerMessage.Bye -> {
                lastByeReason = message.reason
            }
            is ServerMessage.Unknown -> {
                // Tipos desconhecidos devem ser ignorados (§7.1)
            }
        }
    }

    private fun handleHello(conn: WebSocketConnection, hello: ServerMessage.Hello) {
        val target = activeTarget ?: return
        val expectedId = expectedServerIdFor(target)

        // Segurança §12.9: nunca enviar token ou código para o PC errado (ex.: troca de IP via DHCP)
        if (expectedId != null && hello.serverId != expectedId) {
            logger.w(TAG, "serverId divergente em ${conn.host}: esperado=$expectedId recebido=${hello.serverId}")
            hostAttemptErrors.add("${conn.host}:$currentPort (outro PC)")
            closeCurrentInternal(WebSocketCloseCodes.NORMAL, "server-id-mismatch")
            currentHostIndex++
            openNextHost()
            return
        }

        val compatibility = hello.checkCompatibility()
        val nowMs = clock.nowMs()
        updateState(
            currentState.copy(
                pcName = hello.machine.ifBlank { currentState.pcName },
                serverId = hello.serverId,
                desktopVersion = hello.appVersion.ifBlank { null },
                compatibility = compatibility,
                effectiveIntervalMs = hello.currentIntervalMs,
                availableIntervalsMs = hello.intervalsMs.ifEmpty { currentState.availableIntervalsMs },
                lastMessageAtMs = nowMs
            )
        )

        // Envia hello opcional do cliente para identificação
        conn.send(ProtocolCodec.encode(ClientMessage.Hello(clientVersion = clientVersion)))

        when (target) {
            is SessionTarget.PairByCode -> {
                if (!hello.pairingOpen) {
                    handlePairingClosedBeforeSend()
                    return
                }
                conn.send(
                    ProtocolCodec.encode(
                        ClientMessage.PairWithCode(code = target.code, deviceName = target.deviceName)
                    )
                )
            }

            is SessionTarget.PairByPin -> {
                if (!hello.pairingOpen) {
                    handlePairingClosedBeforeSend()
                    return
                }
                conn.send(
                    ProtocolCodec.encode(
                        ClientMessage.PairWithPin(pin = target.pin, deviceName = target.deviceName)
                    )
                )
            }

            is SessionTarget.ReconnectSaved -> {
                conn.send(
                    ProtocolCodec.encode(
                        ClientMessage.Auth(deviceId = target.pc.deviceId, token = target.pc.token)
                    )
                )
            }
        }
        scheduleAuthTimeout(conn)
    }

    private fun handlePairingClosedBeforeSend() {
        cancelAllTimers()
        closeCurrentInternal(WebSocketCloseCodes.NORMAL, "pairing-closed")
        updateState(
            currentState.copy(
                status = ConnectionStatus.ERROR,
                errorCode = ProtocolErrorCodes.PAIRING_CLOSED,
                errorMessage = "Abra 'Conectar celular' no PC para liberar o pareamento e tente novamente."
            )
        )
    }

    private fun handleAuthOk(conn: WebSocketConnection, authOk: ServerMessage.AuthOk) {
        authTimeoutTask?.cancel()
        authTimeoutTask = null

        isAuthenticated = true
        reconnectAttempt = 0
        consecutiveDisabledFailures = 0
        lastByeReason = null

        val existing = credentialStore.getByServerId(authOk.serverId)
        val effectiveToken = if (authOk.newPairing && !authOk.token.isNullOrEmpty()) {
            authOk.token
        } else {
            existing?.token ?: (activeTarget as? SessionTarget.ReconnectSaved)?.pc?.token.orEmpty()
        }

        val mergedHosts = LinkedHashSet<String>().apply {
            add(conn.host)
            addAll(candidateHosts)
            if (existing != null) addAll(existing.orderedHosts())
        }.toList()

        val savedPc = SavedPc(
            serverId = authOk.serverId,
            deviceId = authOk.deviceId,
            token = effectiveToken,
            pcName = currentState.pcName.ifBlank { conn.host },
            lastHost = conn.host,
            lastPort = conn.port,
            path = conn.path,
            knownHosts = mergedHosts,
            preferredIntervalMs = desiredIntervalMs ?: existing?.preferredIntervalMs,
            lastConnectedAtMs = clock.nowMs()
        )

        if (effectiveToken.isNotEmpty()) {
            credentialStore.save(savedPc)
            activeSavedPc = savedPc
            activeTarget = SessionTarget.ReconnectSaved(savedPc, savedPc.preferredIntervalMs)
        }

        val nowMs = clock.nowMs()
        val intervals = authOk.intervalsMs.ifEmpty { currentState.availableIntervalsMs }
        updateState(
            currentState.copy(
                status = ConnectionStatus.ONLINE,
                serverId = authOk.serverId,
                deviceId = authOk.deviceId,
                connectedHost = conn.host,
                connectedPort = conn.port,
                effectiveIntervalMs = authOk.intervalMs,
                availableIntervalsMs = intervals,
                reconnectDelaySec = null,
                reconnectAttempt = 0,
                lastMessageAtMs = nowMs,
                errorCode = null,
                errorMessage = null,
                serverDisabledHint = false
            )
        )

        // Reenvia preferência de intervalo após reconexão (§7.9 e §12.1)
        val wanted = desiredIntervalMs ?: savedPc.preferredIntervalMs
        if (wanted != null && wanted != authOk.intervalMs && intervals.contains(wanted)) {
            val reqId = "iv-${requestIdCounter.getAndIncrement()}"
            conn.send(ProtocolCodec.encode(ClientMessage.SetInterval(intervalMs = wanted, id = reqId)))
        }

        // Ping inicial para medir latência RTT exibida no cabeçalho
        sendPingInternal(conn)
        schedulePeriodicPing()
        resetStaleWatchdog(authOk.intervalMs)
    }

    private fun handleSnapshot(snapshotMsg: ServerMessage.Snapshot) {
        val effectiveMs = snapshotMsg.intervalMs
        val nowMs = clock.nowMs()
        historyBuffer.push(snapshotMsg.data)
        resetStaleWatchdog(effectiveMs)

        updateState(
            currentState.copy(
                status = ConnectionStatus.ONLINE,
                effectiveIntervalMs = effectiveMs,
                latestSnapshot = snapshotMsg.data,
                lastMessageAtMs = nowMs,
                reconnectAttempt = 0,
                errorCode = null,
                errorMessage = null
            )
        )
        for (observer in observers) {
            observer.onSnapshotReceived(snapshotMsg.data)
        }
    }

    private fun handleIntervalUpdated(effectiveMs: Int) {
        updateState(currentState.copy(effectiveIntervalMs = effectiveMs, lastMessageAtMs = clock.nowMs()))
        if (isAuthenticated) {
            resetStaleWatchdog(effectiveMs)
        }
    }

    private fun handlePong(pong: ServerMessage.Pong) {
        pongTimeoutTask?.cancel()
        pongTimeoutTask = null
        val nowMs = clock.nowMs()
        val sentTs = pong.clientTs
        val rtt = if (sentTs != null) (nowMs - sentTs).coerceAtLeast(0L) else currentState.rttMs
        updateState(currentState.copy(rttMs = rtt, lastMessageAtMs = nowMs))
    }

    private fun handleUnpaired(unpaired: ServerMessage.Unpaired) {
        manualDisconnect = true
        isAuthenticated = false
        cancelAllTimers()
        val sid = activeSavedPc?.serverId ?: currentState.serverId
        if (sid != null) credentialStore.remove(sid)
        activeSavedPc = null
        activeTarget = null
        historyBuffer.clear()
        updateState(
            currentState.copy(
                status = ConnectionStatus.UNPAIRED,
                deviceId = unpaired.deviceId,
                reconnectDelaySec = null,
                errorCode = null,
                errorMessage = null
            )
        )
    }

    private fun handleError(conn: WebSocketConnection, err: ServerMessage.Error) {
        when (err.code) {
            ProtocolErrorCodes.AUTH_FAILED,
            ProtocolErrorCodes.DEVICE_REVOKED -> {
                cancelAllTimers()
                isAuthenticated = false
                manualDisconnect = true
                val sid = activeSavedPc?.serverId ?: currentState.serverId
                if (sid != null) credentialStore.remove(sid)
                activeSavedPc = null
                activeTarget = null
                updateState(
                    currentState.copy(
                        status = ConnectionStatus.REVOKED,
                        reconnectDelaySec = null,
                        errorCode = err.code,
                        errorMessage = friendlyMessageForError(err.code, err.fatal)
                    )
                )
            }

            ProtocolErrorCodes.INVALID_INTERVAL -> {
                val updatedIntervals = err.intervalsMs ?: currentState.availableIntervalsMs
                updateState(
                    currentState.copy(
                        availableIntervalsMs = updatedIntervals,
                        errorCode = err.code,
                        errorMessage = friendlyMessageForError(err.code, err.fatal)
                    )
                )
            }

            else -> {
                val isFatal = err.fatal || err.code == ProtocolErrorCodes.PAIRING_CLOSED
                if (isFatal) {
                    cancelAllTimers()
                    isAuthenticated = false
                    if (err.code == ProtocolErrorCodes.PAIRING_CLOSED ||
                        err.code == ProtocolErrorCodes.PAIRING_FAILED ||
                        err.code == ProtocolErrorCodes.UNSUPPORTED_PROTOCOL ||
                        err.code == ProtocolErrorCodes.TOO_MANY_CLIENTS
                    ) {
                        manualDisconnect = true
                        conn.close(WebSocketCloseCodes.NORMAL, err.code)
                    }
                }
                updateState(
                    currentState.copy(
                        status = if (isFatal) ConnectionStatus.ERROR else currentState.status,
                        errorCode = err.code,
                        errorMessage = friendlyMessageForError(err.code, err.fatal)
                    )
                )
            }
        }
    }

    private fun handleConnectionClosed(code: Int, reason: String) {
        connection = null
        val wasAuthenticated = isAuthenticated
        isAuthenticated = false
        cancelTimersExceptReconnect()

        if (manualDisconnect) return

        // Se ainda estava tentando parear/conectar no primeiro host e houve falha antes do authOk
        if (!wasAuthenticated &&
            code != WebSocketCloseCodes.AUTH_OR_PAIRING_FAILED &&
            code != WebSocketCloseCodes.DEVICE_REVOKED &&
            code != WebSocketCloseCodes.UNSUPPORTED_PROTOCOL &&
            code != WebSocketCloseCodes.REPLACED_BY_NEW_SESSION &&
            currentHostIndex + 1 < candidateHosts.size
        ) {
            currentHostIndex++
            openNextHost()
            return
        }

        if (code == WebSocketCloseCodes.DEVICE_REVOKED) {
            val sid = activeSavedPc?.serverId ?: currentState.serverId
            if (sid != null) credentialStore.remove(sid)
            activeSavedPc = null
            updateState(
                currentState.copy(
                    status = ConnectionStatus.REVOKED,
                    reconnectDelaySec = null,
                    errorCode = ProtocolErrorCodes.DEVICE_REVOKED,
                    errorMessage = friendlyMessageForError(ProtocolErrorCodes.DEVICE_REVOKED, true)
                )
            )
            return
        }

        if (code == WebSocketCloseCodes.AUTH_OR_PAIRING_FAILED && activeSavedPc != null) {
            val sid = activeSavedPc?.serverId
            if (sid != null) credentialStore.remove(sid)
            activeSavedPc = null
            updateState(
                currentState.copy(
                    status = ConnectionStatus.REVOKED,
                    reconnectDelaySec = null,
                    errorCode = ProtocolErrorCodes.AUTH_FAILED,
                    errorMessage = friendlyMessageForError(ProtocolErrorCodes.AUTH_FAILED, true)
                )
            )
            return
        }

        if (code == WebSocketCloseCodes.REPLACED_BY_NEW_SESSION) {
            updateState(
                currentState.copy(
                    status = ConnectionStatus.ERROR,
                    reconnectDelaySec = null,
                    errorCode = "SESSION_REPLACED",
                    errorMessage = "Sessão substituída por outra conexão deste dispositivo."
                )
            )
            return
        }

        val isServerShutdownBye = lastByeReason == "shutdown" || lastByeReason == "disabled"
        if (!WebSocketCloseCodes.shouldAutoReconnect(code) && !(code == WebSocketCloseCodes.NORMAL && isServerShutdownBye)) {
            updateState(
                currentState.copy(
                    status = ConnectionStatus.ERROR,
                    reconnectDelaySec = null,
                    errorMessage = currentState.errorMessage ?: "Conexão encerrada ($code${if (reason.isNotBlank()) ": $reason" else ""})."
                )
            )
            return
        }

        if (lastByeReason == "disabled") {
            consecutiveDisabledFailures++
        }
        scheduleReconnect()
    }

    private fun handleConnectionFailure(error: Throwable) {
        val failedHost = candidateHosts.getOrNull(currentHostIndex) ?: "?"
        val shortCause = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        hostAttemptErrors.add("$failedHost:$currentPort ($shortCause)")
        logger.w(TAG, "Falha de conexão em $failedHost:$currentPort: $shortCause", error)

        connection = null
        val wasAuthenticated = isAuthenticated
        isAuthenticated = false
        cancelTimersExceptReconnect()

        if (manualDisconnect) return

        if (!wasAuthenticated && currentHostIndex + 1 < candidateHosts.size) {
            currentHostIndex++
            openNextHost()
            return
        }

        if (activeSavedPc == null) {
            val details = hostAttemptErrors.firstOrNull() ?: shortCause
            updateState(
                currentState.copy(
                    status = ConnectionStatus.ERROR,
                    reconnectDelaySec = null,
                    errorMessage = "Falha ao conectar em $details. Verifique se o Firewall do Windows libera a porta $currentPort em Rede Privada."
                )
            )
            return
        }

        if (lastByeReason == "disabled") {
            consecutiveDisabledFailures++
        }
        scheduleReconnect()
    }

    private fun handleAllHostsExhausted() {
        if (activeSavedPc == null) {
            updateState(
                currentState.copy(
                    status = ConnectionStatus.ERROR,
                    reconnectDelaySec = null,
                    errorMessage = "Não foi possível alcançar o PC. Verifique se ambos estão no mesmo Wi-Fi privado."
                )
            )
        } else {
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        val saved = activeSavedPc ?: return
        val baseSec = BACKOFF_SECONDS[reconnectAttempt.coerceAtMost(BACKOFF_SECONDS.lastIndex)]
        reconnectAttempt++
        val jitter = jitterSupplier().coerceIn(-0.2, 0.2)
        val delayMs = (baseSec * 1000.0 * (1.0 + jitter))
            .roundToLong()
            .coerceIn(MIN_BACKOFF_MS, MAX_BACKOFF_MS)
        val displaySec = (delayMs / 1000.0).roundToLong().toInt().coerceIn(1, 30)

        val disabledHint = lastByeReason == "disabled" && consecutiveDisabledFailures >= 2
        updateState(
            currentState.copy(
                status = ConnectionStatus.RECONNECTING,
                reconnectDelaySec = displaySec,
                reconnectAttempt = reconnectAttempt,
                serverDisabledHint = disabledHint,
                errorMessage = if (disabledHint) {
                    "Conexão desativada no PC."
                } else {
                    "Reconectando ao PC em $displaySec s…"
                }
            )
        )

        reconnectTask?.cancel()
        reconnectTask = scheduler.schedule(delayMs) {
            if (manualDisconnect) return@schedule
            candidateHosts = saved.orderedHosts().filter { LanAddressValidator.isAllowedHost(it) }
            currentHostIndex = 0
            currentPort = saved.lastPort
            currentPath = saved.path
            activeTarget = SessionTarget.ReconnectSaved(saved, desiredIntervalMs)
            openNextHost()
        }
    }

    private fun scheduleAuthTimeout(conn: WebSocketConnection) {
        authTimeoutTask?.cancel()
        authTimeoutTask = scheduler.schedule(AUTH_RESPONSE_TIMEOUT_MS) {
            if (connection === conn && !isAuthenticated) {
                conn.close(WebSocketCloseCodes.AUTH_TIMEOUT, "client-auth-timeout")
            }
        }
    }

    private fun resetStaleWatchdog(intervalMs: Int) {
        staleWatchdogTask?.cancel()
        pongTimeoutTask?.cancel()
        val staleTimeoutMs = (3L * intervalMs.coerceAtLeast(500)) + 2000L
        staleWatchdogTask = scheduler.schedule(staleTimeoutMs) {
            val conn = connection ?: return@schedule
            if (!isAuthenticated) return@schedule
            updateState(
                currentState.copy(
                    status = ConnectionStatus.STALE,
                    errorMessage = "Dados desatualizados — verificando conexão…"
                )
            )
            sendPingInternal(conn)
            pongTimeoutTask?.cancel()
            pongTimeoutTask = scheduler.schedule(PONG_TIMEOUT_MS) {
                if (connection === conn && currentState.status == ConnectionStatus.STALE) {
                    conn.close(WebSocketCloseCodes.GOING_AWAY, "stale-pong-timeout")
                }
            }
        }
    }

    private fun schedulePeriodicPing() {
        periodicPingTask?.cancel()
        periodicPingTask = scheduler.schedule(RTT_PING_INTERVAL_MS) {
            val conn = connection
            if (isAuthenticated && conn != null) {
                sendPingInternal(conn)
                schedulePeriodicPing()
            }
        }
    }

    private fun sendPingInternal(conn: WebSocketConnection) {
        val reqId = "p-${requestIdCounter.getAndIncrement()}"
        conn.send(ProtocolCodec.encode(ClientMessage.Ping(clientTs = clock.nowMs(), id = reqId)))
    }

    private fun closeCurrentInternal(code: Int, reason: String) {
        val prev = connection
        connection = null
        prev?.close(code, reason)
    }

    private fun cancelTimersExceptReconnect() {
        authTimeoutTask?.cancel()
        authTimeoutTask = null
        staleWatchdogTask?.cancel()
        staleWatchdogTask = null
        pongTimeoutTask?.cancel()
        pongTimeoutTask = null
        periodicPingTask?.cancel()
        periodicPingTask = null
    }

    private fun cancelAllTimers() {
        cancelTimersExceptReconnect()
        reconnectTask?.cancel()
        reconnectTask = null
    }

    private fun updateState(newState: SessionState) {
        currentState = newState
        for (observer in observers) {
            observer.onStateChanged(newState)
        }
    }

    private fun pcNameHintFor(target: SessionTarget): String = when (target) {
        is SessionTarget.PairByCode -> target.pcNameHint
        is SessionTarget.PairByPin -> target.pcNameHint
        is SessionTarget.ReconnectSaved -> target.pc.pcName
    }

    private fun expectedServerIdFor(target: SessionTarget): String? = when (target) {
        is SessionTarget.PairByCode -> target.expectedServerId
        is SessionTarget.PairByPin -> target.expectedServerId
        is SessionTarget.ReconnectSaved -> target.pc.serverId
    }

    private fun friendlyMessageForError(code: String, fatal: Boolean): String = when (code) {
        ProtocolErrorCodes.AUTH_FAILED -> "Credenciais expiradas ou removidas no PC. Pareie novamente."
        ProtocolErrorCodes.DEVICE_REVOKED -> "Este dispositivo foi removido no PC. Pareie novamente."
        ProtocolErrorCodes.PAIRING_CLOSED -> "Abra 'Conectar celular' no PC (ou gere um novo código) e tente novamente."
        ProtocolErrorCodes.PAIRING_FAILED -> if (fatal) {
            "Muitas tentativas incorretas. Gere um novo código no PC."
        } else {
            "PIN ou código incorreto. Confira o código exibido no PC."
        }
        ProtocolErrorCodes.TOO_MANY_CLIENTS -> "Limite de 4 dispositivos conectados no PC atingido."
        ProtocolErrorCodes.UNSUPPORTED_PROTOCOL -> "Versão de protocolo incompatível. Atualize o app ou o NyFusion Monitor."
        ProtocolErrorCodes.INVALID_INTERVAL -> "Intervalo não suportado pelo PC."
        else -> "Erro de comunicação ($code)."
    }

    companion object {
        private const val TAG = "NyFusionSession"
        private const val CONNECT_TIMEOUT_MS: Int = 2_500
        private const val AUTH_RESPONSE_TIMEOUT_MS: Long = 5_000L
        private const val PONG_TIMEOUT_MS: Long = 5_000L
        private const val RTT_PING_INTERVAL_MS: Long = 10_000L
        private const val MIN_BACKOFF_MS: Long = 1_000L
        private const val MAX_BACKOFF_MS: Long = 30_000L
        private val BACKOFF_SECONDS: IntArray = intArrayOf(1, 2, 4, 8, 15, 30)
    }
}
