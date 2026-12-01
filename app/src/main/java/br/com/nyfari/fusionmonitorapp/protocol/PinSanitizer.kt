package br.com.nyfari.fusionmonitorapp.protocol

/**
 * Validação e normalização do PIN de pareamento de 6 dígitos (§5.2).
 *
 * O desktop exibe o PIN agrupado com espaço (ex.: `248 913`), e zeros à esquerda são
 * significativos (`"004219"`). Este utilitário aceita entrada com ou sem espaços/hífens
 * e produz exatamente os 6 dígitos em string para envio no protocolo.
 */
object PinSanitizer {

    /**
     * Remove espaços e hífens e valida se restam exatamente 6 dígitos ASCII (`0`–`9`).
     * Retorna `null` se o PIN for inválido.
     */
    fun normalize(rawInput: String?): String? {
        if (rawInput == null) return null
        val cleaned = buildString(ProtocolConstants.PIN_LENGTH) {
            for (ch in rawInput) {
                when {
                    ch in '0'..'9' -> append(ch)
                    ch == ' ' || ch == '\t' || ch == '-' -> continue
                    else -> return null
                }
            }
        }
        return if (cleaned.length == ProtocolConstants.PIN_LENGTH) cleaned else null
    }

    /**
     * Formata um PIN válido de 6 dígitos para exibição legível (`"248913"` → `"248 913"`).
     */
    fun formatForDisplay(rawInput: String): String {
        val normalized = normalize(rawInput) ?: return rawInput.trim()
        return "${normalized.substring(0, 3)} ${normalized.substring(3, 6)}"
    }
}
