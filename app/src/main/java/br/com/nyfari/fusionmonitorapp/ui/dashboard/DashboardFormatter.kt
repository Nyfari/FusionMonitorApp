package br.com.nyfari.fusionmonitorapp.ui.dashboard

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Nível térmico de cor conforme `docs/nyfusion-mobile.html` (`>= 85°C` crítico, `>= 75°C` atenção).
 */
enum class ThermalLevel {
    NORMAL,
    HOT,
    CRITICAL
}

/**
 * Formatadores pt-BR puros para exibição das métricas do protocolo v1 no Dashboard.
 */
object DashboardFormatter {

    private val PT_BR = Locale("pt", "BR")
    private const val BYTES_PER_GIB = 1024.0 * 1024.0 * 1024.0
    private const val MIB_PER_GIB = 1024.0

    fun thermalLevel(tempC: Double?): ThermalLevel {
        val t = tempC ?: return ThermalLevel.NORMAL
        return when {
            t >= 85.0 -> ThermalLevel.CRITICAL
            t >= 75.0 -> ThermalLevel.HOT
            else -> ThermalLevel.NORMAL
        }
    }

    fun formatIntervalLabel(intervalMs: Int): String {
        val seconds = intervalMs / 1000.0
        val decimals = if (intervalMs % 100 != 0) 2 else 1
        return String.format(PT_BR, "%.${decimals}f s", seconds)
    }

    fun formatInteger(value: Double?): String =
        if (value == null || !value.isFinite()) "—" else value.roundToInt().toString()

    fun formatOneDecimal(value: Double?): String =
        if (value == null || !value.isFinite()) "—" else String.format(PT_BR, "%.1f", value)

    fun formatGhz(freqMHz: Double): String =
        String.format(PT_BR, "%.2f GHz", freqMHz / 1000.0)

    fun formatTemp(tempC: Double?): String =
        if (tempC == null || !tempC.isFinite()) "—" else "${tempC.roundToInt()}°C"

    fun formatWatts(watts: Double?): String =
        if (watts == null || !watts.isFinite()) "—" else "${watts.roundToInt()} W"

    fun formatRpm(rpm: Double?): String =
        if (rpm == null || !rpm.isFinite()) "—" else "${rpm.roundToInt()} RPM"

    fun formatGibFromBytes(bytes: Long): String =
        String.format(PT_BR, "%.1f GiB", bytes / BYTES_PER_GIB)

    fun formatVramSummary(usedMiB: Double?, totalMiB: Int): String {
        if (usedMiB == null || !usedMiB.isFinite() || totalMiB <= 0) return "—"
        val usedGib = usedMiB / MIB_PER_GIB
        val totalGib = totalMiB / MIB_PER_GIB
        val pct = ((usedMiB / totalMiB.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        return String.format(PT_BR, "%.1f / %.1f GiB · %d%%", usedGib, totalGib, pct)
    }

    /**
     * Formata apenas a quantidade de VRAM atualmente em uso (ex.: `4,2 GiB`), para destaque no Modo Relógio.
     */
    fun formatVramUsed(usedMiB: Double?): String {
        if (usedMiB == null || !usedMiB.isFinite()) return "—"
        return String.format(PT_BR, "%.1f GiB", usedMiB / MIB_PER_GIB)
    }

    /**
     * Formata o total e o percentual de uso de VRAM (ex.: `/ 12,0 GiB · 35%`), para subtítulo no Modo Relógio.
     */
    fun formatVramTotalAndPercent(usedMiB: Double?, totalMiB: Int): String {
        if (totalMiB <= 0) return "—"
        val totalGib = totalMiB / MIB_PER_GIB
        if (usedMiB == null || !usedMiB.isFinite()) {
            return String.format(PT_BR, "/ %.1f GiB", totalGib)
        }
        val pct = ((usedMiB / totalMiB.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        return String.format(PT_BR, "/ %.1f GiB · %d%%", totalGib, pct)
    }

    fun formatRamSummary(usedBytes: Long, totalBytes: Long): String {
        if (totalBytes <= 0L) return "—"
        return String.format(
            PT_BR,
            "%.1f / %.1f GiB",
            usedBytes / BYTES_PER_GIB,
            totalBytes / BYTES_PER_GIB
        )
    }

    /**
     * Formata o total e percentual da memória RAM (ex.: `/ 31,8 GiB · 40%`), para subtítulo no Modo Relógio.
     */
    fun formatRamTotalAndPercent(totalBytes: Long, usagePercent: Double): String {
        if (totalBytes <= 0L) return "—"
        val totalGib = totalBytes / BYTES_PER_GIB
        if (!usagePercent.isFinite()) {
            return String.format(PT_BR, "/ %.1f GiB", totalGib)
        }
        val pct = usagePercent.roundToInt().coerceIn(0, 100)
        return String.format(PT_BR, "/ %.1f GiB · %d%%", totalGib, pct)
    }
}
