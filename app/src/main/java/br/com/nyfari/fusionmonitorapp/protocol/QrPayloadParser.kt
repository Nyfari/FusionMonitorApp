package br.com.nyfari.fusionmonitorapp.protocol

import org.json.JSONException
import org.json.JSONObject

/**
 * Dados validados extraídos do QR code de pareamento gerado pelo NyFusion Monitor (§5.1).
 * [toString] redige o código de uso único [code] para evitar vazamento em logs (SE-07).
 */
data class QrPayload(
    val version: Int,
    val app: String,
    val name: String,
    val serverId: String,
    val hosts: List<String>,
    val port: Int,
    val path: String,
    val code: String,
    val expiresAtMs: Long
) {
    override fun toString(): String =
        "QrPayload(version=$version, app=$app, name=$name, serverId=$serverId, " +
            "hosts=$hosts, port=$port, path=$path, code=<REDACTED>, expiresAtMs=$expiresAtMs)"
}

/**
 * Resultado tipado da validação do conteúdo lido pela câmera no pareamento via QR (§5.1).
 */
sealed class QrParseResult {
    data class Valid(val payload: QrPayload) : QrParseResult()
    data class WrongApp(val foundApp: String) : QrParseResult()
    data class UnsupportedVersion(val foundVersion: Int) : QrParseResult()
    data class Expired(val payload: QrPayload, val expiredAtMs: Long) : QrParseResult()
    data class InvalidFormat(val reason: String) : QrParseResult()
}

/**
 * Interpreta e valida o payload JSON compacto do QR code do NyFusion Monitor (§5.1).
 * Campos desconhecidos são ignorados para manter compatibilidade com extensões aditivas.
 */
object QrPayloadParser {

    /**
     * Valida o conteúdo bruto do QR comparando `exp` com [nowMs] (Unix ms UTC).
     */
    fun parse(
        rawQrText: String,
        nowMs: Long = System.currentTimeMillis()
    ): QrParseResult {
        val root = try {
            JSONObject(rawQrText.trim())
        } catch (e: JSONException) {
            return QrParseResult.InvalidFormat("QR code não contém JSON válido")
        }

        val app = root.optNullableString("app")?.trim().orEmpty()
        if (app.isEmpty()) {
            return QrParseResult.InvalidFormat("Campo obrigatório 'app' ausente")
        }
        if (app != ProtocolConstants.APP_IDENTIFIER) {
            return QrParseResult.WrongApp(app)
        }

        val version = if (root.has("v") && !root.isNull("v") && root.opt("v") is Number) {
            (root.opt("v") as Number).toInt()
        } else {
            return QrParseResult.InvalidFormat("Campo obrigatório 'v' ausente ou inválido")
        }
        if (version != ProtocolConstants.SUPPORTED_QR_VERSION) {
            return QrParseResult.UnsupportedVersion(version)
        }

        val serverId = root.optNullableString("serverId")?.trim().orEmpty()
        if (serverId.isEmpty()) {
            return QrParseResult.InvalidFormat("Campo obrigatório 'serverId' ausente")
        }

        val code = root.optNullableString("code")?.trim().orEmpty()
        if (code.isEmpty()) {
            return QrParseResult.InvalidFormat("Campo obrigatório 'code' ausente")
        }

        val hosts = root.optStringList("hosts")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (hosts.isEmpty()) {
            return QrParseResult.InvalidFormat("Lista 'hosts' vazia ou ausente")
        }

        val port = if (root.has("port") && !root.isNull("port") && root.opt("port") is Number) {
            (root.opt("port") as Number).toInt()
        } else {
            return QrParseResult.InvalidFormat("Campo obrigatório 'port' ausente ou inválido")
        }
        if (port !in 1..65535) {
            return QrParseResult.InvalidFormat("Porta fora do intervalo válido: $port")
        }

        val rawPath = root.optSafeString("path", ProtocolConstants.DEFAULT_PATH).trim()
        val normalizedPath = when {
            rawPath.isEmpty() -> ProtocolConstants.DEFAULT_PATH
            rawPath.startsWith("/") -> rawPath
            else -> "/$rawPath"
        }

        val expiresAtMs = root.optNullableLong("exp")
            ?: return QrParseResult.InvalidFormat("Campo obrigatório 'exp' ausente ou inválido")

        val name = root.optSafeString("name").trim().ifEmpty { hosts.first() }

        val payload = QrPayload(
            version = version,
            app = app,
            name = name,
            serverId = serverId,
            hosts = hosts,
            port = port,
            path = normalizedPath,
            code = code,
            expiresAtMs = expiresAtMs
        )

        if (expiresAtMs <= nowMs) {
            return QrParseResult.Expired(payload = payload, expiredAtMs = expiresAtMs)
        }

        return QrParseResult.Valid(payload)
    }
}
