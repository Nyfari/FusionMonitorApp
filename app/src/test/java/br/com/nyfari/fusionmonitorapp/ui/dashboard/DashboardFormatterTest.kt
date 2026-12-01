package br.com.nyfari.fusionmonitorapp.ui.dashboard

import org.junit.Assert.assertEquals
import org.junit.Test

class DashboardFormatterTest {

    @Test
    fun thermalLevel_followsNyFusionHtmlThresholds() {
        assertEquals(ThermalLevel.NORMAL, DashboardFormatter.thermalLevel(null))
        assertEquals(ThermalLevel.NORMAL, DashboardFormatter.thermalLevel(74.9))
        assertEquals(ThermalLevel.HOT, DashboardFormatter.thermalLevel(75.0))
        assertEquals(ThermalLevel.HOT, DashboardFormatter.thermalLevel(84.9))
        assertEquals(ThermalLevel.CRITICAL, DashboardFormatter.thermalLevel(85.0))
        assertEquals(ThermalLevel.CRITICAL, DashboardFormatter.thermalLevel(95.0))
    }

    @Test
    fun formatters_renderPtBrMetricsAccurately() {
        assertEquals("0,5 s", DashboardFormatter.formatIntervalLabel(500))
        assertEquals("0,75 s", DashboardFormatter.formatIntervalLabel(750))
        assertEquals("1,0 s", DashboardFormatter.formatIntervalLabel(1000))
        assertEquals("2,0 s", DashboardFormatter.formatIntervalLabel(2000))

        assertEquals("2,64 GHz", DashboardFormatter.formatGhz(2640.0))
        assertEquals("42°C", DashboardFormatter.formatTemp(42.2))
        assertEquals("—", DashboardFormatter.formatTemp(null))
        assertEquals("0 RPM", DashboardFormatter.formatRpm(0.0))
        assertEquals("4,0 / 12,0 GiB · 33%", DashboardFormatter.formatVramSummary(4096.0, 12288))
        assertEquals("4,0 GiB", DashboardFormatter.formatVramUsed(4096.0))
        assertEquals("—", DashboardFormatter.formatVramUsed(null))
        assertEquals("/ 12,0 GiB · 33%", DashboardFormatter.formatVramTotalAndPercent(4096.0, 12288))
        assertEquals("/ 12,0 GiB", DashboardFormatter.formatVramTotalAndPercent(null, 12288))
        assertEquals("—", DashboardFormatter.formatVramTotalAndPercent(4096.0, 0))
        assertEquals("12,8 / 31,8 GiB", DashboardFormatter.formatRamSummary(13_759_090_688L, 34_195_185_664L))
        assertEquals("/ 31,8 GiB · 40%", DashboardFormatter.formatRamTotalAndPercent(34_195_185_664L, 40.2))
        assertEquals("—", DashboardFormatter.formatRamTotalAndPercent(0L, 40.2))
    }
}
