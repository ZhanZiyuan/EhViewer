package com.hippo.ehviewer.coil

import java.lang.ref.PhantomReference
import java.lang.ref.ReferenceQueue
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

// The reader closes explicitly. Coil can also discard an unclaimed result after
// decode returns. A queued reference releases its native source pin in that case.
// The release function must never capture the owner.
internal class WebPDecoderLease(owner: Any, val id: Long, private val release: (Long) -> Unit) : PhantomReference<Any>(owner, queue), AutoCloseable {
    init {
        live.add(this)
    }

    override fun close() {
        if (live.remove(this)) {
            clear()
            release(id)
        }
    }

    private companion object {
        val live = ConcurrentHashMap.newKeySet<WebPDecoderLease>()
        val queue = ReferenceQueue<Any>()

        init {
            // Cleaner is unavailable on API 26–32. Block without polling on a shared queue.
            thread(name = "WebP decoder cleanup", isDaemon = true) {
                while (true) {
                    (queue.remove() as WebPDecoderLease).close()
                }
            }
        }
    }
}
