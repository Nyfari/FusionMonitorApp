package br.com.nyfari.fusionmonitorapp.ui.pairing

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Sobreposição leve em `Canvas` com máscara escura e mira de cantos ciano para leitura de QR Code.
 */
class QrViewfinderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val maskPaint = Paint().apply {
        color = Color.argb(165, 11, 14, 20)
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#263042")
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }

    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = dp(3.5f)
        strokeCap = Paint.Cap.ROUND
    }

    private val frameRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val side = (minOf(w, h) * 0.68f).coerceAtMost(dp(290f))
        val left = (w - side) / 2f
        val top = (h - side) / 2f
        val right = left + side
        val bottom = top + side
        frameRect.set(left, top, right, bottom)

        // Máscara ao redor do quadrado de leitura (sem Xfermode pesado na API 17)
        canvas.drawRect(0f, 0f, w, top, maskPaint)
        canvas.drawRect(0f, bottom, w, h, maskPaint)
        canvas.drawRect(0f, top, left, bottom, maskPaint)
        canvas.drawRect(right, top, w, bottom, maskPaint)

        canvas.drawRect(frameRect, borderPaint)

        val cornerLen = dp(26f)
        // Canto superior esquerdo
        canvas.drawLine(left, top, left + cornerLen, top, cornerPaint)
        canvas.drawLine(left, top, left, top + cornerLen, cornerPaint)
        // Canto superior direito
        canvas.drawLine(right - cornerLen, top, right, top, cornerPaint)
        canvas.drawLine(right, top, right, top + cornerLen, cornerPaint)
        // Canto inferior esquerdo
        canvas.drawLine(left, bottom, left + cornerLen, bottom, cornerPaint)
        canvas.drawLine(left, bottom - cornerLen, left, bottom, cornerPaint)
        // Canto inferior direito
        canvas.drawLine(right - cornerLen, bottom, right, bottom, cornerPaint)
        canvas.drawLine(right, bottom - cornerLen, right, bottom, cornerPaint)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
