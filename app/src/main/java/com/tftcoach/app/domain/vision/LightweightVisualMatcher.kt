package com.tftcoach.app.domain.vision

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Compact 40-bin HSV/Luminance color histogram for lightweight icon & visual matching
 * without bundling OpenCV or reference images inside the APK.
 */
data class ColorHistogram(
    val bins: FloatArray
) {
    init {
        require(bins.size == TOTAL_BINS) {
            "ColorHistogram must have exactly $TOTAL_BINS bins, got ${bins.size}"
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ColorHistogram) return false
        return bins.contentEquals(other.bins)
    }

    override fun hashCode(): Int = bins.contentHashCode()

    companion object {
        const val HUE_BINS: Int = 12
        const val SAT_BINS: Int = 3
        const val VAL_BINS: Int = 4
        const val HSV_BINS: Int = HUE_BINS * SAT_BINS
        const val TOTAL_BINS: Int = HSV_BINS + VAL_BINS
    }
}

/**
 * Optional runtime-cached item histogram signature (populated lazily from downloaded cache/user
 * calibration without bundling any images inside the APK).
 */
data class ItemVisualSignature(
    val itemId: String,
    val itemName: String,
    val isComponent: Boolean,
    val histogram: ColorHistogram
)

/**
 * Lightweight board hex occupancy & star-badge color hint extracted from the 4x7 arena ROI.
 */
data class DetectedHexUnitHint(
    val hexRow: Int,
    val hexCol: Int,
    val estimatedStarLevel: Int,
    val foregroundRatio: Float
)

/**
 * Pure Kotlin, zero-OpenCV computer vision toolkit running in < 2ms on cropped ROI Bitmaps.
 *
 * Responsibilities:
 * 1. 64-bit Difference Perceptual Hash (dHash) for instant board-switch change detection during
 *    Semi-Auto Scouting before invoking ML Kit OCR.
 * 2. HSV Color Histogram + Bhattacharyya similarity for item bench slot recognition & occupancy.
 * 3. Shop slot empty/purchased detection to skip unnecessary OCR calls.
 * 4. Combat vs Planning visual color indicator heuristic.
 * 5. Lightweight 4x7 hex board cluster & star-badge color hint extraction.
 */
class LightweightVisualMatcher {

    /**
     * Computes a 64-bit Difference Hash (9x8 luminance gradient) directly from [bitmap] without
     * allocating an intermediate scaled Bitmap.
     */
    fun computeDHash64(bitmap: Bitmap?): Long {
        if (bitmap == null || bitmap.isRecycled || bitmap.width < 2 || bitmap.height < 2) {
            return 0L
        }
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return computeDHash64FromArgb(pixels, width, height)
    }

    /**
     * Pure JVM 64-bit dHash operating on ARGB pixel arrays (deterministic unit testing).
     */
    fun computeDHash64FromArgb(pixels: IntArray, width: Int, height: Int): Long {
        if (width < 2 || height < 2 || pixels.size < width * height) return 0L

        val gridCols = 9
        val gridRows = 8
        val lumaGrid = FloatArray(gridCols * gridRows)

        for (gy in 0 until gridRows) {
            val py = ((gy + 0.5f) * height / gridRows).toInt().coerceIn(0, height - 1)
            val rowOffset = py * width
            for (gx in 0 until gridCols) {
                val px = ((gx + 0.5f) * width / gridCols).toInt().coerceIn(0, width - 1)
                lumaGrid[gy * gridCols + gx] = argbLuma(pixels[rowOffset + px])
            }
        }

        var hash = 0L
        var bitIndex = 0
        for (gy in 0 until gridRows) {
            val base = gy * gridCols
            for (gx in 0 until 8) {
                if (lumaGrid[base + gx] > lumaGrid[base + gx + 1]) {
                    hash = hash or (1L shl bitIndex)
                }
                bitIndex++
            }
        }
        return hash
    }

    /**
     * Bitwise Hamming distance between two 64-bit dHashes (0 = identical, 64 = completely inverted).
     */
    fun hammingDistance(hashA: Long, hashB: Long): Int = java.lang.Long.bitCount(hashA xor hashB)

    /**
     * Computes a normalized 40-bin HSV + Value histogram with strided sampling (< 0.5ms per ROI).
     */
    fun computeColorHistogram(bitmap: Bitmap?): ColorHistogram? {
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return null
        }
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return computeColorHistogramFromArgb(pixels, width, height)
    }

    fun computeColorHistogramFromArgb(pixels: IntArray, width: Int, height: Int): ColorHistogram? {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return null

        val bins = FloatArray(ColorHistogram.TOTAL_BINS)
        val stepX = max(1, width / 24)
        val stepY = max(1, height / 24)
        var hsvCount = 0f
        var totalSamples = 0f
        val hsv = FloatArray(3)

        var y = 0
        while (y < height) {
            val rowOffset = y * width
            var x = 0
            while (x < width) {
                val argb = pixels[rowOffset + x]
                rgbToHsvFast(argb, hsv)
                val h = hsv[0] // 0..360
                val s = hsv[1] // 0..1
                val v = hsv[2] // 0..1

                val vBin = (v * ColorHistogram.VAL_BINS).toInt().coerceIn(0, ColorHistogram.VAL_BINS - 1)
                bins[ColorHistogram.HSV_BINS + vBin] += 1f
                totalSamples += 1f

                // Exclude near-black background pixels from chromatic Hue-Saturation bins
                if (v > 0.14f) {
                    val hBin = ((h / 360f) * ColorHistogram.HUE_BINS).toInt()
                        .coerceIn(0, ColorHistogram.HUE_BINS - 1)
                    val sBin = (s * ColorHistogram.SAT_BINS).toInt()
                        .coerceIn(0, ColorHistogram.SAT_BINS - 1)
                    bins[hBin * ColorHistogram.SAT_BINS + sBin] += 1f
                    hsvCount += 1f
                }
                x += stepX
            }
            y += stepY
        }

        if (totalSamples <= 0f) return null

        if (hsvCount > 0f) {
            val hsvScale = 0.75f / hsvCount
            for (i in 0 until ColorHistogram.HSV_BINS) {
                bins[i] *= hsvScale
            }
        }
        val valScale = 0.25f / totalSamples
        for (i in ColorHistogram.HSV_BINS until ColorHistogram.TOTAL_BINS) {
            bins[i] *= valScale
        }
        return ColorHistogram(bins)
    }

    /**
     * Bhattacharyya coefficient in [0f..1f] measuring histogram overlap (1.0 = exact match).
     */
    fun bhattacharyyaSimilarity(a: ColorHistogram, b: ColorHistogram): Float {
        var sum = 0.0
        for (i in 0 until ColorHistogram.TOTAL_BINS) {
            val prod = a.bins[i].coerceAtLeast(0f) * b.bins[i].coerceAtLeast(0f)
            if (prod > 0f) {
                sum += sqrt(prod.toDouble())
            }
        }
        return sum.toFloat().coerceIn(0f, 1f)
    }

    /**
     * Checks whether a TFT shop slot still holds a buyable champion card (vs darkened empty/bought slot).
     * Skipping OCR on empty slots reduces ML Kit latency and battery draw.
     */
    fun isShopSlotOccupied(cardBitmap: Bitmap?): Boolean {
        if (cardBitmap == null || cardBitmap.isRecycled || cardBitmap.width < 2 || cardBitmap.height < 2) {
            return true // Fallback: allow OCR when card crop is unavailable
        }
        val width = cardBitmap.width
        val height = cardBitmap.height
        val pixels = IntArray(width * height)
        cardBitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return isShopSlotOccupiedFromArgb(pixels, width, height)
    }

    fun isShopSlotOccupiedFromArgb(pixels: IntArray, width: Int, height: Int): Boolean {
        if (width < 2 || height < 2 || pixels.size < width * height) return false
        val stats = computeRegionVisualStats(pixels, width, height)
        if (stats.foregroundRatio < SHOP_MIN_FG_RATIO) return false
        return stats.meanLuma >= SHOP_MIN_MEAN_LUMA ||
            stats.lumaStdDev >= SHOP_MIN_LUMA_STDDEV ||
            stats.meanSaturation >= SHOP_MIN_SATURATION
    }

    /**
     * Inspects a single item bench slot ROI to determine occupancy and optionally match it
     * against cached [ItemVisualSignature] histograms (no OpenCV, no bundled icon assets).
     */
    fun analyzeItemBenchSlot(
        slotIndex: Int,
        slotBitmap: Bitmap?,
        signatures: Collection<ItemVisualSignature> = emptyList()
    ): ItemBenchSlotObservation {
        if (slotBitmap == null || slotBitmap.isRecycled || slotBitmap.width < 2 || slotBitmap.height < 2) {
            return ItemBenchSlotObservation(slotIndex = slotIndex, isOccupied = false)
        }
        val width = slotBitmap.width
        val height = slotBitmap.height
        val pixels = IntArray(width * height)
        slotBitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return analyzeItemBenchSlotFromArgb(slotIndex, pixels, width, height, signatures)
    }

    fun analyzeItemBenchSlotFromArgb(
        slotIndex: Int,
        pixels: IntArray,
        width: Int,
        height: Int,
        signatures: Collection<ItemVisualSignature> = emptyList()
    ): ItemBenchSlotObservation {
        if (width < 2 || height < 2 || pixels.size < width * height) {
            return ItemBenchSlotObservation(slotIndex = slotIndex, isOccupied = false)
        }
        val stats = computeRegionVisualStats(pixels, width, height)
        val isOccupied = stats.foregroundRatio >= ITEM_OCCUPIED_MIN_FG_RATIO &&
            (stats.meanSaturation >= ITEM_OCCUPIED_MIN_SATURATION || stats.lumaStdDev >= ITEM_OCCUPIED_MIN_STDDEV)

        if (!isOccupied) {
            return ItemBenchSlotObservation(slotIndex = slotIndex, isOccupied = false)
        }

        if (signatures.isEmpty()) {
            val confidence = ((stats.foregroundRatio + stats.meanSaturation) * 0.5f).coerceIn(0.35f, 0.90f)
            return ItemBenchSlotObservation(
                slotIndex = slotIndex,
                isOccupied = true,
                matchedItemId = null,
                matchedItemName = null,
                isComponent = true,
                confidence = confidence
            )
        }

        val hist = computeColorHistogramFromArgb(pixels, width, height)
        var bestMatch: ItemVisualSignature? = null
        var bestScore = 0f
        if (hist != null) {
            for (sig in signatures) {
                val score = bhattacharyyaSimilarity(hist, sig.histogram)
                if (score > bestScore) {
                    bestScore = score
                    bestMatch = sig
                }
            }
        }

        return if (bestMatch != null && bestScore >= ITEM_HISTOGRAM_MATCH_THRESHOLD) {
            ItemBenchSlotObservation(
                slotIndex = slotIndex,
                isOccupied = true,
                matchedItemId = bestMatch.itemId,
                matchedItemName = bestMatch.itemName,
                isComponent = bestMatch.isComponent,
                confidence = bestScore
            )
        } else {
            ItemBenchSlotObservation(
                slotIndex = slotIndex,
                isOccupied = true,
                matchedItemId = null,
                matchedItemName = null,
                isComponent = true,
                confidence = stats.foregroundRatio.coerceIn(0.35f, 0.75f)
            )
        }
    }

    /**
     * Infers [GamePhase.COMBAT] vs [GamePhase.PLANNING] from the top-center HUD phase badge ROI
     * based on combat warm-red/orange dominance vs planning cool-cyan/blue dominance.
     */
    fun detectPhaseFromIndicator(indicatorBitmap: Bitmap?): GamePhase {
        if (indicatorBitmap == null || indicatorBitmap.isRecycled ||
            indicatorBitmap.width < 2 || indicatorBitmap.height < 2
        ) {
            return GamePhase.UNKNOWN
        }
        val width = indicatorBitmap.width
        val height = indicatorBitmap.height
        val pixels = IntArray(width * height)
        indicatorBitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return detectPhaseFromIndicatorArgb(pixels, width, height)
    }

    fun detectPhaseFromIndicatorArgb(pixels: IntArray, width: Int, height: Int): GamePhase {
        if (width < 2 || height < 2 || pixels.size < width * height) return GamePhase.UNKNOWN

        val stepX = max(1, width / 32)
        val stepY = max(1, height / 16)
        var warmCombatPixels = 0
        var coolPlanningPixels = 0
        var sampled = 0
        val hsv = FloatArray(3)

        var y = 0
        while (y < height) {
            val rowOffset = y * width
            var x = 0
            while (x < width) {
                rgbToHsvFast(pixels[rowOffset + x], hsv)
                val h = hsv[0]
                val s = hsv[1]
                val v = hsv[2]
                sampled++

                val isWarmRedOrange = (h <= 28f || h >= 338f) && s >= 0.48f && v >= 0.42f
                val isCoolCyanBlue = (h in 175f..235f) && s >= 0.35f && v >= 0.38f

                if (isWarmRedOrange) warmCombatPixels++
                else if (isCoolCyanBlue) coolPlanningPixels++

                x += stepX
            }
            y += stepY
        }

        if (sampled == 0) return GamePhase.UNKNOWN
        val warmRatio = warmCombatPixels.toFloat() / sampled
        val coolRatio = coolPlanningPixels.toFloat() / sampled

        return when {
            warmRatio >= PHASE_MIN_COLOR_RATIO && warmRatio > coolRatio * 1.4f -> GamePhase.COMBAT
            coolRatio >= PHASE_MIN_COLOR_RATIO && coolRatio > warmRatio * 1.4f -> GamePhase.PLANNING
            else -> GamePhase.UNKNOWN
        }
    }

    /**
     * Scans the 4x7 TFT opponent hex arena ROI in < 1ms to locate occupied unit clusters and
     * estimate star levels (1★ bronze, 2★ bright silver/cyan, 3★ radiant gold) from overhead badges.
     */
    fun detectBoardHexUnitHints(boardBitmap: Bitmap?): List<DetectedHexUnitHint> {
        if (boardBitmap == null || boardBitmap.isRecycled ||
            boardBitmap.width < 14 || boardBitmap.height < 8
        ) {
            return emptyList()
        }
        val width = boardBitmap.width
        val height = boardBitmap.height
        val pixels = IntArray(width * height)
        boardBitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return detectBoardHexUnitHintsFromArgb(pixels, width, height)
    }

    fun detectBoardHexUnitHintsFromArgb(
        pixels: IntArray,
        width: Int,
        height: Int
    ): List<DetectedHexUnitHint> {
        if (width < 14 || height < 8 || pixels.size < width * height) return emptyList()

        val rows = 4
        val cols = 7
        val cellW = width / cols
        val cellH = height / rows
        val hints = mutableListOf<DetectedHexUnitHint>()
        val hsv = FloatArray(3)

        for (r in 0 until rows) {
            val yStart = r * cellH
            val yEnd = min(height, yStart + cellH)
            for (c in 0 until cols) {
                val xStart = c * cellW
                val xEnd = min(width, xStart + cellW)

                var sampled = 0
                var brightForeground = 0
                var goldStarPixels = 0
                var silverStarPixels = 0

                val stepY = max(1, (yEnd - yStart) / 10)
                val stepX = max(1, (xEnd - xStart) / 10)
                var y = yStart
                while (y < yEnd) {
                    val rowOffset = y * width
                    var x = xStart
                    while (x < xEnd) {
                        val argb = pixels[rowOffset + x]
                        rgbToHsvFast(argb, hsv)
                        val h = hsv[0]
                        val s = hsv[1]
                        val v = hsv[2]
                        sampled++

                        if (v >= 0.36f && s >= 0.22f) {
                            brightForeground++
                        }
                        // Upper third of each hex cell typically holds the unit health bar & star badge
                        if (y < yStart + (yEnd - yStart) / 2) {
                            if (h in 38f..58f && s >= 0.55f && v >= 0.72f) {
                                goldStarPixels++
                            } else if (h in 185f..225f && s in 0.08f..0.42f && v >= 0.78f) {
                                silverStarPixels++
                            }
                        }
                        x += stepX
                    }
                    y += stepY
                }

                if (sampled > 0) {
                    val fgRatio = brightForeground.toFloat() / sampled
                    if (fgRatio >= HEX_UNIT_MIN_FG_RATIO) {
                        val goldRatio = goldStarPixels.toFloat() / sampled
                        val silverRatio = silverStarPixels.toFloat() / sampled
                        val starLevel = when {
                            goldRatio >= 0.06f -> 3
                            silverRatio >= 0.06f -> 2
                            else -> 1
                        }
                        hints.add(
                            DetectedHexUnitHint(
                                hexRow = r,
                                hexCol = c,
                                estimatedStarLevel = starLevel,
                                foregroundRatio = fgRatio
                            )
                        )
                    }
                }
            }
        }
        return hints
    }

    private data class RegionVisualStats(
        val meanLuma: Float,
        val lumaStdDev: Float,
        val meanSaturation: Float,
        val foregroundRatio: Float
    )

    private fun computeRegionVisualStats(
        pixels: IntArray,
        width: Int,
        height: Int
    ): RegionVisualStats {
        val stepX = max(1, width / 20)
        val stepY = max(1, height / 20)
        var sumLuma = 0.0
        var sumLumaSq = 0.0
        var sumSat = 0.0
        var foregroundCount = 0
        var count = 0
        val hsv = FloatArray(3)

        var y = 0
        while (y < height) {
            val rowOffset = y * width
            var x = 0
            while (x < width) {
                val argb = pixels[rowOffset + x]
                val luma = argbLuma(argb).toDouble()
                rgbToHsvFast(argb, hsv)
                sumLuma += luma
                sumLumaSq += luma * luma
                sumSat += hsv[1].toDouble()
                if (hsv[2] >= 0.25f) {
                    foregroundCount++
                }
                count++
                x += stepX
            }
            y += stepY
        }

        if (count == 0) {
            return RegionVisualStats(0f, 0f, 0f, 0f)
        }
        val mean = sumLuma / count
        val variance = (sumLumaSq / count - mean * mean).coerceAtLeast(0.0)
        return RegionVisualStats(
            meanLuma = mean.toFloat(),
            lumaStdDev = sqrt(variance).toFloat(),
            meanSaturation = (sumSat / count).toFloat(),
            foregroundRatio = foregroundCount.toFloat() / count
        )
    }

    companion object {
        private const val SHOP_MIN_FG_RATIO: Float = 0.12f
        private const val SHOP_MIN_MEAN_LUMA: Float = 28f
        private const val SHOP_MIN_LUMA_STDDEV: Float = 16f
        private const val SHOP_MIN_SATURATION: Float = 0.14f

        private const val ITEM_OCCUPIED_MIN_FG_RATIO: Float = 0.18f
        private const val ITEM_OCCUPIED_MIN_SATURATION: Float = 0.16f
        private const val ITEM_OCCUPIED_MIN_STDDEV: Float = 18f
        private const val ITEM_HISTOGRAM_MATCH_THRESHOLD: Float = 0.78f

        private const val PHASE_MIN_COLOR_RATIO: Float = 0.12f
        private const val HEX_UNIT_MIN_FG_RATIO: Float = 0.24f

        /**
         * Recommended perceptual hash Hamming threshold to detect a real board/header switch.
         */
        const val BOARD_SWITCH_DHASH_THRESHOLD: Int = 8

        internal fun argbLuma(argb: Int): Float {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            return 0.299f * r + 0.587f * g + 0.114f * b
        }

        /**
         * Pure-Kotlin RGB->HSV conversion (avoids android.graphics.Color.RGBToHSV JNI calls in
         * tight pixel loops and works identically on pure JVM unit tests).
         */
        internal fun rgbToHsvFast(argb: Int, outHsv: FloatArray) {
            val r = ((argb ushr 16) and 0xFF) / 255f
            val g = ((argb ushr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f

            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val delta = maxC - minC

            val h = when {
                delta <= 1e-5f -> 0f
                maxC == r -> 60f * (((g - b) / delta) % 6f)
                maxC == g -> 60f * (((b - r) / delta) + 2f)
                else -> 60f * (((r - g) / delta) + 4f)
            }
            outHsv[0] = if (h < 0f) h + 360f else h
            outHsv[1] = if (maxC <= 1e-5f) 0f else delta / maxC
            outHsv[2] = maxC
        }
    }
}
