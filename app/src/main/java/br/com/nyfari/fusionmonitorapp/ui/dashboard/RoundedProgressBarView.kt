package br.com.nyfari.fusionmonitorapp.ui.dashboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Barra de progresso horizontal em formato pílula desenhada em `Canvas`, garantindo cantos
 * perfeitamente arredondados mesmo no Android 4.2 (API 17).
 */
class RoundedProgressBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var progressFraction: Float = 0f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#1B2230")
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#34D399")
    }

    private val rect = RectF()

    fun setFillColor(color: Int) {
        fillPaint.color = color
        invalidate()
    }

    fun setProgressPercent(percent: Double) {
        progressFraction = (percent / 100.0).toFloat().coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = h / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)

        val fillW = w * progressFraction
        if (fillW > 0f) {
            rect.set(0f, 0f, fillW.coerceAtLeast(h.coerceAtMost(w)), h)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
        }
    }
}
