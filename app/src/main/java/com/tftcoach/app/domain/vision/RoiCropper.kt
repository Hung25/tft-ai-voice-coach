package com.tftcoach.app.domain.vision

import android.graphics.Bitmap
import android.media.Image
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Container holding cropped ROI [Bitmap]s for a single TFT match-rhythm capture frame.
 * Implements [Closeable] so callers MUST recycle all native graphics buffers deterministically
 * via `.use { ... }`, preventing memory leaks or GC spikes while playing TFT Mobile.
 */
class GameFrameRoiBitmaps(
    val stageBitmap: Bitmap? = null,
    val roundTimerBitmap: Bitmap? = null,
    val phaseIndicatorBitmap: Bitmap? = null,
    val goldBitmap: Bitmap? = null,
    val levelBitmap: Bitmap? = null,
    val hpBitmap: Bitmap? = null,
    val viewedPlayerNameBitmap: Bitmap? = null,
    val lobbySidebarBitmap: Bitmap? = null,
    val shopCardBitmaps: List<Bitmap?> = List(TftRoiProfile.SHOP_SLOT_COUNT) { null },
    val shopNameBitmaps: List<Bitmap?> = List(TftRoiProfile.SHOP_SLOT_COUNT) { null },
    val itemBenchBitmaps: List<Bitmap?> = emptyList()
) : Closeable {

    private val closed = AtomicBoolean(false)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        RoiCropper.safeRecycle(stageBitmap)
        RoiCropper.safeRecycle(roundTimerBitmap)
        RoiCropper.safeRecycle(phaseIndicatorBitmap)
        RoiCropper.safeRecycle(goldBitmap)
        RoiCropper.safeRecycle(levelBitmap)
        RoiCropper.safeRecycle(hpBitmap)
        RoiCropper.safeRecycle(viewedPlayerNameBitmap)
        RoiCropper.safeRecycle(lobbySidebarBitmap)
        RoiCropper.recycleAll(shopCardBitmaps)
        RoiCropper.recycleAll(shopNameBitmaps)
        RoiCropper.recycleAll(itemBenchBitmaps)
    }
}

/**
 * Lightweight ROI bundle captured specifically when Semi-Auto Scouting detects a board switch.
 */
class ScoutFrameRoiBitmaps(
    val viewedPlayerNameBitmap: Bitmap? = null,
    val lobbySidebarBitmap: Bitmap? = null,
    val opponentBoardBitmap: Bitmap? = null,
    val traitSidebarBitmap: Bitmap? = null
) : Closeable {

    private val closed = AtomicBoolean(false)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        RoiCropper.safeRecycle(viewedPlayerNameBitmap)
        RoiCropper.safeRecycle(lobbySidebarBitmap)
        RoiCropper.safeRecycle(opponentBoardBitmap)
        RoiCropper.safeRecycle(traitSidebarBitmap)
    }
}

/**
 * Zero-OpenCV, GC-friendly Region-of-Interest cropper.
 *
 * Key performance optimization for MediaProjection:
 * Instead of allocating a 4-10 MB full-screen Bitmap on every capture tick, [cropFromRgbaBuffer]
 * extracts ONLY the exact ROI pixels directly from `Image.Plane.buffer` while respecting GPU
 * `rowStride` padding and `pixelStride`.
 */
class RoiCropper {

    private val bufferLock = Any()
    private var scratchPixels: IntArray = IntArray(0)
    private var scratchRowBytes: ByteArray = ByteArray(0)

    /**
     * Extracts all match-rhythm HUD ROIs directly from a single MediaProjection RGBA_8888 [Image]
     * without allocating a full-screen Bitmap.
     */
    fun cropGameFrameFromImage(
        image: Image,
        profile: TftRoiProfile
    ): GameFrameRoiBitmaps {
        val plane = image.planes.firstOrNull() ?: return GameFrameRoiBitmaps()
        return cropGameFrameFromRgbaBuffer(
            buffer = plane.buffer,
            imageWidth = image.width,
            imageHeight = image.height,
            pixelStride = plane.pixelStride,
            rowStride = plane.rowStride,
            profile = profile
        )
    }

    /**
     * Extracts all match-rhythm HUD ROIs directly from an RGBA_8888 [ByteBuffer].
     * Intentionally omits `lobbySidebarBitmap` during regular match-rhythm ticks (only used in
     * Semi-Auto Scouting probes) to cut unnecessary native Bitmap allocations.
     */
    fun cropGameFrameFromRgbaBuffer(
        buffer: ByteBuffer,
        imageWidth: Int,
        imageHeight: Int,
        pixelStride: Int,
        rowStride: Int,
        profile: TftRoiProfile
    ): GameFrameRoiBitmaps {
        return GameFrameRoiBitmaps(
            stageBitmap = cropFromRgbaBuffer(buffer, imageWidth, imageHeight, pixelStride, rowStride, profile.stageRoi),
            roundTimerBitmap = cropFromRgbaBuffer(buffer, imageWidth, imageHeight, pixelStride, rowStride, profile.roundTimerRoi),
            phaseIndicatorBitmap = cropFromRgbaBuffer(buffer, imageWidth, imageHeight, pixelStride, rowStride, profile.phaseIndicatorRoi),
            goldBitmap = cropFromRgbaBuffer(buffer, imageWidth, imageHeight, pixelStride, rowStride, profile.goldRoi),
            levelBitmap = cropFromRgbaBuffer(buffer, imageWidth, imageHeight, pixelStride, rowStride, profile.levelRoi),
            hpBitmap = cropFromRgbaBuffer(buffer, imageWidth, imageHeight, pixelStride, rowStride, profile.hpRoi),
            viewedPlayerNameBitmap = cropFromRgbaBuffer(buffer, imageWidth, imageHeight, pixelStride, rowStride, profile.viewedPlayerNameRoi),
            lobbySidebarBitmap = null,
            shopCardBitmaps = profile.shopSlotCardRois.map { roi ->
                cropFromRgbaBuffer(buffer, imageWidth, imageHeight, pixelStride, rowStride, roi)
            },
            shopNameBitmaps = profile.shopSlotNameRois.map { roi ->
                cropFromRgbaBuffer(buffer, imageWidth, imageHeight, pixelStride, rowStride, roi)
            },
            itemBenchBitmaps = profile.itemBenchSlotRois.map { roi ->
                cropFromRgbaBuffer(buffer, imageWidth, imageHeight, pixelStride, rowStride, roi)
            }
        )
    }

    /**
     * Extracts only the tiny header + lobby strip ROIs for ultra-fast Semi-Auto Scouting polling.
     */
    fun cropScoutProbeFromImage(
        image: Image,
        profile: TftRoiProfile
    ): Pair<Bitmap?, Bitmap?> {
        val plane = image.planes.firstOrNull() ?: return Pair(null, null)
        val header = cropFromRgbaBuffer(
            buffer = plane.buffer,
            imageWidth = image.width,
            imageHeight = image.height,
            pixelStride = plane.pixelStride,
            rowStride = plane.rowStride,
            roi = profile.viewedPlayerNameRoi
        )
        val lobby = cropFromRgbaBuffer(
            buffer = plane.buffer,
            imageWidth = image.width,
            imageHeight = image.height,
            pixelStride = plane.pixelStride,
            rowStride = plane.rowStride,
            roi = profile.lobbySidebarRoi
        )
        return Pair(header, lobby)
    }

    /**
     * Extracts the opponent board + trait sidebar ROIs once a board switch is detected.
     */
    fun cropOpponentBoardFromImage(
        image: Image,
        profile: TftRoiProfile
    ): ScoutFrameRoiBitmaps {
        val plane = image.planes.firstOrNull() ?: return ScoutFrameRoiBitmaps()
        return ScoutFrameRoiBitmaps(
            opponentBoardBitmap = cropFromRgbaBuffer(
                buffer = plane.buffer,
                imageWidth = image.width,
                imageHeight = image.height,
                pixelStride = plane.pixelStride,
                rowStride = plane.rowStride,
                roi = profile.opponentBoardRoi
            ),
            traitSidebarBitmap = cropFromRgbaBuffer(
                buffer = plane.buffer,
                imageWidth = image.width,
                imageHeight = image.height,
                pixelStride = plane.pixelStride,
                rowStride = plane.rowStride,
                roi = profile.traitSidebarRoi
            )
        )
    }

    /**
     * Extracts all match-rhythm HUD ROIs from an existing full-frame [Bitmap] (useful for tests
     * or cached screenshot diagnostics).
     */
    fun cropGameFrameFromBitmap(
        source: Bitmap,
        profile: TftRoiProfile
    ): GameFrameRoiBitmaps {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) {
            return GameFrameRoiBitmaps()
        }
        return GameFrameRoiBitmaps(
            stageBitmap = cropFromBitmap(source, profile.stageRoi),
            roundTimerBitmap = cropFromBitmap(source, profile.roundTimerRoi),
            phaseIndicatorBitmap = cropFromBitmap(source, profile.phaseIndicatorRoi),
            goldBitmap = cropFromBitmap(source, profile.goldRoi),
            levelBitmap = cropFromBitmap(source, profile.levelRoi),
            hpBitmap = cropFromBitmap(source, profile.hpRoi),
            viewedPlayerNameBitmap = cropFromBitmap(source, profile.viewedPlayerNameRoi),
            lobbySidebarBitmap = null,
            shopCardBitmaps = profile.shopSlotCardRois.map { cropFromBitmap(source, it) },
            shopNameBitmaps = profile.shopSlotNameRois.map { cropFromBitmap(source, it) },
            itemBenchBitmaps = profile.itemBenchSlotRois.map { cropFromBitmap(source, it) }
        )
    }

    /**
     * Extracts a single [NormalizedRect] directly from an RGBA_8888 [ByteBuffer], accounting for
     * GPU `rowStride` alignment padding and arbitrary `pixelStride`.
     *
     * Reuses internal scratch arrays to eliminate ~56 per-frame GC allocations during TFT matches.
     */
    fun cropFromRgbaBuffer(
        buffer: ByteBuffer,
        imageWidth: Int,
        imageHeight: Int,
        pixelStride: Int,
        rowStride: Int,
        roi: NormalizedRect
    ): Bitmap? {
        if (imageWidth <= 0 || imageHeight <= 0 || pixelStride < RGBA_BYTES_PER_PIXEL) {
            return null
        }
        if (rowStride < imageWidth * pixelStride) {
            return null
        }
        val rect = roi.toPixelRect(imageWidth, imageHeight) ?: return null
        val src = buffer.duplicate()
        val lastRequiredByte = (rect.top + rect.height - 1) * rowStride +
            (rect.left + rect.width - 1) * pixelStride + RGBA_BYTES_PER_PIXEL
        if (lastRequiredByte > src.limit()) {
            return null
        }

        val pixelCount = rect.width * rect.height
        val rowByteCount = rect.width * pixelStride

        return synchronized(bufferLock) {
            if (scratchPixels.size < pixelCount) {
                scratchPixels = IntArray(pixelCount)
            }
            if (scratchRowBytes.size < rowByteCount) {
                scratchRowBytes = ByteArray(rowByteCount)
            }
            val argbPixels = scratchPixels
            val rowBuffer = scratchRowBytes
            var dstPixelIndex = 0

            for (y in rect.top until rect.bottom) {
                val srcRowOffset = y * rowStride + rect.left * pixelStride
                src.position(srcRowOffset)
                src.get(rowBuffer, 0, rowByteCount)

                var pxByteOffset = 0
                for (x in 0 until rect.width) {
                    val r = rowBuffer[pxByteOffset].toInt() and 0xFF
                    val g = rowBuffer[pxByteOffset + 1].toInt() and 0xFF
                    val b = rowBuffer[pxByteOffset + 2].toInt() and 0xFF
                    val a = rowBuffer[pxByteOffset + 3].toInt() and 0xFF
                    argbPixels[dstPixelIndex++] = (a shl 24) or (r shl 16) or (g shl 8) or b
                    pxByteOffset += pixelStride
                }
            }

            try {
                // Bitmap.createBitmap(colors, offset, stride, width, height, config) copies out
                // only rect.width * rect.height pixels, keeping scratchPixels safely reusable.
                Bitmap.createBitmap(
                    argbPixels,
                    0,
                    rect.width,
                    rect.width,
                    rect.height,
                    Bitmap.Config.ARGB_8888
                )
            } catch (_: Throwable) {
                null
            }
        }
    }

    /**
     * Safely crops a [NormalizedRect] from an in-memory [Bitmap].
     */
    fun cropFromBitmap(source: Bitmap, roi: NormalizedRect): Bitmap? {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return null
        val rect = roi.toPixelRect(source.width, source.height) ?: return null
        return runCatching {
            Bitmap.createBitmap(source, rect.left, rect.top, rect.width, rect.height)
        }.getOrNull()
    }

    companion object {
        private const val RGBA_BYTES_PER_PIXEL: Int = 4

        fun safeRecycle(bitmap: Bitmap?) {
            if (bitmap != null && !bitmap.isRecycled) {
                bitmap.recycle()
            }
        }

        fun recycleAll(bitmaps: Collection<Bitmap?>) {
            bitmaps.forEach { safeRecycle(it) }
        }
    }
}
