package br.com.nyfari.fusionmonitorapp.session

import android.content.Context
import br.com.nyfari.fusionmonitorapp.storage.AndroidCredentialStore
import br.com.nyfari.fusionmonitorapp.transport.OkHttpWebSocketTransport

/**
 * Mantém o pool de sessões ativas fora das Activities para sobreviver a rotações de tela
 * (retrato ↔ paisagem) e alternância entre o painel individual e o monitor Multi-PC sem
 * derrubar nem reiniciar conexões WebSocket existentes.
 */
object SessionRegistry {

    @Volatile
    private var poolInstance: MultiPcSessionPool? = null

    @Volatile
    private var pairingInstance: SessionManager? = null

    @Volatile
    private var sharedTransport: OkHttpWebSocketTransport? = null

    /**
     * Obtém o pool compartilhado de sessões independentes (uma por `serverId`).
     */
    fun obtainPool(context: Context, clientVersion: String): MultiPcSessionPool {
        val existing = poolInstance
        if (existing != null) return existing
        val appContext = context.applicationContext
        return synchronized(this) {
            poolInstance ?: MultiPcSessionPool { serverId ->
                val shortId = serverId.take(8).ifBlank { "pc" }
                SessionManager(
                    transport = obtainTransport(),
                    credentialStore = AndroidCredentialStore(appContext),
                    scheduler = ExecutorSessionScheduler(threadName = "nyfm-pc-$shortId"),
                    clientVersion = clientVersion,
                    logger = AndroidSessionLogger
                )
            }.also { poolInstance = it }
        }
    }

    /**
     * Obtém ou cria a sessão dedicada a um PC salvo ([serverId]) no pool compartilhado.
     */
    fun obtainForServer(context: Context, serverId: String, clientVersion: String): SessionManager =
        obtainPool(context, clientVersion).getOrCreateSession(serverId)

    /**
     * Obtém a instância usada para fluxos de pareamento inicial (QR/PIN) antes de conhecer ou
     * persistir o `serverId` definitivo.
     */
    fun obtain(context: Context, clientVersion: String): SessionManager {
        val existing = pairingInstance
        if (existing != null) return existing
        val appContext = context.applicationContext
        return synchronized(this) {
            pairingInstance ?: SessionManager(
                transport = obtainTransport(),
                credentialStore = AndroidCredentialStore(appContext),
                scheduler = ExecutorSessionScheduler(threadName = "nyfm-pair"),
                clientVersion = clientVersion,
                logger = AndroidSessionLogger
            ).also { pairingInstance = it }
        }
    }

    /**
     * Promove a sessão recém-pareada para o pool sob seu [serverId], permitindo abrir o Multi-PC
     * na sequência sem encerrar nem reiniciar a conexão ativa.
     */
    fun promotePairingSession(context: Context, serverId: String, session: SessionManager, clientVersion: String) {
        synchronized(this) {
            if (pairingInstance === session) {
                pairingInstance = null
            }
        }
        obtainPool(context, clientVersion).adoptExistingSession(serverId, session)
    }

    private fun obtainTransport(): OkHttpWebSocketTransport {
        val existing = sharedTransport
        if (existing != null) return existing
        return synchronized(this) {
            sharedTransport ?: OkHttpWebSocketTransport(AndroidSessionLogger).also { sharedTransport = it }
        }
    }
}
