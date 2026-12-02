package br.com.nyfari.fusionmonitorapp.ui.multipc

import br.com.nyfari.fusionmonitorapp.protocol.MetricsSnapshot
import br.com.nyfari.fusionmonitorapp.session.ConnectionStatus
import br.com.nyfari.fusionmonitorapp.session.SessionState
import br.com.nyfari.fusionmonitorapp.storage.SavedPc
import java.util.Locale

/**
 * Estado visual de cada cartão de PC na tela de monitoramento múltiplo.
 */
enum class MultiPcCardMode {
    /** Conectado e com jogo/aplicativo 3D ativo (`frame.active == true`). */
    ONLINE_GAMING,

    /** Conectado, sem jogo em execução (`frame.active == false` ou aguardando 1º snapshot). */
    ONLINE_IDLE,

    /** Sem resposta ou em tentativa inicial de conexão/reconexão. */
    RECONNECTING,

    /** Offline (falhas consecutivas de reconexão, desligado ou erro), mantendo backoff em segundo plano. */
    OFFLINE
}

/**
 * Contagem agregada exibida na barra superior ("X online · Y offline").
 */
data class MultiPcSummaryCounts(
    val onlineCount: Int,
    val offlineCount: Int
)

/**
 * Regras puras (independentes de Android) da tela de monitoramento Multi-PC:
 * seleção de até 3 PCs, contagem padrão, desambiguação de nomes repetidos,
 * classificação visual de estado e formatação estrita sem dados fictícios.
 */
object MultiPcLogic {

    const val MAX_VISIBLE_PCS: Int = 3

    /**
     * Classifica o estado visual de um cartão a partir do [SessionState] atual do PC.
     */
    fun resolveCardMode(state: SessionState?): MultiPcCardMode {
        if (state == null) return MultiPcCardMode.OFFLINE
        return when (state.status) {
            ConnectionStatus.ONLINE -> {
                val gameActive = state.latestSnapshot?.frame?.active == true
                if (gameActive) MultiPcCardMode.ONLINE_GAMING else MultiPcCardMode.ONLINE_IDLE
            }

            ConnectionStatus.CONNECTING,
            ConnectionStatus.AUTHENTICATING,
            ConnectionStatus.STALE -> MultiPcCardMode.RECONNECTING

            ConnectionStatus.RECONNECTING -> {
                if (state.serverDisabledHint || state.reconnectAttempt >= 2) {
                    MultiPcCardMode.OFFLINE
                } else {
                    MultiPcCardMode.RECONNECTING
                }
            }

            ConnectionStatus.IDLE,
            ConnectionStatus.ERROR,
            ConnectionStatus.REVOKED,
            ConnectionStatus.UNPAIRED -> MultiPcCardMode.OFFLINE
        }
    }

    /**
     * Calcula a quantidade efetiva de cartões na tela (1..3).
     * - Quando [manualSlots] está em `1..3`, respeita a escolha do usuário (limitada ao total de PCs salvos).
     * - Quando [manualSlots] é `0` (padrão automático), usa o número de PCs online (até 3),
     *   ou até 3 PCs salvos se nenhum estiver online ainda.
     */
    fun resolveEffectiveSlotCount(
        savedPcs: List<SavedPc>,
        statesByServerId: Map<String, SessionState>,
        manualSlots: Int
    ): Int {
        if (savedPcs.isEmpty()) return 0
        val maxAvailable = minOf(MAX_VISIBLE_PCS, savedPcs.size)
        if (manualSlots in 1..MAX_VISIBLE_PCS) {
            return manualSlots.coerceAtMost(maxAvailable)
        }
        val onlineCount = savedPcs.count { pc ->
            statesByServerId[pc.serverId]?.status == ConnectionStatus.ONLINE
        }
        return if (onlineCount > 0) {
            onlineCount.coerceIn(1, maxAvailable)
        } else {
            maxAvailable
        }
    }

    /**
     * Seleciona os PCs a exibir nos cartões (até [slotCount], máximo 3), usando `serverId` como
     * identidade estável:
     * - Se o usuário escolheu PCs específicos ([preferredServerIds]), mantém essa escolha na ordem.
     * - Caso contrário, prioriza os PCs online, depois os que estão conectando/reconectando,
     *   e por fim os offline, preservando a ordem estável dentro de cada grupo.
     */
    fun selectVisiblePcs(
        savedPcs: List<SavedPc>,
        statesByServerId: Map<String, SessionState>,
        preferredServerIds: List<String>,
        slotCount: Int
    ): List<SavedPc> {
        if (savedPcs.isEmpty() || slotCount <= 0) return emptyList()
        val limit = slotCount.coerceIn(1, minOf(MAX_VISIBLE_PCS, savedPcs.size))
        val byId = savedPcs.associateBy { it.serverId }

        val selected = ArrayList<SavedPc>(limit)
        val usedIds = HashSet<String>()

        // 1. Aplica escolhas explícitas do usuário que ainda existem no CredentialStore
        for (preferredId in preferredServerIds) {
            if (selected.size >= limit) break
            val pc = byId[preferredId] ?: continue
            if (usedIds.add(pc.serverId)) {
                selected.add(pc)
            }
        }

        // 2. Completa com os demais PCs priorizando online -> reconectando -> offline
        if (selected.size < limit) {
            val remaining = savedPcs
                .filter { it.serverId !in usedIds }
                .sortedBy { priorityFor(statesByServerId[it.serverId]) }
            for (pc in remaining) {
                if (selected.size >= limit) break
                selected.add(pc)
                usedIds.add(pc.serverId)
            }
        }

        return selected
    }

    /**
     * Conta quantos PCs visíveis estão online vs offline/sem resposta para a barra do topo.
     */
    fun countVisibleStatuses(
        visiblePcs: List<SavedPc>,
        statesByServerId: Map<String, SessionState>
    ): MultiPcSummaryCounts {
        var online = 0
        var offline = 0
        for (pc in visiblePcs) {
            if (statesByServerId[pc.serverId]?.status == ConnectionStatus.ONLINE) {
                online++
            } else {
                offline++
            }
        }
        return MultiPcSummaryCounts(onlineCount = online, offlineCount = offline)
    }

    /**
     * Resolve o rótulo de exibição de cada `serverId` garantindo:
     * - Prioriza o nome mais recente vindo do desktop (`SessionState.pcName`) sobre o salvo.
     * - Quando dois ou mais PCs exibidos possuem o mesmo nome (case-insensitive), adiciona
     *   um sufixo numérico visível (`(1)`, `(2)`, ...) para diferenciá-los sem ambiguidade.
     */
    fun resolveDisplayNames(
        pcs: List<SavedPc>,
        statesByServerId: Map<String, SessionState>
    ): Map<String, String> {
        val rawNames = LinkedHashMap<String, String>(pcs.size)
        val countsByNormalized = HashMap<String, Int>()

        for (pc in pcs) {
            val stateName = statesByServerId[pc.serverId]?.pcName?.trim().orEmpty()
            val baseName = stateName.ifEmpty { pc.pcName.trim() }
            rawNames[pc.serverId] = baseName
            if (baseName.isNotEmpty()) {
                val key = baseName.lowercase(Locale.ROOT)
                countsByNormalized[key] = (countsByNormalized[key] ?: 0) + 1
            }
        }

        val seenIndexByNormalized = HashMap<String, Int>()
        val resolved = LinkedHashMap<String, String>(pcs.size)
        for (pc in pcs) {
            val baseName = rawNames[pc.serverId].orEmpty()
            if (baseName.isEmpty()) {
                resolved[pc.serverId] = ""
                continue
            }
            val key = baseName.lowercase(Locale.ROOT)
            val total = countsByNormalized[key] ?: 1
            if (total > 1) {
                val idx = (seenIndexByNormalized[key] ?: 0) + 1
                seenIndexByNormalized[key] = idx
                resolved[pc.serverId] = "$baseName ($idx)"
            } else {
                resolved[pc.serverId] = baseName
            }
        }
        return resolved
    }

    /**
     * Monta a linha de hardware (`GPU · CPU`) exclusivamente a partir dos campos enviados pelo
     * desktop no snapshot. Retorna `null` quando ambos estiverem ausentes ou `hardwareValid == false`,
     * permitindo ocultar a linha sem exibir texto inventado.
     */
    fun formatHardwareLine(snapshot: MetricsSnapshot?): String? {
        if (snapshot == null || !snapshot.hardwareValid) return null
        val gpu = snapshot.gpu.model.trim()
        val cpu = snapshot.cpu.name.trim()
        return when {
            gpu.isNotEmpty() && cpu.isNotEmpty() -> "$gpu · $cpu"
            gpu.isNotEmpty() -> gpu
            cpu.isNotEmpty() -> cpu
            else -> null
        }
    }

    /**
     * Calcula quantos minutos se passaram desde a última mensagem recebida deste PC no relógio
     * local do app. Retorna `null` quando não há registro prévio ou o intervalo é negativo.
     */
    fun elapsedOfflineMinutes(lastMessageAtMs: Long?, nowMs: Long): Long? {
        if (lastMessageAtMs == null || lastMessageAtMs <= 0L) return null
        val diffMs = nowMs - lastMessageAtMs
        if (diffMs < 0L) return 0L
        return diffMs / 60_000L
    }

    /**
     * Indica se todos os PCs visíveis estão elegíveis para ativação automática do Modo Relógio:
     * pelo menos 1 PC online e nenhum PC com jogo/FPS ativo no momento.
     */
    fun isIdleForAmbient(
        visiblePcs: List<SavedPc>,
        statesByServerId: Map<String, SessionState>
    ): Boolean {
        if (visiblePcs.isEmpty()) return false
        var hasOnline = false
        for (pc in visiblePcs) {
            val state = statesByServerId[pc.serverId] ?: continue
            if (state.status == ConnectionStatus.ONLINE) {
                hasOnline = true
                val frame = state.latestSnapshot?.frame
                val hasActiveGame = frame != null && (
                    frame.active || (frame.fps != null && frame.fps.isFinite() && frame.fps > 0.0)
                    )
                if (hasActiveGame) return false
            }
        }
        return hasOnline
    }

    /**
     * Indica se pelo menos um PC visível possui jogo/FPS ativo (usado para sair do Modo Relógio).
     */
    fun hasAnyActiveGame(
        visiblePcs: List<SavedPc>,
        statesByServerId: Map<String, SessionState>
    ): Boolean {
        for (pc in visiblePcs) {
            val state = statesByServerId[pc.serverId] ?: continue
            if (state.status != ConnectionStatus.ONLINE) continue
            val frame = state.latestSnapshot?.frame ?: continue
            if (frame.active || (frame.fps != null && frame.fps.isFinite() && frame.fps > 0.0)) {
                return true
            }
        }
        return false
    }

    /**
     * Calcula o próximo valor de quantidade de PCs ao tocar no botão da barra superior (1 -> 2 -> 3 -> 1),
     * respeitando o máximo de PCs disponíveis.
     */
    fun nextSlotCount(currentSlots: Int, totalSavedPcs: Int): Int {
        val maxSlots = minOf(MAX_VISIBLE_PCS, totalSavedPcs).coerceAtLeast(1)
        if (maxSlots <= 1) return 1
        return if (currentSlots >= maxSlots) 1 else currentSlots + 1
    }

    private fun priorityFor(state: SessionState?): Int = when (state?.status) {
        ConnectionStatus.ONLINE -> 0
        ConnectionStatus.CONNECTING,
        ConnectionStatus.AUTHENTICATING,
        ConnectionStatus.STALE -> 1
        ConnectionStatus.RECONNECTING -> 2
        else -> 3
    }
}
