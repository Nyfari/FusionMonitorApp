package br.com.nyfari.fusionmonitorapp.protocol

/**
 * Constantes estáveis do Protocolo Mobile (LAN) v1 do NyFusion Monitor.
 * Referência: docs/protocolo-mobile-v1.md.
 */
object ProtocolConstants {
    const val SUPPORTED_PROTOCOL_VERSION: Int = 1
    const val SUPPORTED_SCHEMA_VERSION: Int = 1
    const val SUPPORTED_QR_VERSION: Int = 1

    const val APP_IDENTIFIER: String = "nyfm"
    const val CLIENT_NAME: String = "NyFusion Mobile"
    const val SUBPROTOCOL: String = "nyfm.v1"

    const val DEFAULT_PORT: Int = 47800
    const val FALLBACK_PORT_END: Int = 47809
    const val DEFAULT_PATH: String = "/nyfm"
    const val MDNS_SERVICE_TYPE: String = "_nyfusion._tcp.local."

    const val DEFAULT_INTERVAL_MS: Int = 1000
    const val DEFAULT_AUTH_TIMEOUT_MS: Long = 10_000L
    const val MAX_DEVICE_NAME_LENGTH: Int = 64
    const val DEFAULT_DEVICE_NAME: String = "Dispositivo"
    const val MAX_CLIENT_MESSAGE_BYTES: Int = 64 * 1024
    const val PIN_LENGTH: Int = 6
}

/**
 * Códigos estáveis retornados em mensagens `error` pelo servidor desktop (§8.1).
 * Decisões de negócio devem sempre usar estes códigos, nunca o texto `message`.
 */
object ProtocolErrorCodes {
    const val BAD_MESSAGE: String = "BAD_MESSAGE"
    const val NOT_AUTHENTICATED: String = "NOT_AUTHENTICATED"
    const val AUTH_FAILED: String = "AUTH_FAILED"
    const val PAIRING_CLOSED: String = "PAIRING_CLOSED"
    const val PAIRING_FAILED: String = "PAIRING_FAILED"
    const val ALREADY_AUTHENTICATED: String = "ALREADY_AUTHENTICATED"
    const val TOO_MANY_CLIENTS: String = "TOO_MANY_CLIENTS"
    const val INVALID_INTERVAL: String = "INVALID_INTERVAL"
    const val UNSUPPORTED_PROTOCOL: String = "UNSUPPORTED_PROTOCOL"
    const val DEVICE_REVOKED: String = "DEVICE_REVOKED"
}

/**
 * Códigos de fechamento WebSocket (RFC 6455 + faixa privada 4400–4429 do protocolo, §8.2).
 */
object WebSocketCloseCodes {
    const val NORMAL: Int = 1000
    const val GOING_AWAY: Int = 1001
    const val PROTOCOL_ERROR: Int = 1002
    const val UNSUPPORTED_DATA: Int = 1003
    const val INVALID_PAYLOAD: Int = 1007
    const val MESSAGE_TOO_BIG: Int = 1009

    const val BAD_MESSAGE_OR_RATE_LIMIT: Int = 4400
    const val AUTH_OR_PAIRING_FAILED: Int = 4401
    const val DEVICE_REVOKED: Int = 4403
    const val UNSUPPORTED_PROTOCOL: Int = 4406
    const val AUTH_TIMEOUT: Int = 4408
    const val REPLACED_BY_NEW_SESSION: Int = 4409
    const val TOO_MANY_CLIENTS: Int = 4429

    /**
     * Indica se o app pode tentar reconexão automática após este código de fechamento (§8.2 e §12.1).
     * Nunca reconecta automaticamente em 1000, erros de protocolo WS, 4401, 4403, 4406 ou 4409.
     */
    fun shouldAutoReconnect(closeCode: Int): Boolean = when (closeCode) {
        NORMAL,
        PROTOCOL_ERROR,
        UNSUPPORTED_DATA,
        INVALID_PAYLOAD,
        MESSAGE_TOO_BIG,
        AUTH_OR_PAIRING_FAILED,
        DEVICE_REVOKED,
        UNSUPPORTED_PROTOCOL,
        REPLACED_BY_NEW_SESSION -> false

        else -> true
    }

    /**
     * Indica se o fechamento exige remoção das credenciais salvas para o `serverId` atual.
     * Nota: para 4401, só deve limpar credenciais quando a tentativa foi autenticação por token (`AUTH_FAILED`).
     */
    fun requiresCredentialResetOnTokenAuth(closeCode: Int): Boolean =
        closeCode == AUTH_OR_PAIRING_FAILED || closeCode == DEVICE_REVOKED
}

/**
 * Resultado da verificação de compatibilidade de versão entre o app mobile e o desktop (§11).
 */
enum class VersionCompatibility {
    COMPATIBLE,
    /** O desktop exige uma versão mais nova de protocolo ou schema: avisar para atualizar o app. */
    APP_OUTDATED,
    /** O desktop está em uma versão antiga: avisar para atualizar o NyFusion Monitor no PC. */
    DESKTOP_OUTDATED
}
