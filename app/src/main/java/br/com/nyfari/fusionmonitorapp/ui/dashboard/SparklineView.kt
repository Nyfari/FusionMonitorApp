package br.com.nyfari.fusionmonitorapp.ui.dashboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/**
 * Gráfico de linha + área translúcida desenhado diretamente em `Canvas`, sem alocações por frame.
 * Compatível com Android 4.2 (API 17+) e projetado para atualizações contínuas a 500 ms.
 */
class SparklineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var values = FloatArray(120)
    private var pointCount: Int = 0
    private var minRange: Float = 0f
    private var maxRange: Float = 100f
    private var autoRange: Boolean = false

    private val linePath = Path()
    private val areaPath = Path()

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#38BDF8")
    }

    private val areaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(31, 56, 189, 248) // ~12% opacidade conforme nyfusion-mobile.html
    }

    fun setAccentColor(color: Int) {
        linePaint.color = color
        areaPaint.color = Color.argb(
            31,
            Color.red(color),
            Color.green(color),
            Color.blue(color)
        )
        invalidate()
    }

    fun setRange(min: Float, max: Float, auto: Boolean = false) {
        minRange = min
        maxRange = max
        autoRange = auto
    }

    /**
     * Copia os [count] pontos do array de origem para o buffer interno e solicita redesenho.
     */
    fun setData(source: FloatArray, count: Int) {
        if (count > values.size) {
            values = FloatArray(count)
        }
        val clamped = count.coerceAtLeast(0)
        if (clamped > 0) {
            System.arraycopy(source, 0, values, 0, clamped)
        }
        pointCount = clamped
        invalidate()
    }

    fun clear() {
        pointCount = 0
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (pointCount < 2) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        var lo = minRange
        var hi = maxRange
        if (autoRange) {
            var observedMin = Float.POSITIVE_INFINITY
            var observedMax = Float.NEGATIVE_INFINITY
            for (i in 0 until pointCount) {
                val v = values[i]
                if (!v.isNaN()) {
                    if (v < observedMin) observedMin = v
                    if (v > observedMax) observedMax = v
                }
            }
            if (observedMin.isFinite() && observedMax.isFinite()) {
                val pad = ((observedMax - observedMin) * 0.15f).coerceAtLeast(5f)
                lo = (observedMin - pad).coerceAtLeast(0f)
                hi = observedMax + pad
            }
        }
        val span = (hi - lo).coerceAtLeast(1f)
        val padTop = dp(2f)
        val padBottom = dp(2f)
        val usableH = (h - padTop - padBottom).coerceAtLeast(1f)
        val denom = (pointCount - 1).coerceAtLeast(1).toFloat()

        linePath.reset()
        areaPath.reset()

        var inSegment = false
        var segmentStartX = 0f
        var lastX = 0f

        for (i in 0 until pointCount) {
            val v = values[i]
            if (v.isNaN()) {
                if (inSegment) {
                    areaPath.lineTo(lastX, h)
                    areaPath.lineTo(segmentStartX, h)
                    areaPath.close()
                    inSegment = false
                }
                continue
            }
            val x = (i / denom) * w
            val norm = ((v - lo) / span).coerceIn(0f, 1f)
            val y = padTop + usableH * (1f - norm)

            if (!inSegment) {
                linePath.moveTo(x, y)
                areaPath.moveTo(x, y)
                segmentStartX = x
                inSegment = true
            } else {
                linePath.lineTo(x, y)
                areaPath.lineTo(x, y)
            }
            lastX = x
        }

        if (inSegment) {
            areaPath.lineTo(lastX, h)
            areaPath.lineTo(segmentStartX, h)
            areaPath.close()
        }

        canvas.drawPath(areaPath, areaPaint)
        canvas.drawPath(linePath, linePaint)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
