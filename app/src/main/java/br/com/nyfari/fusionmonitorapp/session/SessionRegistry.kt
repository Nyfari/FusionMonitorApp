package br.com.nyfari.fusionmonitorapp.session

import android.content.Context
import br.com.nyfari.fusionmonitorapp.storage.AndroidCredentialStore
import br.com.nyfari.fusionmonitorapp.transport.OkHttpWebSocketTransport

/**
 * Mantém uma instância ativa de [SessionManager] durante rotações de tela (retrato ↔ paisagem),
 * evitando queda de conexão WebSocket e perda do histórico de gráficos ao girar o aparelho.
 */
object SessionRegistry {
    @Volatile
    private var instance: SessionManager? = null

    fun obtain(context: Context, clientVersion: String): SessionManager {
        val existing = instance
        if (existing != null) return existing
        return synchronized(this) {
            instance ?: SessionManager(
                transport = OkHttpWebSocketTransport(AndroidSessionLogger),
                credentialStore = AndroidCredentialStore(context.applicationContext),
                clientVersion = clientVersion,
                logger = AndroidSessionLogger
            ).also { instance = it }
        }
    }
}
