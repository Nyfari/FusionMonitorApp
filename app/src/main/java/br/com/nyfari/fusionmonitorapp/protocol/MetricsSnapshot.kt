package br.com.nyfari.fusionmonitorapp.protocol

/**
 * Snapshot de métricas de hardware e frame conforme Schema v1 (§10).
 *
 * Invariante: campos anuláveis representam sensor indisponível (`null`), nunca zero.
 * Exemplo: `gpu.fanRpm == 0.0` significa ventoinha parada (modo zero-RPM); `null` significa desconhecido.
 */
data class MetricsSnapshot(
    val schema: Int,
    val seq: Long,
    val ts: Long,
    val hardwareValid: Boolean,
    val cpu: CpuMetrics,
    val gpu: GpuMetrics,
    val memory: MemoryMetrics,
    val frame: FrameMetrics
)

data class CpuMetrics(
    val name: String,
    val usage: Double,
    val freqMHz: Double,
    val tempC: Double?,
    val pkgTempC: Double?,
    val powerW: Double?,
    val dramPowerW: Double?,
    val cores: Int,
    val threads: Int,
    val coreTempsC: List<Double>,
    val fans: List<FanReading>,
    val perThread: List<ThreadReading>,
    val source: String
)

data class FanReading(
    val name: String,
    val rpm: Int
)

data class ThreadReading(
    val id: Int,
    val freqMHz: Double,
    val usage: Double
)

data class GpuMetrics(
    val vendor: String,
    val model: String,
    val usage: Double?,
    val tempC: Double?,
    val hotspotC: Double?,
    val freqMHz: Double?,
    val powerW: Double?,
    val fanRpm: Double?,
    val voltageMv: Double?,
    val vramUsedMB: Double?,
    val vramTotalMB: Int,
    val driver: String
)

data class MemoryMetrics(
    val totalBytes: Long,
    val usedBytes: Long,
    val freeBytes: Long,
    val usage: Double
)

data class FrameMetrics(
    val active: Boolean,
    val pid: Long,
    val process: String,
    val api: String,
    val fps: Double?,
    val frameTimeMs: Double?,
    val frameTimeP99Ms: Double?,
    val presentMode: String,
    val source: String,
    val status: String
) {
    /**
     * Calcula o 1% low FPS a partir do percentil 99 do frametime (`1000 / frameTimeP99Ms`, §10.5).
     * Retorna `null` quando não há leitura válida ou quando o valor não é positivo/finito.
     */
    val onePercentLowFps: Double?
        get() {
            val p99 = frameTimeP99Ms ?: return null
            if (!p99.isFinite() || p99 <= 0.0) return null
            return 1000.0 / p99
        }
}
