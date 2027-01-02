package com.hippo.ehviewer.ktor

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OkHttpTransportTest {
    @Test
    fun resolvesIpv4AndIpv6OverLoopback() = runBlocking {
        for (literal in listOf("127.0.0.1", "::1")) {
            withServer(literal) { server ->
                server.createContext("/") { it.respond(literal) }
                for (cancellable in listOf(false, true)) {
                    client(server.dns, cancellable = cancellable).use { client ->
                        assertEquals(literal, client.get(server.url).bodyAsText())
                    }
                }
            }
        }
    }

    @Test
    fun cronetRequiresBothSupportAndOptInAndCanFallBack() {
        var attempts = 0
        var failures = 0
        fun choose(available: Boolean, enabled: Boolean, fail: Boolean = false) = createTransport(
            cronetEnabled = enabled,
            cronet = {
                if (available) {
                    attempts++
                    check(!fail)
                    "Cronet"
                } else {
                    null
                }
            },
            onCronetFailure = { failures++ },
        ) { "OkHttp" }

        assertEquals("OkHttp", choose(false, true))
        assertEquals("OkHttp", choose(true, false))
        assertEquals(0, attempts)
        assertEquals("Cronet", choose(true, true))
        assertEquals("OkHttp", choose(true, true, fail = true))
        assertEquals(2, attempts)
        assertEquals(1, failures)
    }

    @Test
    fun anUnmarkedReadIsNotRetriedAndAMarkedReadStopsAfterOneRetry() = runBlocking {
        val lookups = AtomicInteger()
        val failure = Dns {
            lookups.incrementAndGet()
            throw UnknownHostException(it)
        }
        client(failure).use { client ->
            val url = "http://transport.test/"
            assertTrue(runCatching { client.get(url) }.exceptionOrNull() is UnknownHostException)
            assertEquals(1, lookups.get())
            assertTrue(runCatching { client.get(url) { allowReadTransportRetry() } }.exceptionOrNull() is UnknownHostException)
            assertEquals(3, lookups.get())
        }
    }

    private class PendingDns : Dns {
        val calls = Channel<Query>(Channel.UNLIMITED)

        override fun lookup(hostname: String): List<InetAddress> = error("Expected the cancellable DNS API")

        override fun newCall(request: Dns.Request) = Query(request)

        inner class Query(override val request: Dns.Request) : Dns.Call {
            val cancelled = CompletableDeferred<Unit>()
            private lateinit var callback: Dns.Callback

            override fun enqueue(callback: Dns.Callback) {
                this.callback = callback
                calls.trySend(this).getOrThrow()
            }

            fun answer(address: InetAddress) {
                callback.onRecords(this, false, listOf(Dns.Record.IpAddress(request.hostname, address)))
                callback.onRecords(this, true, emptyList())
            }

            override fun cancel() {
                cancelled.complete(Unit)
            }

            override fun isCanceled() = cancelled.isCompleted
        }
    }

    @Test
    fun cancellationReachesOnlyTheMatchingInFlightDnsCall() = runBlocking {
        val dns = PendingDns()
        withServer { server ->
            val requests = AtomicInteger()
            server.createContext("/") {
                requests.incrementAndGet()
                it.respond("ready")
            }
            client(dns).use { client ->
                withTimeout(5_000) {
                    val request = launch { client.get(server.url) }
                    val first = dns.calls.receive()
                    val other = async { client.get(server.url).bodyAsText() }
                    val second = dns.calls.receive()
                    request.cancelAndJoin()
                    first.cancelled.await()
                    assertTrue(request.isCancelled)
                    first.answer(server.address.address)
                    assertTrue(!second.isCanceled())
                    second.answer(server.address.address)
                    assertEquals("ready", other.await())
                    assertEquals(1, requests.get())
                }
            }
        }
    }

    @Test
    fun timeoutAlsoReleasesThePendingDnsCall() = runBlocking {
        val dns = PendingDns()
        client(dns).use { client ->
            withTimeout(5_000) {
                val failure = runCatching {
                    client.get("http://transport.test/") { timeout { requestTimeoutMillis = 500 } }
                }.exceptionOrNull()
                assertTrue(failure is HttpRequestTimeoutException)
                dns.calls.receive().cancelled.await()
            }
        }
    }

    @Test
    fun redirectPolicyAndCookiesSurviveTheDnsChange() = runBlocking {
        withServer { server ->
            server.createContext("/start") {
                it.responseHeaders.add("Location", "/end")
                it.responseHeaders.add("Set-Cookie", "session=synthetic; Path=/; HttpOnly")
                it.sendResponseHeaders(302, -1)
                it.close()
            }
            server.createContext("/end") { it.respond(it.requestHeaders.getFirst("Cookie").orEmpty()) }
            client(server.dns, redirect = false).use { client ->
                assertEquals(302, client.get("${server.url}/start").status.value)
            }
            client(server.dns).use { client ->
                assertEquals("session=synthetic", client.get("${server.url}/start").bodyAsText())
            }
        }
    }

    @Test
    fun retriesAnOptedInReadAfterDnsFailure() = runBlocking {
        withServer { server ->
            val lookups = AtomicInteger()
            val requests = AtomicInteger()
            server.createContext("/") {
                requests.incrementAndGet()
                it.respond("ready")
            }
            val dns = Dns { hostname ->
                if (lookups.incrementAndGet() == 1) throw UnknownHostException(hostname)
                listOf(server.address.address)
            }
            client(dns).use { client ->
                assertEquals("ready", client.get(server.url) { allowReadTransportRetry() }.bodyAsText())
                assertEquals(2, lookups.get())
                assertEquals(1, requests.get())
            }
        }
    }

    @Test
    fun doesNotResendAPostAfterTheServerReadsItsBody() = runBlocking {
        withServer { server ->
            val submitted = CompletableDeferred<String>()
            val requests = AtomicInteger()
            server.createContext("/") { exchange ->
                requests.incrementAndGet()
                submitted.complete(exchange.requestBody.bufferedReader().use { it.readText() })
                exchange.close()
            }
            client(server.dns).use { client ->
                val failure = runCatching {
                    client.post(server.url) {
                        setBody("synthetic form")
                        allowReadTransportRetry()
                    }
                }.exceptionOrNull()
                assertTrue(failure is IOException)
                assertEquals("synthetic form", withTimeout(5_000) { submitted.await() })
                assertEquals(1, requests.get())
            }
        }
    }

    @Test
    fun retainsSessionCookieAndCanReadAgainAfterAnIncompleteBody() = runBlocking {
        withServer { server ->
            val reads = AtomicInteger()
            val bytes = "complete image bytes".encodeToByteArray()
            server.createContext("/session") {
                it.responseHeaders.add("Set-Cookie", "session=synthetic; Path=/; HttpOnly")
                it.respond("signed in")
            }
            server.createContext("/image") { exchange ->
                if (exchange.requestHeaders.getFirst("Cookie") != "session=synthetic") {
                    exchange.sendResponseHeaders(401, -1)
                    exchange.close()
                } else {
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.use {
                        exchange.responseBody.write(if (reads.incrementAndGet() == 1) bytes.copyOf(3) else bytes)
                    }
                }
            }
            client(server.dns).use { client ->
                assertEquals("signed in", client.get("${server.url}/session").bodyAsText())
                val failure = runCatching { client.get("${server.url}/image").body<ByteArray>() }.exceptionOrNull()
                assertTrue(failure is IOException)
                assertArrayEquals(bytes, client.get("${server.url}/image").body<ByteArray>())
                assertEquals(2, reads.get())
            }
        }
    }

    @Test
    fun timesOutAndCancelsWhileWaitingForAResponse() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val releaseTimedOut = CountDownLatch(1)
        val releaseCancelled = CountDownLatch(1)
        withServer { server ->
            server.createContext("/timeout") {
                it.use { releaseTimedOut.await(5, TimeUnit.SECONDS) }
            }
            server.createContext("/cancel") {
                it.use {
                    started.complete(Unit)
                    releaseCancelled.await(5, TimeUnit.SECONDS)
                }
            }
            client(server.dns).use { client ->
                try {
                    val timeout = runCatching {
                        client.get("${server.url}/timeout") { timeout { requestTimeoutMillis = 500 } }
                    }.exceptionOrNull()
                    assertTrue(timeout is HttpRequestTimeoutException)
                    releaseTimedOut.countDown()
                    val request = launch {
                        client.get("${server.url}/cancel")
                        error("The request returned before cancellation")
                    }
                    withTimeout(5_000) { started.await() }
                    request.cancelAndJoin()
                    assertTrue(request.isCancelled)
                } finally {
                    releaseTimedOut.countDown()
                    releaseCancelled.countDown()
                }
            }
        }
    }

    private fun client(dns: Dns, redirect: Boolean = true, cancellable: Boolean = true) = HttpClient(OkHttp) {
        followRedirects = redirect
        engine {
            configureClient()
            config {
                if (cancellable) cancellableDns(dns) else dns(dns)
                proxy(Proxy.NO_PROXY)
            }
        }
        installSafeReadRetry()
        install(HttpCookies)
        install(HttpTimeout)
    }

    private suspend fun withServer(address: String = "127.0.0.1", exercise: suspend (HttpServer) -> Unit) {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName(address), 0), 0)
        server.start()
        try {
            exercise(server)
        } finally {
            server.stop(0)
        }
    }

    private val HttpServer.url get() = "http://transport.test:${address.port}"
    private val HttpServer.dns get() = Dns { listOf(address.address) }

    private fun HttpExchange.respond(body: String) {
        val bytes = body.encodeToByteArray()
        sendResponseHeaders(200, bytes.size.toLong())
        use { responseBody.write(bytes) }
    }
}
