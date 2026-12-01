package br.com.nyfari.fusionmonitorapp.ui.dashboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import br.com.nyfari.fusionmonitorapp.protocol.ThreadReading

/**
 * Equalizador compacto de barras verticais para uso por thread lógica da CPU (`cpu.perThread`),
 * fiel ao elemento `.thr` de `docs/nyfusion-mobile.html`.
 */
class ThreadBarsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var usages = FloatArray(0)
    private var threadCount: Int = 0

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(217, 56, 189, 248) // #38BDF8 com ~85% opacidade
    }

    private val rect = RectF()

    fun setThreads(threads: List<ThreadReading>) {
        val count = threads.size
        if (count > usages.size) {
            usages = FloatArray(count)
        }
        for (i in 0 until count) {
            usages[i] = threads[i].usage.toFloat().coerceIn(0f, 100f)
        }
        threadCount = count
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (threadCount <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val gap = dp(3f)
        val minBarH = dp(3f)
        val radius = dp(2f)
        val totalGap = gap * (threadCount - 1)
        val barWidth = ((w - totalGap) / threadCount).coerceAtLeast(dp(2f))

        var x = 0f
        for (i in 0 until threadCount) {
            val pct = (usages[i] / 100f).coerceIn(0f, 1f)
            val barH = (h * pct).coerceAtLeast(minBarH)
            rect.set(x, h - barH, x + barWidth, h)
            canvas.drawRoundRect(rect, radius, radius, barPaint)
            x += barWidth + gap
        }
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
