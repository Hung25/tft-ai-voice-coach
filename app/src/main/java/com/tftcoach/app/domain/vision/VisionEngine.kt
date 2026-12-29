package com.tftcoach.app.domain.vision

import android.graphics.Bitmap
import androidx.annotation.VisibleForTesting
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tftcoach.app.data.local.AppDatabase
import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.entity.ItemEntity
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Internal OCR abstraction enabling deterministic JVM/Robolectric unit testing while production
 * binds directly to Google Play Services ML Kit Text Recognition (zero bundled OCR model bloat).
 */
internal interface OcrTextRecognizer : Closeable {
    suspend fun recognizeText(bitmap: Bitmap): String
}

/**
 * Thin Play Services ML Kit Text Recognition adapter (`play-services-mlkit-text-recognition`).
 */
internal class PlayServicesMlKitOcrRecognizer(
    private val client: TextRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
) : OcrTextRecognizer {

    private val closed = AtomicBoolean(false)

    override suspend fun recognizeText(bitmap: Bitmap): String {
        if (closed.get() || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return ""
        }
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        return client.process(inputImage).await().text.orEmpty()
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            client.close()
        }
    }
}

/**
 * Core Read-Only Computer Vision Engine for TFT AI Voice Coach.
 *
 * Architecture & Performance invariants:
 * - Zero OpenCV, zero bundled OCR models (uses Play Services ML Kit thin client).
 * - All image processing & parallel ROI OCR run strictly on [Dispatchers.Default].
 * - Room DB catalog refresh runs strictly on [Dispatchers.IO] and caches in-memory for < 1ms lookups.
 * - Skips OCR on empty/purchased shop slots using [LightweightVisualMatcher].
 * - Implements [Closeable] so ML Kit native handles are always released on Service destruction.
 */
class VisionEngine @VisibleForTesting internal constructor(
    private val recognizer: OcrTextRecognizer,
    private val visualMatcher: LightweightVisualMatcher = LightweightVisualMatcher(),
    private val ocrParser: TftOcrParser = TftOcrParser(),
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val elapsedRealtimeMs: () -> Long = { System.currentTimeMillis() }
) : Closeable {

    constructor(
        visualMatcher: LightweightVisualMatcher = LightweightVisualMatcher(),
        ocrParser: TftOcrParser = TftOcrParser(),
        defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : this(
        recognizer = PlayServicesMlKitOcrRecognizer(),
        visualMatcher = visualMatcher,
        ocrParser = ocrParser,
        defaultDispatcher = defaultDispatcher,
        ioDispatcher = ioDispatcher
    )

    private val closed = AtomicBoolean(false)
    private val championsCache = AtomicReference<List<ChampionEntity>>(emptyList())
    private val itemsCache = AtomicReference<List<ItemEntity>>(emptyList())
    private val itemSignatures = ConcurrentHashMap<String, ItemVisualSignature>()

    /**
     * Loads champions & items from Room DB on [Dispatchers.IO] into lock-free memory cache.
     */
    suspend fun refreshCatalogFromDatabase(database: AppDatabase) = withContext(ioDispatcher) {
        val champions = database.championDao().getAll()
        val items = database.itemDao().getAll()
        updateCatalog(champions = champions, items = items)
    }

    /**
     * Updates the in-memory champion and item metadata cache used for fuzzy OCR matching.
     */
    fun updateCatalog(
        champions: List<ChampionEntity>,
        items: List<ItemEntity> = emptyList()
    ) {
        championsCache.set(champions.toList())
        if (items.isNotEmpty()) {
            itemsCache.set(items.toList())
        }
    }

    /**
     * Returns the currently cached champions (used by SemiAutoScoutTracker for pool_size lookups).
     */
    fun currentChampions(): List<ChampionEntity> = championsCache.get()

    /**
     * Registers an optional runtime-calibrated item color histogram signature.
     */
    fun registerItemSignature(signature: ItemVisualSignature) {
        itemSignatures[signature.itemId] = signature
    }

    /**
     * Runs parallel ML Kit OCR + lightweight visual matching on all cropped match-rhythm HUD ROIs.
     * Caller owns [rois] lifecycle (typically inside `rois.use { ... }`).
     */
    suspend fun analyzeGameFrame(
        rois: GameFrameRoiBitmaps,
        timestampMillis: Long = System.currentTimeMillis()
    ): GameFrameObservation = withContext(defaultDispatcher) {
        if (closed.get()) {
            return@withContext GameFrameObservation(timestampMillis = timestampMillis)
        }

        val startMs = elapsedRealtimeMs()
        val catalog = championsCache.get()
        val registeredItemSigs = itemSignatures.values.toList()

        coroutineScope {
            val stageDeferred = async { safeRecognize(rois.stageBitmap) }
            val timerDeferred = async { safeRecognize(rois.roundTimerBitmap) }
            val goldDeferred = async { safeRecognize(rois.goldBitmap) }
            val levelDeferred = async { safeRecognize(rois.levelBitmap) }
            val hpDeferred = async { safeRecognize(rois.hpBitmap) }
            val playerNameDeferred = async { safeRecognize(rois.viewedPlayerNameBitmap) }

            val phaseVisualDeferred = async {
                visualMatcher.detectPhaseFromIndicator(rois.phaseIndicatorBitmap)
            }

            val shopSlotDeferreds = List(TftRoiProfile.SHOP_SLOT_COUNT) { idx ->
                async {
                    val cardBitmap = rois.shopCardBitmaps.getOrNull(idx)
                    val nameBitmap = rois.shopNameBitmaps.getOrNull(idx)
                    analyzeShopSlot(
                        slotIndex = idx,
                        cardBitmap = cardBitmap,
                        nameBitmap = nameBitmap,
                        catalog = catalog
                    )
                }
            }

            val itemBenchDeferred = async {
                rois.itemBenchBitmaps.mapIndexed { idx, slotBitmap ->
                    visualMatcher.analyzeItemBenchSlot(
                        slotIndex = idx,
                        slotBitmap = slotBitmap,
                        signatures = registeredItemSigs
                    )
                }
            }

            val stage = ocrParser.parseStage(stageDeferred.await())
            val prepSeconds = ocrParser.parseTimerSeconds(timerDeferred.await())
            val gold = ocrParser.parseGold(goldDeferred.await())
            val level = ocrParser.parseLevel(levelDeferred.await())
            val hp = ocrParser.parseHp(hpDeferred.await())
            val viewedPlayerName = ocrParser.normalizePlayerName(playerNameDeferred.await())
            val shopSlots = shopSlotDeferreds.awaitAll()
            val itemBenchSlots = itemBenchDeferred.await()
            val visualPhase = phaseVisualDeferred.await()

            val resolvedPhase = resolveGamePhase(
                stage = stage,
                visualPhase = visualPhase,
                prepSeconds = prepSeconds,
                shopSlots = shopSlots
            )

            val occupiedItems = itemBenchSlots.count { it.isOccupied }
            val unslammedComponents = itemBenchSlots.count { it.isOccupied && it.isComponent }
            val elapsed = (elapsedRealtimeMs() - startMs).coerceAtLeast(0L)

            GameFrameObservation(
                timestampMillis = timestampMillis,
                stage = stage,
                gold = gold,
                level = level,
                hp = hp,
                prepRemainingSeconds = if (resolvedPhase == GamePhase.PLANNING) prepSeconds else null,
                phase = resolvedPhase,
                viewedPlayerName = viewedPlayerName,
                shopSlots = shopSlots,
                itemBenchSlots = itemBenchSlots,
                occupiedItemBenchCount = occupiedItems,
                unslammedComponentCount = unslammedComponents,
                processingTimeMs = elapsed
            )
        }
    }

    /**
     * Fast single-ROI OCR for the viewed player name header during Semi-Auto Scouting.
     */
    suspend fun recognizeViewedPlayerName(headerBitmap: Bitmap?): String? = withContext(defaultDispatcher) {
        if (closed.get() || headerBitmap == null) return@withContext null
        ocrParser.normalizePlayerName(safeRecognize(headerBitmap))
    }

    /**
     * Analyzes a scouted opponent's arena & active trait sidebar in background [Dispatchers.Default]
     * to identify opponent champions/traits and count contested copies in the shared champion pool.
     */
    suspend fun analyzeOpponentBoard(
        opponentName: String,
        stage: String?,
        opponentBoardBitmap: Bitmap?,
        traitSidebarBitmap: Bitmap?,
        timestampMillis: Long = System.currentTimeMillis()
    ): ScoutedOpponentBoard = withContext(defaultDispatcher) {
        val startMs = elapsedRealtimeMs()
        val normalizedName = ocrParser.normalizePlayerName(opponentName) ?: opponentName.trim()
        val normalizedKey = ocrParser.playerNameKey(normalizedName).ifEmpty { normalizedName.lowercase() }

        if (closed.get()) {
            return@withContext ScoutedOpponentBoard(
                opponentName = normalizedName,
                normalizedOpponentKey = normalizedKey,
                stage = stage,
                timestampMillis = timestampMillis
            )
        }

        val catalog = championsCache.get()

        coroutineScope {
            val traitTextDeferred = async { safeRecognize(traitSidebarBitmap) }
            val boardTextDeferred = async { safeRecognize(opponentBoardBitmap) }
            val boardHashDeferred = async { visualMatcher.computeDHash64(opponentBoardBitmap) }
            val hexHintsDeferred = async { visualMatcher.detectBoardHexUnitHints(opponentBoardBitmap) }

            val parsed = ocrParser.parseOpponentBoard(
                traitSidebarText = traitTextDeferred.await(),
                boardText = boardTextDeferred.await(),
                catalog = catalog,
                starHints = hexHintsDeferred.await()
            )
            val boardHash = boardHashDeferred.await()
            val elapsed = (elapsedRealtimeMs() - startMs).coerceAtLeast(0L)

            ScoutedOpponentBoard(
                opponentName = normalizedName,
                normalizedOpponentKey = normalizedKey,
                stage = stage,
                timestampMillis = timestampMillis,
                detectedTraits = parsed.detectedTraits,
                detectedChampions = parsed.detectedChampions,
                contestedCopiesByChampion = parsed.contestedCopiesByChampion,
                boardVisualHash = boardHash,
                processingTimeMs = elapsed
            )
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { recognizer.close() }
        }
    }

    private suspend fun analyzeShopSlot(
        slotIndex: Int,
        cardBitmap: Bitmap?,
        nameBitmap: Bitmap?,
        catalog: List<ChampionEntity>
    ): ShopSlotObservation {
        if (cardBitmap != null && !visualMatcher.isShopSlotOccupied(cardBitmap)) {
            return ShopSlotObservation(
                slotIndex = slotIndex,
                isEmptyOrPurchased = true
            )
        }

        val rawText = safeRecognize(nameBitmap).trim()
        if (rawText.isEmpty()) {
            return ShopSlotObservation(
                slotIndex = slotIndex,
                rawText = "",
                isEmptyOrPurchased = cardBitmap != null && nameBitmap == null
            )
        }

        val match = ocrParser.matchChampionFromShopOcr(rawText, catalog)
        return if (match != null) {
            ShopSlotObservation(
                slotIndex = slotIndex,
                rawText = rawText,
                matchedChampionId = match.champion.id,
                matchedChampionName = match.champion.name,
                cost = match.champion.cost,
                confidence = match.confidence,
                isEmptyOrPurchased = false
            )
        } else {
            ShopSlotObservation(
                slotIndex = slotIndex,
                rawText = rawText,
                confidence = 0f,
                isEmptyOrPurchased = false
            )
        }
    }

    private fun resolveGamePhase(
        stage: String?,
        visualPhase: GamePhase,
        prepSeconds: Int?,
        shopSlots: List<ShopSlotObservation>
    ): GamePhase {
        if (ocrParser.isCarouselStage(stage)) {
            return GamePhase.CAROUSEL
        }
        if (visualPhase == GamePhase.COMBAT || visualPhase == GamePhase.PLANNING) {
            return visualPhase
        }
        if (prepSeconds != null && shopSlots.any { !it.isEmptyOrPurchased }) {
            return GamePhase.PLANNING
        }
        return GamePhase.UNKNOWN
    }

    private suspend fun safeRecognize(bitmap: Bitmap?): String {
        if (bitmap == null || bitmap.isRecycled || closed.get()) return ""
        return try {
            recognizer.recognizeText(bitmap)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            ""
        }
    }
}
