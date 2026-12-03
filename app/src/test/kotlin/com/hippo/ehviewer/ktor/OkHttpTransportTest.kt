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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.AsyncDns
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
                val resolver = object : AsyncDns {
                    override fun query(hostname: String, callback: AsyncDns.Callback) {
                        callback.onResponse(hostname, listOf(server.address.address))
                    }
                }
                client(AsyncDns.toDns(resolver)).use { client ->
                    assertEquals(literal, client.get(server.url).bodyAsText())
                }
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

    private fun client(dns: Dns) = HttpClient(OkHttp) {
        engine {
            configureClient()
            config {
                dns(dns)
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
