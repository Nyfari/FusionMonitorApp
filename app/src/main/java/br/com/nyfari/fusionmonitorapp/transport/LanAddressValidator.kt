package br.com.nyfari.fusionmonitorapp.transport

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Valida se um host/endereço pertence estritamente à rede local (LAN) ou loopback (§2).
 *
 * Impede que o cliente envie tokens em claro (`ws://`) para endereços públicos na internet
 * (controle de segurança SE-01 / NY-IP-01).
 */
object LanAddressValidator {

    /**
     * Verifica se o texto [rawHost] é um endereço IP privado/LAN válido ou nome local (`localhost` / `*.local`).
     * Aceita IPv6 com ou sem colchetes (`[::1]`, `fe80::1`).
     */
    fun isAllowedHost(rawHost: String?): Boolean {
        val cleaned = normalizeHost(rawHost) ?: return false
        if (cleaned.equals("localhost", ignoreCase = true)) return true
        if (cleaned.endsWith(".local", ignoreCase = true) && cleaned.length > ".local".length) {
            return isValidLocalHostname(cleaned)
        }
        val ipv4Bytes = parseLiteralIpv4(cleaned)
        if (ipv4Bytes != null) {
            return isAllowedIpv4Bytes(ipv4Bytes)
        }
        if (cleaned.contains(':')) {
            return try {
                isAllowedAddress(InetAddress.getByName(cleaned))
            } catch (_: Exception) {
                false
            }
        }
        return false
    }

    /**
     * Valida um [InetAddress] já resolvido contra as faixas permitidas pela §2 do protocolo:
     * `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `169.254.0.0/16`, `127.0.0.0/8`,
     * `::1`, `fe80::/10`, `fc00::/7`.
     */
    fun isAllowedAddress(address: InetAddress): Boolean = when (address) {
        is Inet4Address -> isAllowedIpv4Bytes(address.address)
        is Inet6Address -> isAllowedIpv6Bytes(address.address)
        else -> false
    }

    /**
     * Remove espaços, colchetes externos e sufixo de interface IPv6 (`%wlan0`) que quebra `java.net.URI`.
     */
    fun normalizeHost(rawHost: String?): String? {
        val trimmed = rawHost?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val unwrapped = if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length > 2) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
        val withoutZone = unwrapped.substringBefore('%')
        if (withoutZone.isEmpty()) return null
        // Rejeita caracteres de controle, barra ou arroba que poderiam alterar a URI
        if (withoutZone.any { it <= ' ' || it == '/' || it == '?' || it == '#' || it == '@' || it == '%' }) {
            return null
        }
        return withoutZone
    }

    /**
     * Formata host para uso seguro em URI WebSocket (`ws://<host>:<port><path>`),
     * envolvendo endereços IPv6 literais em colchetes.
     */
    fun formatHostForUri(rawHost: String): String {
        val clean = normalizeHost(rawHost) ?: rawHost.trim()
        return if (clean.contains(':') && !clean.startsWith("[")) "[$clean]" else clean
    }

    private fun isValidLocalHostname(host: String): Boolean {
        val labels = host.split('.')
        if (labels.size < 2) return false
        return labels.all { label ->
            label.isNotEmpty() &&
                label.length <= 63 &&
                label.first() != '-' &&
                label.last() != '-' &&
                label.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }
        }
    }

    private fun parseLiteralIpv4(text: String): ByteArray? {
        val parts = text.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
            val num = part.toIntOrNull() ?: return null
            if (num !in 0..255) return null
            bytes[i] = num.toByte()
        }
        return bytes
    }

    private fun isAllowedIpv4Bytes(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return when {
            b0 == 10 -> true // 10.0.0.0/8
            b0 == 172 && b1 in 16..31 -> true // 172.16.0.0/12
            b0 == 192 && b1 == 168 -> true // 192.168.0.0/16
            b0 == 169 && b1 == 254 -> true // 169.254.0.0/16 (link-local)
            b0 == 127 -> true // 127.0.0.0/8 (loopback)
            else -> false
        }
    }

    private fun isAllowedIpv6Bytes(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return false
        // ::1 (loopback)
        var isLoopback = bytes[15].toInt() == 1
        for (i in 0 until 15) {
            if (bytes[i].toInt() != 0) {
                isLoopback = false
                break
            }
        }
        if (isLoopback) return true

        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        // fe80::/10 (link-local)
        if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true
        // fc00::/7 (ULA)
        if ((b0 and 0xFE) == 0xFC) return true

        // ::ffff:a.b.c.d (IPv4 mapeado em IPv6)
        var isV4Mapped = (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF
        for (i in 0 until 10) {
            if (bytes[i].toInt() != 0) {
                isV4Mapped = false
                break
            }
        }
        if (isV4Mapped) {
            return isAllowedIpv4Bytes(bytes.copyOfRange(12, 16))
        }
        return false
    }
}
