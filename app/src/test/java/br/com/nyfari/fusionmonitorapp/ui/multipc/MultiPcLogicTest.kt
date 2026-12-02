package br.com.nyfari.fusionmonitorapp.ui.multipc

import br.com.nyfari.fusionmonitorapp.protocol.CpuMetrics
import br.com.nyfari.fusionmonitorapp.protocol.FrameMetrics
import br.com.nyfari.fusionmonitorapp.protocol.GpuMetrics
import br.com.nyfari.fusionmonitorapp.protocol.MemoryMetrics
import br.com.nyfari.fusionmonitorapp.protocol.MetricsSnapshot
import br.com.nyfari.fusionmonitorapp.session.ConnectionStatus
import br.com.nyfari.fusionmonitorapp.session.SessionState
import br.com.nyfari.fusionmonitorapp.storage.SavedPc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiPcLogicTest {

    private fun savedPc(id: String, name: String, host: String = "192.168.0.10"): SavedPc =
        SavedPc(
            serverId = id,
            deviceId = "dev-$id",
            token = "tok-$id",
            pcName = name,
            lastHost = host,
            lastPort = 47800
        )

    private fun sampleSnapshot(
        hardwareValid: Boolean = true,
        gpuModel: String = "GPU-Model-A",
        cpuName: String = "CPU-Model-A",
        gameActive: Boolean = true,
        process: String = "game.exe"
    ): MetricsSnapshot = MetricsSnapshot(
        schema = 1,
        seq = 1L,
        ts = 1_000L,
        hardwareValid = hardwareValid,
        cpu = CpuMetrics(
            name = cpuName,
            usage = 30.0,
            freqMHz = 3200.0,
            tempC = 55.0,
            pkgTempC = null,
            powerW = null,
            dramPowerW = null,
            cores = 8,
            threads = 16,
            coreTempsC = emptyList(),
            fans = emptyList(),
            perThread = emptyList(),
            source = ""
        ),
        gpu = GpuMetrics(
            vendor = "VendorA",
            model = gpuModel,
            usage = 70.0,
            tempC = 64.0,
            hotspotC = null,
            freqMHz = null,
            powerW = null,
            fanRpm = null,
            voltageMv = null,
            vramUsedMB = 4096.0,
            vramTotalMB = 8192,
            driver = ""
        ),
        memory = MemoryMetrics(
            totalBytes = 16L * 1024 * 1024 * 1024,
            usedBytes = 8L * 1024 * 1024 * 1024,
            freeBytes = 8L * 1024 * 1024 * 1024,
            usage = 50.0
        ),
        frame = FrameMetrics(
            active = gameActive,
            pid = if (gameActive) 1234L else 0L,
            process = if (gameActive) process else "",
            api = if (gameActive) "Direct3D 12" else "",
            fps = if (gameActive) 90.0 else null,
            frameTimeMs = if (gameActive) 11.1 else null,
            frameTimeP99Ms = if (gameActive) 14.0 else null,
            presentMode = "",
            source = "",
            status = ""
        )
    )

    @Test
    fun resolveDisplayNames_differentiatesDuplicateNamesCaseInsensitive_andUpdatesFromSessionState() {
        val pc1 = savedPc("id-1", "Estacao")
        val pc2 = savedPc("id-2", "estacao")
        val pc3 = savedPc("id-3", "Antigo")

        val states = mapOf(
            "id-1" to SessionState(status = ConnectionStatus.ONLINE, pcName = "Estacao"),
            "id-2" to SessionState(status = ConnectionStatus.ONLINE, pcName = "Estacao"),
            "id-3" to SessionState(status = ConnectionStatus.ONLINE, pcName = "Renomeado")
        )

        val names = MultiPcLogic.resolveDisplayNames(listOf(pc1, pc2, pc3), states)
        assertEquals("Estacao (1)", names["id-1"])
        assertEquals("Estacao (2)", names["id-2"])
        assertEquals("Renomeado", names["id-3"])
    }

    @Test
    fun selectVisiblePcs_prioritizesOnlineWhenMoreThanThreeSaved() {
        val pcs = listOf(
            savedPc("s1", "A"),
            savedPc("s2", "B"),
            savedPc("s3", "C"),
            savedPc("s4", "D")
        )
        val states = mapOf(
            "s1" to SessionState(status = ConnectionStatus.RECONNECTING, reconnectAttempt = 3),
            "s2" to SessionState(status = ConnectionStatus.ONLINE),
            "s3" to SessionState(status = ConnectionStatus.ONLINE),
            "s4" to SessionState(status = ConnectionStatus.ONLINE)
        )

        val slots = MultiPcLogic.resolveEffectiveSlotCount(pcs, states, manualSlots = 0)
        assertEquals(3, slots)

        val visible = MultiPcLogic.selectVisiblePcs(pcs, states, preferredServerIds = emptyList(), slotCount = slots)
        assertEquals(listOf("s2", "s3", "s4"), visible.map { it.serverId })
    }

    @Test
    fun selectVisiblePcs_respectsExplicitUserSelection() {
        val pcs = listOf(
            savedPc("s1", "A"),
            savedPc("s2", "B"),
            savedPc("s3", "C"),
            savedPc("s4", "D")
        )
        val states = mapOf(
            "s1" to SessionState(status = ConnectionStatus.ONLINE),
            "s2" to SessionState(status = ConnectionStatus.ONLINE)
        )

        val visible = MultiPcLogic.selectVisiblePcs(
            savedPcs = pcs,
            statesByServerId = states,
            preferredServerIds = listOf("s4", "s3"),
            slotCount = 2
        )
        assertEquals(listOf("s4", "s3"), visible.map { it.serverId })
    }

    @Test
    fun resolveEffectiveSlotCount_defaultsToOnlineCountUpToThree() {
        val pcs = listOf(savedPc("s1", "A"), savedPc("s2", "B"), savedPc("s3", "C"))
        val states = mapOf(
            "s1" to SessionState(status = ConnectionStatus.ONLINE),
            "s2" to SessionState(status = ConnectionStatus.ONLINE),
            "s3" to SessionState(status = ConnectionStatus.RECONNECTING, reconnectAttempt = 2)
        )

        assertEquals(2, MultiPcLogic.resolveEffectiveSlotCount(pcs, states, manualSlots = 0))
        assertEquals(3, MultiPcLogic.resolveEffectiveSlotCount(pcs, states, manualSlots = 3))
        assertEquals(1, MultiPcLogic.resolveEffectiveSlotCount(pcs, states, manualSlots = 1))
    }

    @Test
    fun formatHardwareLine_hidesEmptyFieldsAndNeverInventsPlaceholders() {
        assertEquals(
            "GPU-Model-A · CPU-Model-A",
            MultiPcLogic.formatHardwareLine(sampleSnapshot(gpuModel = "GPU-Model-A", cpuName = "CPU-Model-A"))
        )
        assertEquals(
            "CPU-Model-A",
            MultiPcLogic.formatHardwareLine(sampleSnapshot(gpuModel = "", cpuName = "CPU-Model-A"))
        )
        assertEquals(
            "GPU-Model-A",
            MultiPcLogic.formatHardwareLine(sampleSnapshot(gpuModel = "GPU-Model-A", cpuName = "   "))
        )
        assertNull(MultiPcLogic.formatHardwareLine(sampleSnapshot(gpuModel = "", cpuName = "")))
        assertNull(MultiPcLogic.formatHardwareLine(sampleSnapshot(hardwareValid = false)))
        assertNull(MultiPcLogic.formatHardwareLine(null))
    }

    @Test
    fun resolveCardMode_mapsGamingIdleReconnectingAndOfflineAccurately() {
        assertEquals(
            MultiPcCardMode.ONLINE_GAMING,
            MultiPcLogic.resolveCardMode(
                SessionState(status = ConnectionStatus.ONLINE, latestSnapshot = sampleSnapshot(gameActive = true))
            )
        )
        assertEquals(
            MultiPcCardMode.ONLINE_IDLE,
            MultiPcLogic.resolveCardMode(
                SessionState(status = ConnectionStatus.ONLINE, latestSnapshot = sampleSnapshot(gameActive = false))
            )
        )
        assertEquals(
            MultiPcCardMode.RECONNECTING,
            MultiPcLogic.resolveCardMode(SessionState(status = ConnectionStatus.STALE))
        )
        assertEquals(
            MultiPcCardMode.RECONNECTING,
            MultiPcLogic.resolveCardMode(SessionState(status = ConnectionStatus.RECONNECTING, reconnectAttempt = 1))
        )
        assertEquals(
            MultiPcCardMode.OFFLINE,
            MultiPcLogic.resolveCardMode(SessionState(status = ConnectionStatus.RECONNECTING, reconnectAttempt = 2))
        )
        assertEquals(
            MultiPcCardMode.OFFLINE,
            MultiPcLogic.resolveCardMode(SessionState(status = ConnectionStatus.ERROR))
        )
    }

    @Test
    fun elapsedOfflineMinutes_calculatesLocalDeltaSafely() {
        assertNull(MultiPcLogic.elapsedOfflineMinutes(null, 1_000_000L))
        assertEquals(0L, MultiPcLogic.elapsedOfflineMinutes(1_000_000L, 1_030_000L))
        assertEquals(5L, MultiPcLogic.elapsedOfflineMinutes(1_000_000L, 1_300_000L))
    }

    @Test
    fun nextSlotCount_cyclesCorrectly() {
        assertEquals(2, MultiPcLogic.nextSlotCount(1, 3))
        assertEquals(3, MultiPcLogic.nextSlotCount(2, 3))
        assertEquals(1, MultiPcLogic.nextSlotCount(3, 3))
        assertEquals(2, MultiPcLogic.nextSlotCount(1, 2))
        assertEquals(1, MultiPcLogic.nextSlotCount(2, 2))
        assertEquals(1, MultiPcLogic.nextSlotCount(1, 1))
    }

    @Test
    fun ambientIdleDetection_requiresAtLeastOneOnlineAndNoActiveGame() {
        val pcs = listOf(savedPc("s1", "A"), savedPc("s2", "B"))

        // Todos offline -> não entra automaticamente no modo relógio
        val allOff = mapOf(
            "s1" to SessionState(status = ConnectionStatus.RECONNECTING, reconnectAttempt = 3),
            "s2" to SessionState(status = ConnectionStatus.ERROR)
        )
        assertFalse(MultiPcLogic.isIdleForAmbient(pcs, allOff))
        assertFalse(MultiPcLogic.hasAnyActiveGame(pcs, allOff))

        // 1 online sem jogo + 1 offline -> elegível para modo relógio
        val idleAndOff = mapOf(
            "s1" to SessionState(status = ConnectionStatus.ONLINE, latestSnapshot = sampleSnapshot(gameActive = false)),
            "s2" to SessionState(status = ConnectionStatus.RECONNECTING, reconnectAttempt = 3)
        )
        assertTrue(MultiPcLogic.isIdleForAmbient(pcs, idleAndOff))
        assertFalse(MultiPcLogic.hasAnyActiveGame(pcs, idleAndOff))

        // 1 online em jogo + 1 online sem jogo -> sai/bloqueia modo relógio
        val oneGaming = mapOf(
            "s1" to SessionState(status = ConnectionStatus.ONLINE, latestSnapshot = sampleSnapshot(gameActive = false)),
            "s2" to SessionState(status = ConnectionStatus.ONLINE, latestSnapshot = sampleSnapshot(gameActive = true))
        )
        assertFalse(MultiPcLogic.isIdleForAmbient(pcs, oneGaming))
        assertTrue(MultiPcLogic.hasAnyActiveGame(pcs, oneGaming))
    }
}
