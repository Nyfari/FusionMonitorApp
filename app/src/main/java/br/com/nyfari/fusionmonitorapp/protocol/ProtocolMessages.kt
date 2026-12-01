package br.com.nyfari.fusionmonitorapp.protocol

/**
 * Mensagens enviadas pelo servidor desktop NyFusion Monitor para o app mobile (§7).
 * Tipos desconhecidos são representados por [Unknown] para permitir evolução aditiva sem quebras.
 */
sealed class ServerMessage {

    data class Hello(
        val protocol: Int,
        val schema: Int,
        val app: String,
        val appVersion: String,
        val machine: String,
        val serverId: String,
        val authMethods: List<String>,
        val pairingOpen: Boolean,
        val intervalsMs: List<Int>,
        val defaultIntervalMs: Int,
        val currentIntervalMs: Int,
        val authTimeoutMs: Long
    ) : ServerMessage() {

        /**
         * Avalia compatibilidade entre as versões anunciadas pelo desktop e as suportadas pelo app (§11).
         */
        fun checkCompatibility(
            supportedProtocol: Int = ProtocolConstants.SUPPORTED_PROTOCOL_VERSION,
            supportedSchema: Int = ProtocolConstants.SUPPORTED_SCHEMA_VERSION
        ): VersionCompatibility = when {
            protocol > supportedProtocol || schema > supportedSchema -> VersionCompatibility.APP_OUTDATED
            protocol < supportedProtocol || schema < supportedSchema -> VersionCompatibility.DESKTOP_OUTDATED
            else -> VersionCompatibility.COMPATIBLE
        }
    }

    /**
     * Resposta de autenticação ou pareamento bem-sucedido (§7.7).
     * [toString] redige o campo [token] para impedir vazamento acidental em logs (SE-07).
     */
    data class AuthOk(
        val deviceId: String,
        val deviceName: String,
        val newPairing: Boolean,
        val token: String?,
        val serverId: String,
        val intervalMs: Int,
        val intervalsMs: List<Int>
    ) : ServerMessage() {
        override fun toString(): String =
            "AuthOk(deviceId=$deviceId, deviceName=$deviceName, newPairing=$newPairing, " +
                "token=${if (token != null) "<REDACTED>" else "null"}, serverId=$serverId, " +
                "intervalMs=$intervalMs, intervalsMs=$intervalsMs)"
    }

    data class Snapshot(
        val intervalMs: Int,
        val id: String?,
        val data: MetricsSnapshot
    ) : ServerMessage()

    data class IntervalAck(
        val id: String?,
        val requestedMs: Int,
        val effectiveMs: Int
    ) : ServerMessage()

    data class IntervalChanged(
        val effectiveMs: Int,
        val reason: String
    ) : ServerMessage()

    data class Pong(
        val id: String?,
        val clientTs: Long?,
        val serverTs: Long
    ) : ServerMessage()

    data class Unpaired(
        val deviceId: String
    ) : ServerMessage()

    data class Error(
        val code: String,
        val message: String,
        val fatal: Boolean,
        val id: String?,
        val intervalsMs: List<Int>?
    ) : ServerMessage()

    data class Bye(
        val reason: String
    ) : ServerMessage()

    /**
     * Representa um tipo de mensagem ainda desconhecido por esta versão do app (§7.1).
     */
    data class Unknown(
        val type: String
    ) : ServerMessage()
}

/**
 * Mensagens enviadas pelo app mobile para o servidor desktop (§7).
 * Segredos (`code`, `pin`, `token`) são redigidos em [toString] para proteção de logs (SE-07).
 */
sealed class ClientMessage {

    data class Hello(
        val protocol: Int = ProtocolConstants.SUPPORTED_PROTOCOL_VERSION,
        val client: String = ProtocolConstants.CLIENT_NAME,
        val clientVersion: String
    ) : ClientMessage()

    data class PairWithCode(
        val code: String,
        val deviceName: String
    ) : ClientMessage() {
        override fun toString(): String =
            "PairWithCode(code=<REDACTED>, deviceName=$deviceName)"
    }

    data class PairWithPin(
        val pin: String,
        val deviceName: String
    ) : ClientMessage() {
        override fun toString(): String =
            "PairWithPin(pin=<REDACTED>, deviceName=$deviceName)"
    }

    data class Auth(
        val deviceId: String,
        val token: String
    ) : ClientMessage() {
        override fun toString(): String =
            "Auth(deviceId=$deviceId, token=<REDACTED>)"
    }

    data class SetInterval(
        val intervalMs: Int,
        val id: String? = null
    ) : ClientMessage()

    data class GetSnapshot(
        val id: String? = null
    ) : ClientMessage()

    data class Ping(
        val clientTs: Long,
        val id: String? = null
    ) : ClientMessage()

    object Unpair : ClientMessage() {
        override fun toString(): String = "Unpair"
    }
}
