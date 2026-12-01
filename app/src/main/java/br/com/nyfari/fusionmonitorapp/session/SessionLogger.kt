package br.com.nyfari.fusionmonitorapp.session

/**
 * Logger injetável de diagnóstico de sessão/rede (sem nunca expor tokens, PINs ou códigos — SE-07).
 */
interface SessionLogger {
    fun d(tag: String, message: String)
    fun w(tag: String, message: String, error: Throwable? = null)
    fun e(tag: String, message: String, error: Throwable? = null)
}

object NoOpSessionLogger : SessionLogger {
    override fun d(tag: String, message: String) = Unit
    override fun w(tag: String, message: String, error: Throwable?) = Unit
    override fun e(tag: String, message: String, error: Throwable?) = Unit
}

/**
 * Logger Android usando `android.util.Log` sob o prefixo `NyFusion` para fácil filtragem no Logcat.
 */
object AndroidSessionLogger : SessionLogger {
    override fun d(tag: String, message: String) {
        android.util.Log.d(tag, message)
    }

    override fun w(tag: String, message: String, error: Throwable?) {
        if (error != null) {
            android.util.Log.w(tag, message, error)
        } else {
            android.util.Log.w(tag, message)
        }
    }

    override fun e(tag: String, message: String, error: Throwable?) {
        if (error != null) {
            android.util.Log.e(tag, message, error)
        } else {
            android.util.Log.e(tag, message)
        }
    }
}
