package io.github.reverserid.ami.module.engine

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Log sink exposed to eval payloads (PROTOCOL.md §4). Payloads may call
 * `io.github.reverserid.ami.module.engine.EvalLog.line(String)` from their dex; the engine clears
 * this before every eval and returns the captured lines as `data.logs`.
 *
 * Note: payload dex is loaded with the app classloader as parent, which cannot see module
 * classes. [DexEvaluator] therefore interposes a small parent loader that resolves exactly
 * this class into the current module generation, so the payload always links against the
 * live [EvalLog] regardless of classloader topology.
 */
object EvalLog {
    /** Upper bound per eval, so a runaway payload cannot exhaust memory. */
    private const val MAX_LINES = 1000

    val lines = CopyOnWriteArrayList<String>()

    /** Called by eval payloads. Never throws. */
    @JvmStatic
    fun line(s: String) {
        try {
            if (lines.size < MAX_LINES) lines.add(s)
        } catch (t: Throwable) {
            // Logging must never break the payload that called it.
        }
    }

    fun clear() {
        lines.clear()
    }

    fun snapshot(): List<String> = lines.toList()
}
