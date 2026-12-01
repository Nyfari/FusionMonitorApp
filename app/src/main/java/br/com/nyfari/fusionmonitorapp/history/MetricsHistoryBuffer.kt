package br.com.nyfari.fusionmonitorapp.history

import br.com.nyfari.fusionmonitorapp.protocol.MetricsSnapshot

/**
 * Séries temporais mantidas em memória para renderização de gráficos em tempo real.
 */
enum class MetricSeries {
    CPU_USAGE,
    CPU_TEMP_C,
    GPU_USAGE,
    GPU_TEMP_C,
    MEMORY_USAGE,
    FPS,
    FRAME_TIME_MS,
    ONE_PERCENT_LOW_FPS
}

/**
 * Resultado da inserção de um snapshot no [MetricsHistoryBuffer].
 */
enum class HistoryPushResult {
    /** Amostra inserida normalmente em sequência (`seq == anterior + 1` ou primeira amostra). */
    APPENDED,
    /** Amostra inserida após salto de `seq` (ex.: cliente lento teve snapshots descartados). */
    APPENDED_WITH_GAP,
    /** `seq` diminuiu (desktop reiniciou): buffers foram limpos antes de gravar a nova amostra. */
    RESET_AND_APPENDED,
    /** Snapshot duplicado (`seq == anterior`) descartado sem alterar o histórico. */
    DUPLICATE_IGNORED,
    /** `hardwareValid == false`: snapshot ignorado no histórico para evitar quedas falsas para 0. */
    HARDWARE_NOT_READY
}

/**
 * Ponto cronológico imutável para leitura pela camada de gráficos.
 * [value] pode ser `Float.NaN` quando o sensor estava ausente (`null`) naquele instante.
 */
data class HistoryPoint(
    val timestampMs: Long,
    val value: Float
)

/**
 * Buffer circular de primitivas de tamanho fixo para métricas recebidas até a 2 Hz (500 ms).
 *
 * Projetado para minimizar alocações e pressão de GC em dispositivos antigos (Android 4.2 Dalvik).
 * Invariantes implementadas conforme §10.1 e §14:
 * - Deduplica snapshots com mesmo `seq`.
 * - Limpa todo o histórico quando `seq` diminui (reinício do servidor desktop).
 * - Ignora snapshots com `hardwareValid == false` para não registrar zeros artificiais.
 * - Preserva ausência de sensor (`null`) como `Float.NaN`, distinto de `0f`.
 */
class MetricsHistoryBuffer(
    val capacity: Int = DEFAULT_CAPACITY
) {
    init {
        require(capacity > 0) { "Capacidade do histórico deve ser positiva" }
    }

    private val timestamps = LongArray(capacity)
    private val cpuUsage = FloatArray(capacity)
    private val cpuTempC = FloatArray(capacity)
    private val gpuUsage = FloatArray(capacity)
    private val gpuTempC = FloatArray(capacity)
    private val memoryUsage = FloatArray(capacity)
    private val fps = FloatArray(capacity)
    private val frameTimeMs = FloatArray(capacity)
    private val onePercentLowFps = FloatArray(capacity)

    private var head: Int = 0
    private var count: Int = 0

    /** Último `seq` válido processado, ou `null` quando o buffer está limpo. */
    var lastSeq: Long? = null
        private set

    /** Quantidade atual de amostras armazenadas (0..[capacity]). */
    val size: Int
        get() = count

    /**
     * Registra um novo [MetricsSnapshot] respeitando as regras de ordenação e reinício de `seq`.
     */
    fun push(snapshot: MetricsSnapshot): HistoryPushResult {
        if (!snapshot.hardwareValid) {
            return HistoryPushResult.HARDWARE_NOT_READY
        }

        val previousSeq = lastSeq
        val result = when {
            previousSeq == null -> HistoryPushResult.APPENDED
            snapshot.seq == previousSeq -> return HistoryPushResult.DUPLICATE_IGNORED
            snapshot.seq < previousSeq -> {
                clear()
                HistoryPushResult.RESET_AND_APPENDED
            }
            snapshot.seq > previousSeq + 1L -> HistoryPushResult.APPENDED_WITH_GAP
            else -> HistoryPushResult.APPENDED
        }

        val writeIndex = (head + count) % capacity
        if (count == capacity) {
            head = (head + 1) % capacity
        } else {
            count++
        }

        timestamps[writeIndex] = snapshot.ts
        cpuUsage[writeIndex] = snapshot.cpu.usage.toFloatOrNaN()
        cpuTempC[writeIndex] = snapshot.cpu.tempC.toFloatOrNaN()
        gpuUsage[writeIndex] = snapshot.gpu.usage.toFloatOrNaN()
        gpuTempC[writeIndex] = snapshot.gpu.tempC.toFloatOrNaN()
        memoryUsage[writeIndex] = snapshot.memory.usage.toFloatOrNaN()
        fps[writeIndex] = snapshot.frame.fps.toFloatOrNaN()
        frameTimeMs[writeIndex] = snapshot.frame.frameTimeMs.toFloatOrNaN()
        onePercentLowFps[writeIndex] = snapshot.frame.onePercentLowFps.toFloatOrNaN()

        lastSeq = snapshot.seq
        return result
    }

    /**
     * Limpa todas as amostras armazenadas e reinicia o controle de `seq`.
     */
    fun clear() {
        head = 0
        count = 0
        lastSeq = null
    }

    /**
     * Copia os timestamps (eixo X) e valores da [series] em ordem cronológica para os arrays fornecidos,
     * permitindo desenho em `Canvas` sem alocação por frame.
     *
     * @return quantidade de pontos efetivamente copiados (`min(size, outTimestamps.size, outValues.size)`).
     */
    fun copySeriesInto(
        series: MetricSeries,
        outTimestamps: LongArray,
        outValues: FloatArray
    ): Int {
        val toCopy = minOf(count, outTimestamps.size, outValues.size)
        if (toCopy == 0) return 0
        val source = arrayFor(series)
        val startOffset = count - toCopy
        for (i in 0 until toCopy) {
            val ringIndex = (head + startOffset + i) % capacity
            outTimestamps[i] = timestamps[ringIndex]
            outValues[i] = source[ringIndex]
        }
        return toCopy
    }

    /**
     * Retorna os pontos da [series] em ordem cronológica (mais antigo → mais recente).
     */
    fun getPoints(series: MetricSeries): List<HistoryPoint> {
        if (count == 0) return emptyList()
        val source = arrayFor(series)
        val result = ArrayList<HistoryPoint>(count)
        for (i in 0 until count) {
            val ringIndex = (head + i) % capacity
            result.add(HistoryPoint(timestampMs = timestamps[ringIndex], value = source[ringIndex]))
        }
        return result
    }

    private fun arrayFor(series: MetricSeries): FloatArray = when (series) {
        MetricSeries.CPU_USAGE -> cpuUsage
        MetricSeries.CPU_TEMP_C -> cpuTempC
        MetricSeries.GPU_USAGE -> gpuUsage
        MetricSeries.GPU_TEMP_C -> gpuTempC
        MetricSeries.MEMORY_USAGE -> memoryUsage
        MetricSeries.FPS -> fps
        MetricSeries.FRAME_TIME_MS -> frameTimeMs
        MetricSeries.ONE_PERCENT_LOW_FPS -> onePercentLowFps
    }

    private fun Double?.toFloatOrNaN(): Float {
        if (this == null || !this.isFinite()) return Float.NaN
        return this.toFloat()
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 120
    }
}
