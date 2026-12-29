package com.tftcoach.app.domain.vision

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure JVM pixel rectangle (width & height always >= 1) decoupled from android.graphics.Rect
 * for deterministic unit testing.
 */
data class PixelRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int
) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height

    init {
        require(left >= 0) { "PixelRect left must be >= 0, got $left" }
        require(top >= 0) { "PixelRect top must be >= 0, got $top" }
        require(width > 0) { "PixelRect width must be > 0, got $width" }
        require(height > 0) { "PixelRect height must be > 0, got $height" }
    }
}

/**
 * Percentage-based Region of Interest (0.0 .. 1.0) so ROI cropping stays compatible across
 * all Android screen resolutions, DPIs, and aspect ratios.
 */
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    init {
        require(left in 0f..1f && right in 0f..1f) {
            "NormalizedRect X bounds must be in 0..1, got [$left, $right]"
        }
        require(top in 0f..1f && bottom in 0f..1f) {
            "NormalizedRect Y bounds must be in 0..1, got [$top, $bottom]"
        }
        require(left < right) { "NormalizedRect left ($left) must be < right ($right)" }
        require(top < bottom) { "NormalizedRect top ($top) must be < bottom ($bottom)" }
    }

    val widthFraction: Float get() = right - left
    val heightFraction: Float get() = bottom - top

    /**
     * Converts normalized coordinates to safely clamped pixel bounds inside [frameWidth] x [frameHeight].
     * Guarantees width >= 1, height >= 1, and right <= frameWidth, bottom <= frameHeight.
     */
    fun toPixelRect(frameWidth: Int, frameHeight: Int): PixelRect? {
        if (frameWidth <= 0 || frameHeight <= 0) return null
        val pxLeft = (left * frameWidth).roundToInt().coerceIn(0, frameWidth - 1)
        val pxTop = (top * frameHeight).roundToInt().coerceIn(0, frameHeight - 1)
        val pxRight = (right * frameWidth).roundToInt().coerceIn(pxLeft + 1, frameWidth)
        val pxBottom = (bottom * frameHeight).roundToInt().coerceIn(pxTop + 1, frameHeight)
        return PixelRect(
            left = pxLeft,
            top = pxTop,
            width = pxRight - pxLeft,
            height = pxBottom - pxTop
        )
    }

    /**
     * Splits this horizontal strip into [count] equal slices (e.g., 5 TFT Shop cards).
     */
    fun subdivideHorizontal(
        count: Int,
        innerHorizontalInsetFraction: Float = 0.04f
    ): List<NormalizedRect> {
        require(count > 0) { "subdivideHorizontal count must be > 0" }
        val safeInset = innerHorizontalInsetFraction.coerceIn(0f, 0.25f)
        val step = widthFraction / count
        return List(count) { idx ->
            val rawLeft = left + idx * step
            val rawRight = left + (idx + 1) * step
            val inset = step * safeInset
            NormalizedRect(
                left = (rawLeft + inset).coerceIn(0f, 0.999f),
                top = top,
                right = (rawRight - inset).coerceIn((rawLeft + inset + 0.001f).coerceAtMost(1f), 1f),
                bottom = bottom
            )
        }
    }

    /**
     * Splits this vertical strip into [count] equal slices (e.g., 10 TFT item bench slots).
     */
    fun subdivideVertical(
        count: Int,
        innerVerticalInsetFraction: Float = 0.06f
    ): List<NormalizedRect> {
        require(count > 0) { "subdivideVertical count must be > 0" }
        val safeInset = innerVerticalInsetFraction.coerceIn(0f, 0.25f)
        val step = heightFraction / count
        return List(count) { idx ->
            val rawTop = top + idx * step
            val rawBottom = top + (idx + 1) * step
            val inset = step * safeInset
            NormalizedRect(
                left = left,
                top = (rawTop + inset).coerceIn(0f, 0.999f),
                right = right,
                bottom = (rawBottom - inset).coerceIn((rawTop + inset + 0.001f).coerceAtMost(1f), 1f)
            )
        }
    }
}

/**
 * Resolution-independent TFT Mobile HUD Region-of-Interest profile.
 *
 * Designed for TFT Mobile landscape gameplay:
 * - Core centered HUD regions (Stage, Timer, Gold, 5 Shop cards, 4x7 Opponent Board) automatically
 *   adjust horizontal margins on ultra-wide phones (19.5:9, 20:9, 21:9) relative to 16:9 baseline.
 * - Edge-anchored regions (Left Item Bench, Trait Sidebar, Level badge, Right Lobby/HP Sidebar)
 *   stay pinned near safe screen insets.
 */
data class TftRoiProfile(
    val stageRoi: NormalizedRect,
    val roundTimerRoi: NormalizedRect,
    val phaseIndicatorRoi: NormalizedRect,
    val goldRoi: NormalizedRect,
    val levelRoi: NormalizedRect,
    val hpRoi: NormalizedRect,
    val shopSlotCardRois: List<NormalizedRect>,
    val shopSlotNameRois: List<NormalizedRect>,
    val itemBenchSlotRois: List<NormalizedRect>,
    val viewedPlayerNameRoi: NormalizedRect,
    val lobbySidebarRoi: NormalizedRect,
    val opponentBoardRoi: NormalizedRect,
    val traitSidebarRoi: NormalizedRect
) {
    init {
        require(shopSlotCardRois.size == SHOP_SLOT_COUNT) {
            "Expected exactly $SHOP_SLOT_COUNT shopSlotCardRois, got ${shopSlotCardRois.size}"
        }
        require(shopSlotNameRois.size == SHOP_SLOT_COUNT) {
            "Expected exactly $SHOP_SLOT_COUNT shopSlotNameRois, got ${shopSlotNameRois.size}"
        }
        require(itemBenchSlotRois.isNotEmpty()) {
            "Expected at least one item bench slot ROI"
        }
    }

    companion object {
        const val SHOP_SLOT_COUNT: Int = 5
        const val ITEM_BENCH_SLOT_COUNT: Int = 10
        private const val CORE_ASPECT_16_9: Float = 16f / 9f

        /**
         * Builds an aspect-ratio-adapted [TftRoiProfile] for the given capture dimensions.
         */
        fun forDisplayDimensions(width: Int, height: Int): TftRoiProfile {
            val safeLong = max(width, height).coerceAtLeast(1)
            val safeShort = min(width, height).coerceAtLeast(1)
            val aspectRatio = safeLong.toFloat() / safeShort.toFloat()

            // Core 16:9 regions mapped into actual ultra-wide aspect ratio
            val stageRoi = mapCore16By9(NormalizedRect(0.365f, 0.004f, 0.465f, 0.072f), aspectRatio)
            val roundTimerRoi = mapCore16By9(NormalizedRect(0.465f, 0.004f, 0.560f, 0.072f), aspectRatio)
            val phaseIndicatorRoi = mapCore16By9(NormalizedRect(0.440f, 0.008f, 0.575f, 0.068f), aspectRatio)
            val viewedPlayerNameRoi = mapCore16By9(NormalizedRect(0.210f, 0.004f, 0.365f, 0.075f), aspectRatio)
            val goldRoi = mapCore16By9(NormalizedRect(0.445f, 0.725f, 0.555f, 0.805f), aspectRatio)

            val shopCardsStrip = mapCore16By9(NormalizedRect(0.185f, 0.805f, 0.815f, 0.990f), aspectRatio)
            val shopNamesStrip = mapCore16By9(NormalizedRect(0.185f, 0.915f, 0.815f, 0.988f), aspectRatio)
            val shopSlotCardRois = shopCardsStrip.subdivideHorizontal(SHOP_SLOT_COUNT, innerHorizontalInsetFraction = 0.03f)
            val shopSlotNameRois = shopNamesStrip.subdivideHorizontal(SHOP_SLOT_COUNT, innerHorizontalInsetFraction = 0.04f)

            val opponentBoardRoi = mapCore16By9(NormalizedRect(0.180f, 0.210f, 0.820f, 0.740f), aspectRatio)

            // Safe horizontal inset for camera cutouts on modern edge-to-edge Android phones
            val sideInset = if (aspectRatio > 1.9f) 0.025f else 0.005f

            val levelRoi = NormalizedRect(
                left = sideInset,
                top = 0.770f,
                right = (sideInset + 0.135f).coerceAtMost(0.22f),
                bottom = 0.885f
            )

            // Left item bench strip (10 component/item slots)
            val itemBenchStrip = NormalizedRect(
                left = sideInset,
                top = 0.180f,
                right = (sideInset + 0.078f).coerceAtMost(0.14f),
                bottom = 0.720f
            )
            val itemBenchSlotRois = itemBenchStrip.subdivideVertical(ITEM_BENCH_SLOT_COUNT, innerVerticalInsetFraction = 0.06f)

            // Left trait synergy sidebar (used during Semi-Auto Scouting to read opponent traits)
            val traitSidebarRoi = NormalizedRect(
                left = (sideInset + 0.005f).coerceAtMost(0.10f),
                top = 0.120f,
                right = (sideInset + 0.165f).coerceAtMost(0.26f),
                bottom = 0.730f
            )

            // Right lobby scoreboard strip & player HP badge
            val rightLimit = (1f - sideInset).coerceAtLeast(0.92f)
            val lobbySidebarRoi = NormalizedRect(
                left = (rightLimit - 0.145f).coerceAtLeast(0.78f),
                top = 0.120f,
                right = rightLimit,
                bottom = 0.840f
            )
            val hpRoi = NormalizedRect(
                left = (rightLimit - 0.145f).coerceAtLeast(0.78f),
                top = 0.080f,
                right = rightLimit,
                bottom = 0.230f
            )

            return TftRoiProfile(
                stageRoi = stageRoi,
                roundTimerRoi = roundTimerRoi,
                phaseIndicatorRoi = phaseIndicatorRoi,
                goldRoi = goldRoi,
                levelRoi = levelRoi,
                hpRoi = hpRoi,
                shopSlotCardRois = shopSlotCardRois,
                shopSlotNameRois = shopSlotNameRois,
                itemBenchSlotRois = itemBenchSlotRois,
                viewedPlayerNameRoi = viewedPlayerNameRoi,
                lobbySidebarRoi = lobbySidebarRoi,
                opponentBoardRoi = opponentBoardRoi,
                traitSidebarRoi = traitSidebarRoi
            )
        }

        internal fun mapCore16By9(coreRect: NormalizedRect, actualAspectRatio: Float): NormalizedRect {
            if (actualAspectRatio <= CORE_ASPECT_16_9 + 0.01f) {
                return coreRect
            }
            val coreWidthFraction = (CORE_ASPECT_16_9 / actualAspectRatio).coerceIn(0.55f, 1f)
            val horizontalMargin = (1f - coreWidthFraction) * 0.5f
            val mappedLeft = (horizontalMargin + coreRect.left * coreWidthFraction).coerceIn(0f, 0.998f)
            val mappedRight = (horizontalMargin + coreRect.right * coreWidthFraction)
                .coerceIn((mappedLeft + 0.001f).coerceAtMost(1f), 1f)
            return NormalizedRect(
                left = mappedLeft,
                top = coreRect.top,
                right = mappedRight,
                bottom = coreRect.bottom
            )
        }
    }
}
