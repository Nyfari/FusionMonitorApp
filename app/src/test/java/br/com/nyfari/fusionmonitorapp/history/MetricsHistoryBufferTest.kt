package br.com.nyfari.fusionmonitorapp.history

import br.com.nyfari.fusionmonitorapp.protocol.CpuMetrics
import br.com.nyfari.fusionmonitorapp.protocol.FrameMetrics
import br.com.nyfari.fusionmonitorapp.protocol.GpuMetrics
import br.com.nyfari.fusionmonitorapp.protocol.MemoryMetrics
import br.com.nyfari.fusionmonitorapp.protocol.MetricsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MetricsHistoryBufferTest {

    private fun snapshot(
        seq: Long,
        ts: Long,
        hardwareValid: Boolean = true,
        cpuUsage: Double = 10.0,
        cpuTempC: Double? = null,
        gpuUsage: Double? = 20.0,
        fps: Double? = 60.0,
        p99Ms: Double? = 20.0
    ): MetricsSnapshot = MetricsSnapshot(
        schema = 1,
        seq = seq,
        ts = ts,
        hardwareValid = hardwareValid,
        cpu = CpuMetrics(
            name = "CPU",
            usage = cpuUsage,
            freqMHz = 3200.0,
            tempC = cpuTempC,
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
            vendor = "AMD",
            model = "RX",
            usage = gpuUsage,
            tempC = 45.0,
            hotspotC = 50.0,
            freqMHz = 1800.0,
            powerW = 100.0,
            fanRpm = 0.0,
            voltageMv = 900.0,
            vramUsedMB = 2048.0,
            vramTotalMB = 8192,
            driver = "1.0"
        ),
        memory = MemoryMetrics(
            totalBytes = 16_000_000_000L,
            usedBytes = 8_000_000_000L,
            freeBytes = 8_000_000_000L,
            usage = 50.0
        ),
        frame = FrameMetrics(
            active = fps != null,
            pid = if (fps != null) 100L else 0L,
            process = if (fps != null) "game.exe" else "",
            api = "Vulkan",
            fps = fps,
            frameTimeMs = if (fps != null) 1000.0 / fps else null,
            frameTimeP99Ms = p99Ms,
            presentMode = "",
            source = "PresentMon/ETW",
            status = ""
        )
    )

    @Test
    fun ringBuffer_wrapsAroundAndPreservesChronologicalOrder() {
        val buffer = MetricsHistoryBuffer(capacity = 3)

        assertEquals(HistoryPushResult.APPENDED, buffer.push(snapshot(seq = 1, ts = 1000, cpuUsage = 10.0)))
        assertEquals(HistoryPushResult.APPENDED, buffer.push(snapshot(seq = 2, ts = 2000, cpuUsage = 20.0)))
        assertEquals(HistoryPushResult.APPENDED, buffer.push(snapshot(seq = 3, ts = 3000, cpuUsage = 30.0)))
        assertEquals(HistoryPushResult.APPENDED, buffer.push(snapshot(seq = 4, ts = 4000, cpuUsage = 40.0)))

        assertEquals(3, buffer.size)
        val points = buffer.getPoints(MetricSeries.CPU_USAGE)
        assertEquals(listOf(2000L, 3000L, 4000L), points.map { it.timestampMs })
        assertEquals(listOf(20f, 30f, 40f), points.map { it.value })

        val outTs = LongArray(3)
        val outVals = FloatArray(3)
        val copied = buffer.copySeriesInto(MetricSeries.CPU_USAGE, outTs, outVals)
        assertEquals(3, copied)
        assertEquals(2000L, outTs[0])
        assertEquals(40f, outVals[2], 0.001f)
    }

    @Test
    fun seqRules_handlesDuplicatesGapsResetAndHardwareNotReady() {
        val buffer = MetricsHistoryBuffer(capacity = 10)

        // hardwareValid=false não entra no histórico
        assertEquals(
            HistoryPushResult.HARDWARE_NOT_READY,
            buffer.push(snapshot(seq = 1, ts = 1000, hardwareValid = false, cpuUsage = 0.0))
        )
        assertEquals(0, buffer.size)

        assertEquals(HistoryPushResult.APPENDED, buffer.push(snapshot(seq = 5, ts = 2000, cpuUsage = 25.0)))
        assertEquals(HistoryPushResult.DUPLICATE_IGNORED, buffer.push(snapshot(seq = 5, ts = 2000, cpuUsage = 99.0)))
        assertEquals(HistoryPushResult.APPENDED_WITH_GAP, buffer.push(snapshot(seq = 8, ts = 5000, cpuUsage = 35.0)))
        assertEquals(2, buffer.size)

        // seq diminuiu (desktop reiniciou) -> limpa histórico anterior
        assertEquals(HistoryPushResult.RESET_AND_APPENDED, buffer.push(snapshot(seq = 1, ts = 9000, cpuUsage = 12.0)))
        assertEquals(1, buffer.size)
        assertEquals(1L, buffer.lastSeq)
        assertEquals(12f, buffer.getPoints(MetricSeries.CPU_USAGE).single().value, 0.001f)
    }

    @Test
    fun nullableSensors_areStoredAsNaNAndOnePercentLowIsComputed() {
        val buffer = MetricsHistoryBuffer(capacity = 5)
        buffer.push(
            snapshot(
                seq = 1,
                ts = 1000,
                cpuTempC = null,
                gpuUsage = 0.0,
                fps = 100.0,
                p99Ms = 12.5
            )
        )

        assertTrue(buffer.getPoints(MetricSeries.CPU_TEMP_C).single().value.isNaN())
        assertEquals(0f, buffer.getPoints(MetricSeries.GPU_USAGE).single().value, 0.001f)
        assertEquals(80f, buffer.getPoints(MetricSeries.ONE_PERCENT_LOW_FPS).single().value, 0.001f)
    }
}
