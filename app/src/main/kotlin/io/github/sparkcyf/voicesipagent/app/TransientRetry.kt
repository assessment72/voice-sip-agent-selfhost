package io.github.sparkcyf.voicesipagent.app

import java.io.IOException

/** Retries a call that failed for a reason that usually clears by itself (timeouts, HTTP 429/500/502/503/504). */
internal object TransientRetry {
    fun isTransient(error: Throwable): Boolean {
        if (error is IOException) return true
        val text = generateSequence(error) { it.cause }.joinToString(" ") { it.message.orEmpty() }
        return Regex("""\b(429|500|502|503|504)\b""").containsMatchIn(text)
    }

    /** Runs [block] up to [retries] + 1 times; non-transient errors are thrown at once, the last error after the final try. */
    fun <T> run(retries: Int = 1, delayMs: Long = 2_500, sleeper: (Long) -> Unit = Thread::sleep, block: () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: Exception) {
                if (attempt >= retries || !isTransient(e)) throw e
                attempt++
                sleeper(delayMs * attempt)
            }
        }
    }
}
