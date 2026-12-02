package br.com.nyfari.fusionmonitorapp.ui.common

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.widget.TextView
import androidx.annotation.RequiresApi

/**
 * Carregador e cache em memória das fontes Oxanium (números/títulos técnicos) e Manrope (texto)
 * a partir de `assets/fonts/` via [Typeface.createFromAsset], garantindo compatibilidade total
 * desde o Android 4.2 (API 17), onde `res/font` ainda não existe.
 *
 * Também aplica algarismos tabulares (`tnum`) de forma segura na API 21+ para impedir que os
 * números oscilem horizontalmente a cada atualização de telemetria.
 */
object AppFonts {

    private const val PATH_OXANIUM_MEDIUM = "fonts/Oxanium-Medium.ttf"
    private const val PATH_OXANIUM_SEMIBOLD = "fonts/Oxanium-SemiBold.ttf"
    private const val PATH_OXANIUM_BOLD = "fonts/Oxanium-Bold.ttf"

    private const val PATH_MANROPE_MEDIUM = "fonts/Manrope-Medium.ttf"
    private const val PATH_MANROPE_SEMIBOLD = "fonts/Manrope-SemiBold.ttf"
    private const val PATH_MANROPE_BOLD = "fonts/Manrope-Bold.ttf"

    @Volatile private var oxaniumMedium: Typeface? = null
    @Volatile private var oxaniumSemiBold: Typeface? = null
    @Volatile private var oxaniumBold: Typeface? = null

    @Volatile private var manropeMedium: Typeface? = null
    @Volatile private var manropeSemiBold: Typeface? = null
    @Volatile private var manropeBold: Typeface? = null

    fun oxaniumMedium(context: Context): Typeface =
        oxaniumMedium ?: load(context, PATH_OXANIUM_MEDIUM, Typeface.SANS_SERIF).also { oxaniumMedium = it }

    fun oxaniumSemiBold(context: Context): Typeface =
        oxaniumSemiBold ?: load(context, PATH_OXANIUM_SEMIBOLD, Typeface.DEFAULT_BOLD).also { oxaniumSemiBold = it }

    fun oxaniumBold(context: Context): Typeface =
        oxaniumBold ?: load(context, PATH_OXANIUM_BOLD, Typeface.DEFAULT_BOLD).also { oxaniumBold = it }

    fun manropeMedium(context: Context): Typeface =
        manropeMedium ?: load(context, PATH_MANROPE_MEDIUM, Typeface.SANS_SERIF).also { manropeMedium = it }

    fun manropeSemiBold(context: Context): Typeface =
        manropeSemiBold ?: load(context, PATH_MANROPE_SEMIBOLD, Typeface.SANS_SERIF).also { manropeSemiBold = it }

    fun manropeBold(context: Context): Typeface =
        manropeBold ?: load(context, PATH_MANROPE_BOLD, Typeface.DEFAULT_BOLD).also { manropeBold = it }

    /**
     * Aplica Oxanium (Bold ou SemiBold) com algarismos tabulares (`tnum` na API 21+).
     */
    fun applyNumeric(view: TextView, bold: Boolean = true) {
        val ctx = view.context
        view.typeface = if (bold) oxaniumBold(ctx) else oxaniumSemiBold(ctx)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            Api21FontFeatureHelper.applyTabularNumbers(view)
        }
    }

    /**
     * Aplica Manrope (Medium, SemiBold ou Bold) para rótulos e textos de interface.
     */
    fun applyText(view: TextView, weight: Int = 600) {
        val ctx = view.context
        view.typeface = when {
            weight >= 700 -> manropeBold(ctx)
            weight >= 600 -> manropeSemiBold(ctx)
            else -> manropeMedium(ctx)
        }
    }

    private fun load(context: Context, assetPath: String, fallback: Typeface): Typeface {
        return try {
            Typeface.createFromAsset(context.applicationContext.assets, assetPath)
        } catch (_: Throwable) {
            fallback
        }
    }
}

/**
 * Isola chamadas da API 21 (`fontFeatureSettings`) em classe separada para evitar falhas
 * de verificação Dalvik no Android 4.2 (API 17).
 */
@RequiresApi(Build.VERSION_CODES.LOLLIPOP)
private object Api21FontFeatureHelper {
    fun applyTabularNumbers(view: TextView) {
        view.fontFeatureSettings = "tnum"
    }
}
