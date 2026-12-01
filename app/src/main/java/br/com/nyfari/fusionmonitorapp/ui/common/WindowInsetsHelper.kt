package br.com.nyfari.fusionmonitorapp.ui.common

import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Utilitário de modo tela cheia imersivo (estilo game) e adaptação a recortes de tela (`displayCutout`)
 * compatível do Android 4.2.2 (API 17) ao Android 16 (API 36).
 *
 * Comportamento por nível de API:
 * - **API 30+ (Android 11–16):** `WindowInsetsControllerCompat` com `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`,
 *   ocultando barra de status e barra de navegação até um gesto temporário nas bordas.
 * - **API 19–29 (Android 4.4–10):** `SYSTEM_UI_FLAG_IMMERSIVE_STICKY` + `HIDE_NAVIGATION` + `FULLSCREEN`.
 * - **API 17–18 (Android 4.2.2 — HP 7.1):** `FLAG_FULLSCREEN` (barra de status permanentemente oculta)
 *   + `SYSTEM_UI_FLAG_HIDE_NAVIGATION` + `LOW_PROFILE` com reocultação automática após 2,5 s caso
 *   ocorra algum toque na tela.
 */
object WindowInsetsHelper {

    private const val LEGACY_REHIDE_DELAY_MS = 2_500L

    /**
     * Configura a janela em modo tela cheia imersivo escuro (deve ser chamado em `onCreate` antes de `setContentView`).
     */
    fun enableImmersiveFullscreen(activity: ComponentActivity) {
        activity.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Api28CutoutHelper.allowShortEdgesCutout(activity.window)
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }

        applyImmersiveSystemUi(activity)
        installLegacyAutoRehideListener(activity)
    }

    /**
     * Reaplica o estado imersivo (chamar em `onResume` e em `onWindowFocusChanged(true)`).
     */
    @Suppress("DEPRECATION")
    fun applyImmersiveSystemUi(activity: ComponentActivity) {
        val window = activity.window
        val decorView = window.decorView

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = WindowCompat.getInsetsController(window, decorView)
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            val controller = WindowCompat.getInsetsController(window, decorView)
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        } else {
            // API 17–18 (Android 4.2.2): IMMERSIVE_STICKY não existe; usa FULLSCREEN + HIDE_NAVIGATION + LOW_PROFILE
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            decorView.systemUiVisibility = legacyFullscreenFlags()
        }
    }

    /**
     * Aplica insets apenas de `displayCutout` (notch / furo de câmera) somando ao padding inicial do XML,
     * preservando 100% da área útil em modo tela cheia imersivo sem margens vazias de barras ocultas.
     */
    fun applySystemBarPadding(
        view: View,
        applyLeft: Boolean = true,
        applyTop: Boolean = true,
        applyRight: Boolean = true,
        applyBottom: Boolean = true
    ) {
        val initialLeft = view.paddingLeft
        val initialTop = view.paddingTop
        val initialRight = view.paddingRight
        val initialBottom = view.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(view) { target, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            target.setPadding(
                initialLeft + if (applyLeft) insets.left else 0,
                initialTop + if (applyTop) insets.top else 0,
                initialRight + if (applyRight) insets.right else 0,
                initialBottom + if (applyBottom) insets.bottom else 0
            )
            windowInsets
        }

        if (ViewCompat.isAttachedToWindow(view)) {
            ViewCompat.requestApplyInsets(view)
        } else {
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    ViewCompat.requestApplyInsets(v)
                }

                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        }
    }

    @Suppress("DEPRECATION")
    private fun installLegacyAutoRehideListener(activity: ComponentActivity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) return
        val decorView = activity.window.decorView
        val rehideRunnable = Runnable {
            if (!activity.isFinishing && activity.hasWindowFocus()) {
                decorView.systemUiVisibility = legacyFullscreenFlags()
            }
        }
        decorView.setOnSystemUiVisibilityChangeListener { visibility ->
            decorView.removeCallbacks(rehideRunnable)
            val navVisible = (visibility and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) == 0
            val statusVisible = (visibility and View.SYSTEM_UI_FLAG_FULLSCREEN) == 0
            if (navVisible || statusVisible) {
                decorView.postDelayed(rehideRunnable, LEGACY_REHIDE_DELAY_MS)
            }
        }
        decorView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                v.removeCallbacks(rehideRunnable)
            }
        })
    }

    @Suppress("DEPRECATION")
    private fun legacyFullscreenFlags(): Int =
        View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LOW_PROFILE
}

@RequiresApi(Build.VERSION_CODES.P)
private object Api28CutoutHelper {
    fun allowShortEdgesCutout(window: Window) {
        val params = window.attributes
        params.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        window.attributes = params
    }
}
