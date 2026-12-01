package br.com.nyfari.fusionmonitorapp.storage

import br.com.nyfari.fusionmonitorapp.protocol.ProtocolConstants

/**
 * Registro persistido de um PC pareado, indexado por [serverId] (§2 e §12.9).
 * [toString] redige o campo [token] para evitar vazamento acidental em logs (SE-07).
 */
data class SavedPc(
    val serverId: String,
    val deviceId: String,
    val token: String,
    val pcName: String,
    val lastHost: String,
    val lastPort: Int,
    val path: String = ProtocolConstants.DEFAULT_PATH,
    val knownHosts: List<String> = listOf(lastHost),
    val preferredIntervalMs: Int? = null,
    val lastConnectedAtMs: Long = 0L
) {
    /**
     * Monta a lista ordenada de hosts para reconexão (§12.1):
     * último host que funcionou primeiro, seguido pelos demais hosts conhecidos sem duplicatas.
     */
    fun orderedHosts(): List<String> {
        val result = LinkedHashSet<String>()
        if (lastHost.isNotBlank()) result.add(lastHost.trim())
        for (h in knownHosts) {
            val clean = h.trim()
            if (clean.isNotEmpty()) result.add(clean)
        }
        return result.toList()
    }

    override fun toString(): String =
        "SavedPc(serverId=$serverId, deviceId=$deviceId, token=<REDACTED>, pcName=$pcName, " +
            "lastHost=$lastHost, lastPort=$lastPort, path=$path, knownHosts=$knownHosts, " +
            "preferredIntervalMs=$preferredIntervalMs)"
}

/**
 * Contrato de persistência segura de credenciais pareadas por `serverId`.
 */
interface CredentialStore {
    fun getAll(): List<SavedPc>
    fun getByServerId(serverId: String): SavedPc?
    fun save(pc: SavedPc)
    fun remove(serverId: String)
    fun clear()
}

/**
 * Implementação em memória para testes unitários determinísticos na JVM.
 */
class InMemoryCredentialStore : CredentialStore {
    private val map = LinkedHashMap<String, SavedPc>()

    override fun getAll(): List<SavedPc> = map.values.sortedByDescending { it.lastConnectedAtMs }

    override fun getByServerId(serverId: String): SavedPc? = map[serverId]

    override fun save(pc: SavedPc) {
        map[pc.serverId] = pc
    }

    override fun remove(serverId: String) {
        map.remove(serverId)
    }

    override fun clear() {
        map.clear()
    }
}
