package br.com.nyfari.fusionmonitorapp.discovery

import br.com.nyfari.fusionmonitorapp.protocol.ProtocolConstants
import br.com.nyfari.fusionmonitorapp.transport.LanAddressValidator

/**
 * Instância do NyFusion Monitor descoberta na rede local via mDNS/DNS-SD (`_nyfusion._tcp.local.`).
 */
data class DiscoveredPc(
    val serverId: String,
    val name: String,
    val hosts: List<String>,
    val port: Int,
    val path: String,
    val protocolVersion: Int,
    val schemaVersion: Int,
    val desktopVersion: String
) {
    val primaryHost: String
        get() = hosts.firstOrNull().orEmpty()
}

/**
 * Interpreta TXT records e endereços resolvidos de serviços DNS-SD conforme §3.2.
 *
 * Regras críticas:
 * - Ignora serviços sem `app=nyfm`.
 * - Prioriza os IPs de LAN do TXT `hosts` sobre os endereços resolvidos de `<pc>.local`
 *   (evita cair em adaptadores virtuais Hyper-V/WSL `vEthernet` no Windows).
 * - Filtra qualquer endereço fora da LAN (SE-01).
 */
object MdnsRecordParser {

    fun parse(
        serviceName: String,
        port: Int,
        txtRecords: Map<String, String>,
        resolvedAddresses: List<String>,
        serverHostName: String? = null
    ): DiscoveredPc? {
        if (port !in 1..65535) return null
        val app = txtRecords["app"]?.trim()
        if (app != ProtocolConstants.APP_IDENTIFIER) return null

        val serverId = txtRecords["id"]?.trim().orEmpty()
        if (serverId.isEmpty()) return null

        val orderedHosts = LinkedHashSet<String>()

        // 1. Prioridade máxima: TXT `hosts` (IPs IPv4 de LAN já filtrados pelo desktop)
        txtRecords["hosts"]?.split(',')?.forEach { raw ->
            val clean = LanAddressValidator.normalizeHost(raw)
            if (clean != null && LanAddressValidator.isAllowedHost(clean)) {
                orderedHosts.add(clean)
            }
        }

        // 2. Endereços resolvidos pelo DNS-SD (filtrados para LAN)
        for (addr in resolvedAddresses) {
            val clean = LanAddressValidator.normalizeHost(addr)
            if (clean != null && LanAddressValidator.isAllowedHost(clean)) {
                orderedHosts.add(clean)
            }
        }

        // 3. Hostname `<pc>.local` como último fallback
        val cleanServerHost = serverHostName?.trim()?.removeSuffix(".")
        if (!cleanServerHost.isNullOrEmpty() && LanAddressValidator.isAllowedHost(cleanServerHost)) {
            orderedHosts.add(cleanServerHost)
        }

        if (orderedHosts.isEmpty()) return null

        val rawPath = txtRecords["path"]?.trim().orEmpty()
        val path = when {
            rawPath.isEmpty() -> ProtocolConstants.DEFAULT_PATH
            rawPath.startsWith("/") -> rawPath
            else -> "/$rawPath"
        }

        val name = txtRecords["name"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: serviceName.removePrefix("NyFusion Monitor (").removeSuffix(")").ifBlank { orderedHosts.first() }

        return DiscoveredPc(
            serverId = serverId,
            name = name,
            hosts = orderedHosts.toList(),
            port = port,
            path = path,
            protocolVersion = txtRecords["proto"]?.trim()?.toIntOrNull()
                ?: ProtocolConstants.SUPPORTED_PROTOCOL_VERSION,
            schemaVersion = txtRecords["schema"]?.trim()?.toIntOrNull()
                ?: ProtocolConstants.SUPPORTED_SCHEMA_VERSION,
            desktopVersion = txtRecords["ver"]?.trim().orEmpty()
        )
    }
}
