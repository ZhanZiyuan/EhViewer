package com.hippo.ehviewer.ktor

import com.ehviewer.core.util.isAtLeastQ
import io.ktor.client.engine.okhttp.OkHttpConfig
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.android.AndroidDns

fun OkHttpConfig.configureClient() {
    config {
        retryOnConnectionFailure(false)
        if (isAtLeastQ) {
            // Keep OkHttp's native DNS calls and service metadata for ECH where supported.
            cancellableDns(AndroidDns())
        }
    }
}

internal fun OkHttpClient.Builder.cancellableDns(resolver: Dns) = apply {
    val listener = DnsCancellation(resolver)
    eventListener(listener)
    dns(listener)
}

// OkHttp 5.5.1 starts the DNS call immediately after dnsStart on the route selection
// thread, but HTTP cancellation does not cancel that call or unblock the route selector.
// Associate only the start event by thread. Track cancellation by HTTP call, never by host.
private class DnsCancellation(private val resolver: Dns) : EventListener(), Dns by resolver {
    private val starting = ThreadLocal<Call>()
    private val pending = ConcurrentHashMap<Call, Query>()

    override fun dnsStart(call: Call, domainName: String) {
        starting.set(call)
    }

    override fun newCall(request: Dns.Request): Dns.Call {
        val owner = starting.get()
        starting.remove()
        val query = resolver.newCall(request)
        if (owner == null) return query
        return object : Dns.Call by query {
            override fun enqueue(callback: Dns.Callback) {
                Query(owner, query, callback).start()
            }
        }
    }

    override fun canceled(call: Call) {
        pending[call]?.cancel()
    }

    private inner class Query(val owner: Call, val query: Dns.Call, val callback: Dns.Callback) : Dns.Callback {
        @Synchronized
        fun start() {
            pending[owner] = this
            try {
                if (owner.isCanceled()) cancel() else query.enqueue(this)
            } catch (e: Exception) {
                pending.remove(owner, this)
                throw e
            }
        }

        @Synchronized
        override fun onRecords(call: Dns.Call, last: Boolean, records: List<Dns.Record>) {
            if (pending[owner] !== this) return
            if (last) pending.remove(owner, this)
            callback.onRecords(call, last, records)
        }

        @Synchronized
        override fun onFailure(call: Dns.Call, e: IOException) {
            if (pending.remove(owner, this)) callback.onFailure(call, e)
        }

        fun cancel() {
            // Dns.Call.cancel() alone need not deliver a terminal callback.
            onFailure(query, IOException("Canceled"))
            query.cancel()
        }
    }
}

internal inline fun <T> createTransport(
    cronetAvailable: Boolean,
    cronetEnabled: Boolean,
    cronet: () -> T,
    onCronetFailure: (Exception) -> Unit,
    okHttp: () -> T,
): T {
    if (cronetAvailable && cronetEnabled) {
        try {
            return cronet()
        } catch (error: Exception) {
            onCronetFailure(error)
        }
    }
    return okHttp()
}
