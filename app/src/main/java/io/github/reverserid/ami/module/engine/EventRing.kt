package io.github.reverserid.ami.module.engine

import io.github.reverserid.ami.proto.DxProto
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Engine-side event buffering (PROTOCOL.md §2.6, v1.1): interceptors only enqueue; this class
 * applies the per-second rate limit and the 250 ms debounce, and ships batches to the app via
 * the provider `events` method. The bounded event ring itself lives app-side in v1.1 — the
 * queue here is hard-capped so an unreachable app cannot grow engine memory without bound.
 */
class EventRing(private val engine: HookEngine) {

    private val queue = ConcurrentLinkedQueue<JSONObject>()
    private val droppedTotal = AtomicLong(0L)
    private val emittedTotal = AtomicLong(0L)
    private val flushScheduled = AtomicBoolean(false)
    private val rateLock = Any()
    private var windowStartMs = 0L
    private var windowCount = 0

    /**
     * True when one more event may be emitted in the current 1 s window
     * ([DxProto.EVENT_RATE_LIMIT]); otherwise the event is counted as dropped.
     */
    fun tryAcquirePermit(): Boolean {
        val now = System.currentTimeMillis()
        synchronized(rateLock) {
            if (now - windowStartMs >= 1000L) {
                windowStartMs = now
                windowCount = 0
            }
            if (windowCount >= DxProto.EVENT_RATE_LIMIT) {
                droppedTotal.incrementAndGet()
                return false
            }
            windowCount++
            return true
        }
    }

    /** Enqueue an event that already passed the rate limiter. */
    fun offer(event: JSONObject) {
        queue.add(event)
        emittedTotal.incrementAndGet()
        when (event.optString("type")) {
            DxProto.EVT_ERROR, DxProto.EVT_EVAL -> requestImmediateFlush()
            else -> requestDebouncedFlush()
        }
        // Hard bound in case the app is unreachable: drop oldest beyond 2x the app-side ring.
        while (queue.size > DxProto.MAX_EVENTS * 2) {
            queue.poll() ?: break
        }
    }

    /** Total events enqueued since engine start (reported as `eventCount`). */
    fun emittedCount(): Long = emittedTotal.get()

    private fun requestDebouncedFlush() {
        if (flushScheduled.compareAndSet(false, true)) {
            engine.scheduleFlush {
                flushScheduled.set(false)
                flushNow()
            }
        }
    }

    private fun requestImmediateFlush() {
        engine.scheduleFlushImmediately { flushNow() }
    }

    /**
     * Drains the queue and sends one batch via the provider. Runs on the scheduler thread.
     * Best-effort telemetry: on delivery failure events are re-queued (bounded), never grown
     * unboundedly and never re-sent in a tight loop.
     */
    fun flushNow() {
        val batch = ArrayList<JSONObject>(16)
        while (batch.size < DxProto.MAX_EVENTS) {
            val event = queue.poll() ?: break
            batch.add(event)
        }
        val dropped = droppedTotal.getAndSet(0L)
        if (dropped > 0L) batch.add(droppedEvent(dropped))
        if (batch.isEmpty()) return

        val arr = JSONArray()
        batch.forEach { arr.put(it) }
        if (!engine.sendEvents(arr.toString())) {
            var requeued = 0
            for (event in batch) {
                if (event.optString("type") == DxProto.EVT_SYSTEM && event.has("dropped")) {
                    droppedTotal.addAndGet(event.optLong("dropped"))
                    continue
                }
                if (requeued < DxProto.MAX_EVENTS) {
                    queue.add(event)
                    requeued++
                }
            }
            while (queue.size > DxProto.MAX_EVENTS * 2) {
                queue.poll() ?: break
            }
        }
    }

    /** One `type:"system"` event reporting the number of rate-limited events (§2.6). */
    private fun droppedEvent(count: Long): JSONObject = engine.baseEvent(DxProto.EVT_SYSTEM)
        .put("msg", "dropped $count events (rate limit)")
        .put("dropped", count)
}
