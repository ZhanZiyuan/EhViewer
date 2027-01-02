package com.hippo.ehviewer.coil

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

internal interface WebPCodec<T : Any> : AutoCloseable {
    val loopCount: Int
    fun advance(reset: Boolean): Long
    fun hardware(): T?
    fun software(reuse: T?): T
    fun readback(image: T): T
}

internal fun canUseWebPHardware(width: Int, height: Int, threshold: Int): Boolean = width in 1..threshold && height in 1..threshold && width.toLong() * height <= 1024 * 1024

// Only the worker touches the back slot until it publishes ready under the draw lock.
// The displayed slot remains pinned during draw. A wrapped hardware buffer is immutable.
internal class WebPPlayback<T : Any>(
    private val codec: WebPCodec<T>,
    private val wakeAt: (Long) -> Unit,
    private val unschedule: () -> Unit,
    private val onFailure: (Throwable) -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) : AutoCloseable {
    private class Slot<T : Any> {
        var image: T? = null
        var hardware = false
        var duration = 0L
        var last = false
    }

    private val scope = CoroutineScope(dispatcher)
    private var current = Slot<T>()
    private var back = Slot<T>()
    private var ready = false
    private var decoding = false
    private var closed = false
    private var reset = false
    private var loops = 0
    private var deadline: Long? = null
    private var remaining: Long? = null

    @Volatile
    private var hardwareAllowed = true

    @Volatile
    var running = false
        private set

    init {
        try {
            // The preview may be drawn to a software canvas before start().
            decode(current, false, false)
        } catch (failure: Throwable) {
            codec.close()
            throw failure
        }
    }

    private fun decode(slot: Slot<T>, restart: Boolean, hardwareCanvas: Boolean) {
        val timing = codec.advance(restart)
        slot.duration = timing.toInt().toLong().coerceAtLeast(1L)
        slot.last = timing ushr 32 != 0L
        if (slot.hardware) {
            slot.image = null
            slot.hardware = false
        }
        if (hardwareCanvas && hardwareAllowed) {
            slot.image = null
            val image = try {
                codec.hardware()
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
            if (image != null) {
                slot.image = image
                slot.hardware = true
                return
            }
            hardwareAllowed = false
        }
        // Recopy the same libwebp canvas even if wrapping or unlocking failed.
        slot.image = codec.software(slot.image)
    }

    fun trimMemory() {
        // Keep displayed and pending frames alive. Future frames reuse software slots.
        hardwareAllowed = false
    }

    @Synchronized
    fun start() {
        if (!closed) running = true
    }

    @Synchronized
    fun pause(now: Long) {
        if (!running) return
        running = false
        remaining = deadline?.let { (it - now).coerceAtLeast(0L) }
        deadline = null
        unschedule()
    }

    private fun prefetch(hardwareCanvas: Boolean) {
        decoding = true
        val restart = reset
        scope.launch {
            try {
                decode(back, restart, hardwareCanvas)
                synchronized(this@WebPPlayback) {
                    decoding = false
                    if (closed) return@launch
                    ready = true
                    if (running) deadline?.let(wakeAt)
                }
            } catch (failure: Throwable) {
                synchronized(this@WebPPlayback) {
                    decoding = false
                    if (closed) return@launch
                    running = false
                    reset = true
                    deadline = null
                    remaining = null
                }
                if (failure !is CancellationException) onFailure(failure)
            }
        }
    }

    @Synchronized
    fun draw(now: Long, hardwareCanvas: Boolean, visible: Boolean = true, render: (T) -> Unit) {
        if (closed) return
        if (!hardwareCanvas) hardwareAllowed = false
        // Reader visibility controls animation, even a partially visible page needs pixels.
        if (visible && running) {
            val due = deadline ?: if (reset) now else now + (remaining ?: current.duration)
            remaining = null
            deadline = due
            if (ready && now >= due) {
                if (reset) {
                    loops = 0
                } else if (current.last) {
                    loops++
                }
                reset = false
                current = back.also { back = current }
                ready = false
                deadline = now + current.duration
            }
            val last = !reset && current.last && codec.loopCount > 0 && loops + 1 >= codec.loopCount
            if (last) {
                val end = checkNotNull(deadline)
                if (now < end) {
                    wakeAt(end)
                } else {
                    running = false
                    reset = true
                    deadline = null
                }
            } else if (!decoding && !ready) {
                prefetch(hardwareCanvas)
            } else if (ready) {
                wakeAt(due)
            }
        }
        if (current.hardware && !hardwareCanvas) {
            current.image = codec.readback(checkNotNull(current.image))
            current.hardware = false
        }
        render(checkNotNull(current.image))
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            running = false
        }
        try {
            unschedule()
        } finally {
            // Never join while holding the draw lock. A worker may be publishing its result.
            runBlocking { scope.coroutineContext.job.cancelAndJoin() }
            current.image = null
            back.image = null
            codec.close()
        }
    }
}
