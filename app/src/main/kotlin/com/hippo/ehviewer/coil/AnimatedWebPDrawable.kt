package com.hippo.ehviewer.coil

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.hardware.HardwareBuffer
import android.os.SystemClock
import androidx.core.graphics.createBitmap
import com.ehviewer.core.util.isAtLeastQ
import com.ehviewer.core.util.logcat
import java.nio.ByteBuffer

private const val USAGE = HardwareBuffer.USAGE_CPU_WRITE_OFTEN or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE

private class AndroidWebPCodec(source: ByteBuffer, threshold: Int) : WebPCodec<Bitmap> {
    private val lease: WebPDecoderLease
    private val info: Long

    init {
        val id = nativeCreateDecoder(source)
        try {
            info = nativeGetImageInfo(id)
            lease = WebPDecoderLease(this, id, ::nativeDestroyDecoder)
        } catch (failure: Throwable) {
            nativeDestroyDecoder(id)
            throw failure
        }
    }
    val width = (info ushr 40).toInt()
    val height = (info ushr 16 and 0xFFFFFF).toInt()
    override val loopCount = (info and 0xFFFF).toInt()
    private val eligible = canUseWebPHardware(width, height, threshold)

    override fun advance(reset: Boolean) = nativeAdvanceFrame(lease.id, reset)

    override fun hardware(): Bitmap? {
        if (!isAtLeastQ || !eligible || !HardwareBuffer.isSupported(width, height, HardwareBuffer.RGBA_8888, 1, USAGE)) return null
        // Write before wrapping. The renderer may retain a submitted bitmap after draw returns.
        // Its own reference survives close(), so never lock or recycle that storage again.
        return HardwareBuffer.create(width, height, HardwareBuffer.RGBA_8888, 1, USAGE).use { buffer ->
            nativeCopyFrameToHardware(lease.id, buffer)
            Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB))
        }
    }

    override fun software(reuse: Bitmap?): Bitmap {
        val bitmap = reuse ?: createBitmap(width, height)
        try {
            nativeCopyFrameToBitmap(lease.id, bitmap)
            bitmap.prepareToDraw()
            return bitmap
        } catch (failure: Throwable) {
            if (reuse == null) bitmap.recycle()
            throw failure
        }
    }

    override fun readback(image: Bitmap): Bitmap = checkNotNull(image.copy(Bitmap.Config.ARGB_8888, true))

    override fun close() = lease.close()
}

class AnimatedWebPDrawable(source: ByteBuffer, threshold: Int) : Drawable(), Animatable, AutoCloseable {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val runnable = Runnable { invalidateSelf() }
    private val codec = AndroidWebPCodec(source, threshold)
    private val playback = WebPPlayback(
        codec,
        wakeAt = { scheduleSelf(runnable, it) },
        unschedule = { unscheduleSelf(runnable) },
        onFailure = { logcat(it) },
    )

    // The reader cache must account for both app slots and libwebp's two canvases.
    val allocationSize = codec.width.toLong() * codec.height * 16

    override fun getIntrinsicWidth() = codec.width

    override fun getIntrinsicHeight() = codec.height

    override fun draw(canvas: Canvas) {
        playback.draw(SystemClock.uptimeMillis(), canvas.isHardwareAccelerated, isVisible) {
            canvas.drawBitmap(it, null, bounds, paint)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun setAlpha(alpha: Int) {
        if (alpha != paint.alpha) {
            paint.alpha = alpha
            invalidateSelf()
        }
    }

    override fun getAlpha(): Int = paint.alpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        if (colorFilter != paint.colorFilter) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }
    }

    override fun getColorFilter(): ColorFilter? = paint.colorFilter

    override fun isRunning() = playback.running

    override fun start() {
        playback.start()
        if (isRunning) invalidateSelf()
    }

    override fun stop() = playback.pause(SystemClock.uptimeMillis())

    internal fun trimMemory() = playback.trimMemory()

    override fun close() = playback.close()
}

private external fun nativeCreateDecoder(source: ByteBuffer): Long
private external fun nativeGetImageInfo(decoder: Long): Long
private external fun nativeAdvanceFrame(decoder: Long, reset: Boolean): Long
private external fun nativeCopyFrameToBitmap(decoder: Long, bitmap: Bitmap)
private external fun nativeCopyFrameToHardware(decoder: Long, buffer: HardwareBuffer)
private external fun nativeDestroyDecoder(decoder: Long)
