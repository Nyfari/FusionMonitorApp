package br.com.nyfari.fusionmonitorapp.session

import br.com.nyfari.fusionmonitorapp.protocol.MetricsSnapshot
import br.com.nyfari.fusionmonitorapp.protocol.ProtocolConstants
import br.com.nyfari.fusionmonitorapp.protocol.VersionCompatibility
import br.com.nyfari.fusionmonitorapp.storage.SavedPc

/**
 * Estado macro da sessão WebSocket com o servidor desktop.
 */
enum class ConnectionStatus {
    IDLE,
    CONNECTING,
    AUTHENTICATING,
    ONLINE,
    STALE,
    RECONNECTING,
    REVOKED,
    UNPAIRED,
    ERROR
}

/**
 * Alvo de conexão/pareamento entregue ao [SessionManager].
 */
sealed class SessionTarget {
    abstract val hosts: List<String>
    abstract val port: Int
    abstract val path: String

    data class PairByCode(
        override val hosts: List<String>,
        override val port: Int,
        override val path: String = ProtocolConstants.DEFAULT_PATH,
        val expectedServerId: String,
        val code: String,
        val deviceName: String,
        val pcNameHint: String
    ) : SessionTarget() {
        override fun toString(): String =
            "PairByCode(hosts=$hosts, port=$port, expectedServerId=$expectedServerId, code=<REDACTED>)"
    }

    data class PairByPin(
        override val hosts: List<String>,
        override val port: Int,
        override val path: String = ProtocolConstants.DEFAULT_PATH,
        val expectedServerId: String? = null,
        val pin: String,
        val deviceName: String,
        val pcNameHint: String = hosts.firstOrNull().orEmpty()
    ) : SessionTarget() {
        override fun toString(): String =
            "PairByPin(hosts=$hosts, port=$port, expectedServerId=$expectedServerId, pin=<REDACTED>)"
    }

    data class ReconnectSaved(
        val pc: SavedPc,
        val requestedIntervalMs: Int? = pc.preferredIntervalMs
    ) : SessionTarget() {
        override val hosts: List<String> get() = pc.orderedHosts()
        override val port: Int get() = pc.lastPort
        override val path: String get() = pc.path
    }
}

/**
 * Estado imutável observado pela camada de interface do usuário.
 */
data class SessionState(
    val status: ConnectionStatus = ConnectionStatus.IDLE,
    val pcName: String = "",
    val serverId: String? = null,
    val deviceId: String? = null,
    val connectedHost: String? = null,
    val connectedPort: Int? = null,
    val effectiveIntervalMs: Int = ProtocolConstants.DEFAULT_INTERVAL_MS,
    val availableIntervalsMs: List<Int> = listOf(500, 750, 1000, 1500, 2000),
    val rttMs: Long? = null,
    val compatibility: VersionCompatibility = VersionCompatibility.COMPATIBLE,
    val desktopVersion: String? = null,
    val latestSnapshot: MetricsSnapshot? = null,
    val reconnectDelaySec: Int? = null,
    val reconnectAttempt: Int = 0,
    val lastMessageAtMs: Long? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val serverDisabledHint: Boolean = false
)
