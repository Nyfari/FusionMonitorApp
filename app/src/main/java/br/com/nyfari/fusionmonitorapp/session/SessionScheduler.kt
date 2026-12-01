package br.com.nyfari.fusionmonitorapp.session

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Relógio injetável para testes determinísticos de timeout, RTT e backoff.
 */
interface SessionClock {
    fun nowMs(): Long
}

object SystemSessionClock : SessionClock {
    override fun nowMs(): Long = System.currentTimeMillis()
}

/**
 * Tarefa agendada cancelável.
 */
interface CancellableTask {
    fun cancel()
}

/**
 * Agendador de timers de sessão (watchdog, timeout de auth/pong, backoff de reconexão).
 */
interface SessionScheduler {
    fun schedule(delayMs: Long, action: () -> Unit): CancellableTask
    fun execute(action: () -> Unit)
    fun shutdown()
}

/**
 * Implementação single-thread baseada em [ScheduledExecutorService], serializando todas as
 * transições de estado do [SessionManager] sem condições de corrida.
 */
class ExecutorSessionScheduler(threadName: String = "nyfm-session") : SessionScheduler {

    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, threadName).apply { isDaemon = true }
    }

    override fun schedule(delayMs: Long, action: () -> Unit): CancellableTask {
        val future: ScheduledFuture<*> = executor.schedule(
            {
                try {
                    action()
                } catch (_: Throwable) {
                    // evita derrubar a thread única do agendador
                }
            },
            delayMs.coerceAtLeast(0L),
            TimeUnit.MILLISECONDS
        )
        return object : CancellableTask {
            override fun cancel() {
                future.cancel(false)
            }
        }
    }

    override fun execute(action: () -> Unit) {
        if (!executor.isShutdown) {
            executor.execute {
                try {
                    action()
                } catch (_: Throwable) {
                    // proteção da thread de sessão
                }
            }
        }
    }

    override fun shutdown() {
        executor.shutdownNow()
    }
}
