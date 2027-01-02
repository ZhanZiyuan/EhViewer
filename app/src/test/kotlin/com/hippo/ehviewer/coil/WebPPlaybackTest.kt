package com.hippo.ehviewer.coil

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebPPlaybackTest {
    private class Pixel(var value: Int, val hardware: Boolean)

    private class Codec(override val loopCount: Int = 0) : WebPCodec<Pixel> {
        var index = -1
        var advances = 0
        var allocations = 0
        var hardwareAttempts = 0
        var readbacks = 0
        var closes = 0
        var failBitmapAt = -1
        var write: () -> Pixel? = { Pixel(index, true) }

        override fun advance(reset: Boolean): Long {
            check(closes == 0)
            advances++
            index = if (reset) 0 else (index + 1) % 3
            return when (index) {
                0 -> 17L
                1 -> 40L
                else -> 9L or (1L shl 32)
            }
        }

        override fun software(reuse: Pixel?): Pixel {
            check(index != failBitmapAt)
            val pixel = reuse ?: Pixel(index, false).also { allocations++ }
            check(!pixel.hardware)
            pixel.value = index
            return pixel
        }

        override fun hardware(): Pixel? {
            hardwareAttempts++
            return write()
        }

        override fun readback(image: Pixel): Pixel {
            check(image.hardware)
            readbacks++
            return Pixel(image.value, false)
        }

        override fun close() {
            closes++
        }
    }

    private val wakes = mutableListOf<Long>()
    private val failures = mutableListOf<Throwable>()

    private fun playback(codec: Codec) = WebPPlayback(codec, { wakes.add(it) }, { wakes.clear() }, { failures.add(it) }, Dispatchers.Unconfined)

    private fun WebPPlayback<Pixel>.frame(time: Long, hardware: Boolean = true): Pixel {
        var result: Pixel? = null
        draw(time, hardware) { result = it }
        return checkNotNull(result)
    }

    @Test
    fun hardwareRespectsUserLimitAndConservativePixelBudget() {
        assertTrue(canUseWebPHardware(1024, 1024, 1024))
        assertFalse(canUseWebPHardware(1, 1, 0))
        assertFalse(canUseWebPHardware(1, 1025, 1024))
        assertFalse(canUseWebPHardware(1025, 1024, 8192))
        assertFalse(canUseWebPHardware(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test
    fun softwareAndHardwareKeepTheSameScheduleWithoutReplayingThePreview() {
        for (hardware in listOf(false, true)) {
            val codec = Codec(2)
            playback(codec).use { player ->
                assertEquals(0, player.frame(0, hardware).value)
                assertEquals(1, codec.advances)
                player.start()
                val frames = listOf(0L, 16L, 17L, 56L, 57L, 66L, 83L, 123L, 132L).map {
                    player.frame(it, hardware).value
                }
                assertEquals(listOf(0, 0, 1, 1, 2, 0, 1, 2, 2), frames)
                assertEquals(6, codec.advances)
                assertEquals(if (hardware) 5 else 0, codec.hardwareAttempts)
                assertEquals(if (hardware) 1 else 2, codec.allocations)
                assertFalse(player.running)
                player.start()
                player.frame(200, hardware)
                assertEquals(0, player.frame(201, hardware).value)
            }
            assertEquals(1, codec.closes)
        }
        assertTrue(failures.isEmpty())
    }

    @Test
    fun allocationLockOrWrapFailureRecopiesTheSameFrameAndStaysOnSoftware() {
        for (failure in listOf(null, IllegalStateException(), OutOfMemoryError())) {
            val codec = Codec()
            codec.write = { if (failure != null) throw failure else null }
            playback(codec).use { player ->
                player.start()
                assertEquals(0, player.frame(0).value)
                assertEquals(1, player.frame(17).value)
                assertEquals(2, player.frame(57).value)
                assertEquals(0, player.frame(66).value)
                assertEquals(5, codec.advances)
                assertEquals(1, codec.hardwareAttempts)
                assertEquals(2, codec.allocations)
            }
        }
        assertTrue(failures.isEmpty())
    }

    @Test
    fun failureAfterPublishingHardwareKeepsBothFrameOrderAndOldPixels() {
        val codec = Codec()
        playback(codec).use { player ->
            player.start()
            player.frame(0)
            codec.write = { error("Lock failed") }
            val displayed = player.frame(17)
            assertTrue(displayed.hardware)
            assertEquals(2, player.frame(57).value)
            assertEquals(0, player.frame(66).value)
            assertEquals(1, displayed.value)
            assertEquals(2, codec.hardwareAttempts)
            assertTrue(failures.isEmpty())
        }
    }

    @Test
    fun pauseRetainsTheDeadlineAndSoftwareCanvasNeverReceivesHardware() {
        val codec = Codec()
        playback(codec).use { player ->
            player.start()
            player.frame(0)
            player.pause(10)
            assertTrue(wakes.isEmpty())
            assertEquals(0, player.frame(100).value)
            player.start()
            assertEquals(0, player.frame(200).value)
            assertEquals(207L, wakes.last())
            val published = player.frame(207)
            assertTrue(published.hardware)
            assertFalse(player.frame(208, false).hardware)
            assertFalse(player.frame(247, false).hardware)
            assertEquals(1, published.value)
            assertEquals(2, codec.readbacks)
        }
    }

    @Test
    fun aPartiallyVisiblePageStillDrawsWithoutAdvancing() {
        val codec = Codec()
        playback(codec).use { player ->
            player.start()
            val visible = mutableListOf<Int>()
            player.draw(0, true, visible = false) { visible.add(it.value) }
            assertEquals(listOf(0), visible)
            assertEquals(1, codec.advances)
            assertEquals(0, player.frame(100).value)
            player.draw(120, true, visible = false) { visible.add(it.value) }
            assertEquals(listOf(0, 0), visible)
            assertEquals(2, codec.advances)
            assertEquals(1, player.frame(150).value)
        }
    }

    @Test
    fun memoryPressureKeepsPendingFramesAndReturnsToDoubleBuffering() {
        val codec = Codec()
        playback(codec).use { player ->
            player.start()
            player.frame(0)
            player.trimMemory()
            val pending = player.frame(17)
            assertTrue(pending.hardware)
            assertEquals(listOf(2, 0, 1, 2), listOf(57L, 66L, 83L, 123L).map { player.frame(it).value })
            assertEquals(1, pending.value)
            assertEquals(1, codec.hardwareAttempts)
            assertEquals(2, codec.allocations)
        }
    }

    @Test
    fun firstAndSecondFrameFailuresReleaseTheDecoderOnlyOnce() {
        val broken = Codec().apply { failBitmapAt = 0 }
        assertThrows(IllegalStateException::class.java) { playback(broken) }
        assertEquals(1, broken.closes)
        val codec = Codec().apply { failBitmapAt = 1 }
        val player = playback(codec)
        player.start()
        assertEquals(0, player.frame(0, false).value)
        assertFalse(player.running)
        assertEquals(1, failures.size)
        assertEquals(0, player.frame(100, false).value)
        player.close()
        player.close()
        player.start()
        player.draw(200, false) { error("Closed frame") }
        assertFalse(player.running)
        assertEquals(1, codec.closes)
    }

    @Test
    fun cancellationDoesNotStartAnotherCopy() {
        val codec = Codec().apply { write = { throw CancellationException() } }
        playback(codec).use { player ->
            player.start()
            player.frame(0)
            assertFalse(player.running)
            assertEquals(1, codec.allocations)
            assertTrue(failures.isEmpty())
        }
    }

    @Test
    fun unclaimedDecoderAndExplicitCloseEachReleaseOnce() {
        val owner = Any()
        val closed = mutableListOf<Long>()
        val freed = CountDownLatch(1)
        val explicit = WebPDecoderLease(owner, 1) { closed.add(it) }
        explicit.close()
        explicit.close()
        val abandoned = WebPDecoderLease(owner, 2) {
            closed.add(it)
            freed.countDown()
        }
        assertTrue(abandoned.enqueue())
        java.lang.ref.Reference.reachabilityFence(owner)
        assertTrue(freed.await(5, TimeUnit.SECONDS))
        abandoned.close()
        assertEquals(listOf(1L, 2L), closed)
    }

    @Test
    fun lostCallbackCannotPreventDecoderRelease() {
        val codec = Codec()
        val player = WebPPlayback(codec, {}, { error("Detached callback") }, {})
        assertThrows(IllegalStateException::class.java) { player.close() }
        player.close()
        assertEquals(1, codec.closes)
    }

    @Test
    fun closeWaitsForAnInFlightWriteBeforeReleasingTheSource() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stopping = CountDownLatch(1)
        val codec = Codec()
        codec.write = {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            Pixel(1, true)
        }
        val player = WebPPlayback(codec, { wakes.add(it) }, { stopping.countDown() }, { failures.add(it) })
        player.start()
        player.frame(0)
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val closer = thread { player.close() }
        try {
            assertTrue(stopping.await(5, TimeUnit.SECONDS))
            assertEquals(0, codec.closes)
        } finally {
            release.countDown()
            closer.join(5000)
        }
        assertFalse(closer.isAlive)
        assertEquals(1, codec.closes)
        assertTrue(wakes.isEmpty())
        assertTrue(failures.isEmpty())
    }
}
