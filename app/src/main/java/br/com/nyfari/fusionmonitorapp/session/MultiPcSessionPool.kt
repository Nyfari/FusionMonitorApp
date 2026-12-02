package br.com.nyfari.fusionmonitorapp.session

import br.com.nyfari.fusionmonitorapp.history.MetricsHistoryBuffer
import br.com.nyfari.fusionmonitorapp.protocol.MetricsSnapshot
import br.com.nyfari.fusionmonitorapp.storage.SavedPc
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Ouvinte agregado de eventos emitidos por qualquer PC gerenciado pelo [MultiPcSessionPool].
 */
interface MultiSessionObserver {
    fun onSessionStateChanged(serverId: String, state: SessionState)
    fun onSessionSnapshotReceived(serverId: String, snapshot: MetricsSnapshot) {}
}

/**
 * Pool de sessões independentes indexado por `serverId` (identidade estável do pareamento).
 *
 * Garantias arquiteturais:
 * - Cada computador possui seu próprio [SessionManager], seu próprio [SessionScheduler] (thread dedicada)
 *   e seu próprio [MetricsHistoryBuffer], de modo que queda ou lentidão em um PC nunca trava os demais.
 * - Abrir o monitor Multi-PC ou alternar entre 1 PC e Multi-PC reaproveita sessões ativas sem derrubá-las.
 * - Controle de ciclo de vida via leases (`acquireLease`/`releaseLease`): sobrevive à rotação de tela e
 *   navegação entre telas de monitor, desconectando tudo de forma limpa quando nenhum monitor está ativo.
 */
class MultiPcSessionPool(
    private val sessionFactory: (serverId: String) -> SessionManager
) {

    private val sessions = ConcurrentHashMap<String, SessionManager>()
    private val bridgedObservers = ConcurrentHashMap<String, SessionObserver>()
    private val poolObservers = CopyOnWriteArrayList<MultiSessionObserver>()
    private val activeLeases = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val lock = Any()

    fun addObserver(observer: MultiSessionObserver) {
        poolObservers.addIfAbsent(observer)
        for ((serverId, manager) in sessions) {
            observer.onSessionStateChanged(serverId, manager.currentState)
        }
    }

    fun removeObserver(observer: MultiSessionObserver) {
        poolObservers.remove(observer)
    }

    /**
     * Registra um consumidor ativo (ex.: `DashboardActivity` ou `MultiPcDashboardActivity`).
     */
    fun acquireLease(ownerId: String) {
        activeLeases.add(ownerId)
    }

    /**
     * Libera um consumidor ativo. Quando não restar nenhum consumidor, encerra todas as conexões
     * de forma limpa para evitar vazamento de sockets, timers ou threads em segundo plano.
     */
    fun releaseLease(ownerId: String) {
        activeLeases.remove(ownerId)
        if (activeLeases.isEmpty()) {
            disconnectAll()
        }
    }

    fun hasActiveLeases(): Boolean = activeLeases.isNotEmpty()

    /**
     * Obtém a sessão já existente para [serverId] ou cria uma nova instância isolada.
     */
    fun getOrCreateSession(serverId: String): SessionManager {
        sessions[serverId]?.let { return it }
        return synchronized(lock) {
            sessions[serverId]?.let { return it }
            val created = sessionFactory(serverId)
            attachBridge(serverId, created)
            sessions[serverId] = created
            created
        }
    }

    fun getSession(serverId: String): SessionManager? = sessions[serverId]

    /**
     * Registra no pool uma sessão já autenticada externamente (ex.: recém-pareada por QR/PIN),
     * permitindo reutilizá-la na tela Multi-PC sem derrubar a conexão existente.
     */
    fun adoptExistingSession(serverId: String, session: SessionManager) {
        synchronized(lock) {
            val previous = sessions[serverId]
            if (previous === session) return
            if (previous != null) {
                detachBridge(serverId, previous)
                previous.release()
            }
            attachBridge(serverId, session)
            sessions[serverId] = session
        }
    }

    /**
     * Sincroniza o conjunto de PCs que devem estar monitorados simultaneamente:
     * - Para cada PC de [pcs], chama [SessionManager.ensureConnected] sem reiniciar sessões ativas.
     * - Para sessões que não fazem mais parte de [pcs], desconecta e libera seus recursos.
     */
    fun syncMonitoredPcs(
        pcs: List<SavedPc>,
        intervalProvider: (SavedPc) -> Int?
    ) {
        val targetIds = pcs.map { it.serverId }.toSet()

        val staleIds = sessions.keys.filter { it !in targetIds }
        for (staleId in staleIds) {
            removeAndRelease(staleId)
        }

        for (pc in pcs) {
            val session = getOrCreateSession(pc.serverId)
            session.ensureConnected(
                SessionTarget.ReconnectSaved(
                    pc = pc,
                    requestedIntervalMs = intervalProvider(pc)
                )
            )
        }
    }

    /**
     * Garante que uma lista de PCs específicos continue ou passe a conectar sem remover outras
     * sessões existentes no pool (usado ao abrir um PC individual sem derrubar os demais).
     */
    fun ensureConnected(pc: SavedPc, requestedIntervalMs: Int?): SessionManager {
        val session = getOrCreateSession(pc.serverId)
        session.ensureConnected(
            SessionTarget.ReconnectSaved(
                pc = pc,
                requestedIntervalMs = requestedIntervalMs
            )
        )
        return session
    }

    /**
     * Propaga uma atualização mDNS (novo IP/porta ou renomeação do PC) para a sessão do `serverId`.
     */
    fun updateDiscoveredEndpoint(
        serverId: String,
        hosts: List<String>,
        port: Int,
        path: String,
        discoveredName: String? = null
    ) {
        sessions[serverId]?.updateDiscoveredEndpoint(
            serverId = serverId,
            hosts = hosts,
            port = port,
            path = path,
            discoveredName = discoveredName
        )
    }

    /**
     * Tenta reconexão imediata em todas as sessões atualmente em queda/sem resposta (ex.: retorno do Wi-Fi).
     */
    fun reconnectOfflineNow() {
        for (manager in sessions.values) {
            val status = manager.currentState.status
            if (status == ConnectionStatus.RECONNECTING ||
                status == ConnectionStatus.STALE ||
                status == ConnectionStatus.ERROR
            ) {
                manager.reconnectNow()
            }
        }
    }

    /**
     * Solicita um novo intervalo de amostragem a todas as sessões ativas do pool.
     */
    fun requestIntervalAll(intervalMs: Int) {
        for (manager in sessions.values) {
            manager.requestInterval(intervalMs)
        }
    }

    /**
     * Retorna o estado atual de todos os PCs presentes no pool.
     */
    fun snapshotStates(): Map<String, SessionState> {
        val result = LinkedHashMap<String, SessionState>(sessions.size)
        for ((serverId, manager) in sessions) {
            result[serverId] = manager.currentState
        }
        return result
    }

    fun getHistoryBuffer(serverId: String): MetricsHistoryBuffer? =
        sessions[serverId]?.getHistoryBuffer()

    /**
     * Remove e libera completamente a sessão de um PC (ex.: após "Esquecer PC").
     */
    fun removeAndRelease(serverId: String) {
        synchronized(lock) {
            val manager = sessions.remove(serverId) ?: return
            detachBridge(serverId, manager)
            manager.release()
        }
    }

    /**
     * Desconecta todas as sessões ativas e libera threads ociosas quando não há mais telas observando.
     */
    fun disconnectAll() {
        val snapshot = synchronized(lock) {
            val copy = ArrayList(sessions.entries)
            sessions.clear()
            copy
        }
        for ((serverId, manager) in snapshot) {
            detachBridge(serverId, manager)
            manager.release()
        }
    }

    private fun attachBridge(serverId: String, manager: SessionManager) {
        val bridge = object : SessionObserver {
            override fun onStateChanged(state: SessionState) {
                for (observer in poolObservers) {
                    observer.onSessionStateChanged(serverId, state)
                }
            }

            override fun onSnapshotReceived(snapshot: MetricsSnapshot) {
                for (observer in poolObservers) {
                    observer.onSessionSnapshotReceived(serverId, snapshot)
                }
            }
        }
        bridgedObservers[serverId] = bridge
        manager.addObserver(bridge)
    }

    private fun detachBridge(serverId: String, manager: SessionManager) {
        val bridge = bridgedObservers.remove(serverId)
        if (bridge != null) {
            manager.removeObserver(bridge)
        }
    }
}
