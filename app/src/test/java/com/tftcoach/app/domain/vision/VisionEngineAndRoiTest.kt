package com.tftcoach.app.domain.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.tftcoach.app.data.local.AppDatabase
import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.entity.ItemEntity
import com.tftcoach.app.data.local.entity.MatchHistoryEntity
import com.tftcoach.app.data.local.model.RankTier
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VisionEngineAndRoiTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase

    private val sampleChampions = listOf(
        ChampionEntity(
            id = "TFT_Ahri",
            name = "Ahri",
            cost = 4,
            traits = listOf("Arcana", "Scholar"),
            skillDesc = "Fires spirit orbs.",
            manaStart = 20,
            manaMax = 60,
            poolSize = 10
        ),
        ChampionEntity(
            id = "TFT_TahmKench",
            name = "Tahm Kench",
            cost = 4,
            traits = listOf("Arcana", "Vanguard"),
            skillDesc = "Dives under enemies.",
            manaStart = 30,
            manaMax = 90,
            poolSize = 10
        ),
        ChampionEntity(
            id = "TFT_KSante",
            name = "K'Sante",
            cost = 3,
            traits = listOf("Bastion", "Heartsteel"),
            skillDesc = "Blocks incoming damage.",
            manaStart = 0,
            manaMax = 50,
            poolSize = 18
        ),
        ChampionEntity(
            id = "TFT_Jinx",
            name = "Jinx",
            cost = 5,
            traits = listOf("Rebel", "Ambusher"),
            skillDesc = "Super Mega Death Rocket.",
            manaStart = 0,
            manaMax = 60,
            poolSize = 9
        )
    )

    private val sampleItems = listOf(
        ItemEntity(
            id = "TFT_Item_BFSword",
            name = "Kiem B.F.",
            recipe = emptyList(),
            statsDesc = "+10% AD",
            isComponent = true
        ),
        ItemEntity(
            id = "TFT_Item_BlueBuff",
            name = "Bua Xanh",
            recipe = listOf("TFT_Item_Tear", "TFT_Item_Tear"),
            statsDesc = "Reduces max mana",
            isComponent = false
        )
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = AppDatabase.createInMemoryForTesting(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun roiProfile_scalesCenterHudForUltraWidePhonesAndClampsAllPixels() {
        val profile16x9 = TftRoiProfile.forDisplayDimensions(1920, 1080)
        val profile20x9 = TftRoiProfile.forDisplayDimensions(2400, 1080)

        // Core 16:9 shop bar shifts inward on 20:9 displays to account for horizontal letterbox margin
        assertTrue(profile20x9.shopSlotCardRois.first().left > profile16x9.shopSlotCardRois.first().left)
        assertTrue(profile20x9.shopSlotCardRois.last().right < profile16x9.shopSlotCardRois.last().right)

        assertEquals(5, profile20x9.shopSlotCardRois.size)
        assertEquals(5, profile20x9.shopSlotNameRois.size)
        assertEquals(10, profile20x9.itemBenchSlotRois.size)

        // Verify all 5 shop slots are strictly left-to-right non-overlapping
        for (i in 0 until 4) {
            assertTrue(profile20x9.shopSlotNameRois[i].right <= profile20x9.shopSlotNameRois[i + 1].left)
        }

        // Verify pixel clamping never overflows on odd or small dimensions
        val tinyRect = profile20x9.goldRoi.toPixelRect(10, 10)
        assertNotNull(tinyRect)
        assertTrue(tinyRect!!.left >= 0 && tinyRect.right <= 10)
        assertTrue(tinyRect.top >= 0 && tinyRect.bottom <= 10)
    }

    @Test
    fun roiCropper_cropsDirectFromPaddedRgbaBufferAndRecyclesDeterministically() {
        val width = 100
        val height = 50
        val pixelStride = 4
        val rowPaddingBytes = 64 // Simulates GPU stride alignment padding
        val rowStride = width * pixelStride + rowPaddingBytes
        val raw = ByteArray(rowStride * height)

        // Paint ROI area [x: 20..59, y: 10..29] with bright red RGBA (255, 0, 0, 255)
        for (y in 10 until 30) {
            for (x in 20 until 60) {
                val offset = y * rowStride + x * pixelStride
                raw[offset] = 0xFF.toByte()     // R
                raw[offset + 1] = 0x00.toByte() // G
                raw[offset + 2] = 0x00.toByte() // B
                raw[offset + 3] = 0xFF.toByte() // A
            }
        }

        val cropper = RoiCropper()
        val roi = NormalizedRect(0.20f, 0.20f, 0.60f, 0.60f)
        val cropped = cropper.cropFromRgbaBuffer(
            buffer = ByteBuffer.wrap(raw),
            imageWidth = width,
            imageHeight = height,
            pixelStride = pixelStride,
            rowStride = rowStride,
            roi = roi
        )

        assertNotNull(cropped)
        assertEquals(40, cropped!!.width)
        assertEquals(20, cropped.height)
        val centerPixel = cropped.getPixel(20, 10)
        assertEquals(255, Color.red(centerPixel))
        assertEquals(0, Color.green(centerPixel))
        assertEquals(0, Color.blue(centerPixel))

        // GameFrameRoiBitmaps.close() must recycle deterministically and be idempotent
        val bundle = GameFrameRoiBitmaps(goldBitmap = cropped)
        bundle.close()
        assertTrue(cropped.isRecycled)
        bundle.close() // Second close must be a safe no-op
    }

    @Test
    fun lightweightVisualMatcher_handlesDHashHistogramsOccupancyPhaseAndHexStars() {
        val matcher = LightweightVisualMatcher()

        // 1. dHash: left-bright gradient vs right-bright gradient -> maximum Hamming distance
        val leftBright = createHorizontalGradientArgb(36, 16, brightLeft = true)
        val rightBright = createHorizontalGradientArgb(36, 16, brightLeft = false)
        val hashA = matcher.computeDHash64FromArgb(leftBright, 36, 16)
        val hashB = matcher.computeDHash64FromArgb(rightBright, 36, 16)
        assertEquals(0, matcher.hammingDistance(hashA, hashA))
        assertTrue(matcher.hammingDistance(hashA, hashB) >= 32)

        // 2. ColorHistogram + ItemSignature matching
        val goldSwordPixels = createSolidArgb(24, 24, Color.rgb(230, 185, 40))
        val blueTearPixels = createSolidArgb(24, 24, Color.rgb(35, 130, 245))
        val emptyPedestalPixels = createSolidArgb(24, 24, Color.rgb(16, 18, 22))

        val swordHist = matcher.computeColorHistogramFromArgb(goldSwordPixels, 24, 24)!!
        val tearHist = matcher.computeColorHistogramFromArgb(blueTearPixels, 24, 24)!!
        assertTrue(matcher.bhattacharyyaSimilarity(swordHist, swordHist) > 0.99f)
        assertTrue(matcher.bhattacharyyaSimilarity(swordHist, tearHist) < 0.50f)

        val signatures = listOf(
            ItemVisualSignature("TFT_Item_BFSword", "Kiem B.F.", isComponent = true, histogram = swordHist),
            ItemVisualSignature("TFT_Item_BlueBuff", "Bua Xanh", isComponent = false, histogram = tearHist)
        )

        val emptySlot = matcher.analyzeItemBenchSlotFromArgb(0, emptyPedestalPixels, 24, 24, signatures)
        assertFalse(emptySlot.isOccupied)

        val matchedSword = matcher.analyzeItemBenchSlotFromArgb(1, goldSwordPixels, 24, 24, signatures)
        assertTrue(matchedSword.isOccupied)
        assertEquals("TFT_Item_BFSword", matchedSword.matchedItemId)
        assertTrue(matchedSword.isComponent)

        val matchedBlue = matcher.analyzeItemBenchSlotFromArgb(2, blueTearPixels, 24, 24, signatures)
        assertTrue(matchedBlue.isOccupied)
        assertEquals("TFT_Item_BlueBuff", matchedBlue.matchedItemId)
        assertFalse(matchedBlue.isComponent)

        // 3. Shop slot empty vs active card
        assertFalse(matcher.isShopSlotOccupiedFromArgb(emptyPedestalPixels, 24, 24))
        assertTrue(matcher.isShopSlotOccupiedFromArgb(goldSwordPixels, 24, 24))

        // 4. Phase indicator warm red (Combat) vs cool cyan (Planning)
        val combatPixels = createSolidArgb(40, 16, Color.rgb(220, 45, 30))
        val planningPixels = createSolidArgb(40, 16, Color.rgb(30, 175, 225))
        assertEquals(GamePhase.COMBAT, matcher.detectPhaseFromIndicatorArgb(combatPixels, 40, 16))
        assertEquals(GamePhase.PLANNING, matcher.detectPhaseFromIndicatorArgb(planningPixels, 40, 16))

        // 5. Hex board 3-star radiant gold cluster detection
        val boardW = 70
        val boardH = 40
        val boardPixels = createSolidArgb(boardW, boardH, Color.rgb(18, 22, 26))
        // Paint cell (row=1, col=2) with bright golden badge in upper half & colorful body
        for (y in 10 until 20) {
            for (x in 20 until 30) {
                boardPixels[y * boardW + x] = Color.rgb(245, 205, 35)
            }
        }
        val hints = matcher.detectBoardHexUnitHintsFromArgb(boardPixels, boardW, boardH)
        assertEquals(1, hints.size)
        assertEquals(1, hints[0].hexRow)
        assertEquals(2, hints[0].hexCol)
        assertEquals(3, hints[0].estimatedStarLevel)
    }

    @Test
    fun ocrParser_parsesNoisyHudFieldsAndFuzzyMatchesChampionsAndNames() {
        val parser = TftOcrParser()

        // Stage
        assertEquals("3-2", parser.parseStage("Stage 3 - 2"))
        assertEquals("2-1", parser.parseStage("2-l"))
        assertEquals("5-1", parser.parseStage("S_1"))
        assertNull(parser.parseStage("9-9"))
        assertTrue(parser.isCarouselStage("3-4"))
        assertFalse(parser.isCarouselStage("3-2"))

        // Gold (ignores XP/stage tokens, fixes O -> 0)
        assertEquals(50, parser.parseGold("5O"))
        assertEquals(42, parser.parseGold("3-2  42"))
        assertEquals(18, parser.parseGold("12/36 18"))

        // Level (ignores XP progress)
        assertEquals(8, parser.parseLevel("Lv. 8  24/48"))
        assertEquals(7, parser.parseLevel("Cấp 7"))

        // HP & Timer
        assertEquals(68, parser.parseHp("68/100"))
        assertEquals(92, parser.parseHp("92 HP"))
        assertEquals(7, parser.parseTimerSeconds("0:07"))
        assertEquals(25, parser.parseTimerSeconds("25s"))

        // Champion fuzzy matching from noisy shop OCR
        val ahri = parser.matchChampionFromShopOcr("4 Ahri", sampleChampions)
        assertEquals("TFT_Ahri", ahri?.champion?.id)

        val ksante = parser.matchChampionFromShopOcr("KSante 3", sampleChampions)
        assertEquals("TFT_KSante", ksante?.champion?.id)

        val tahm = parser.matchChampionFromShopOcr("Tahm Kencb", sampleChampions)
        assertEquals("TFT_TahmKench", tahm?.champion?.id)

        assertNull(parser.matchChampionFromShopOcr("xyz999", sampleChampions))

        // Player name jitter tolerance
        assertTrue(parser.areLikelySamePlayerName("KennenPro", "KennenPr0"))
        assertFalse(parser.areLikelySamePlayerName("KennenPro", "YasuoMain"))

        // Opponent board parsing with star copy accounting (2★ = 3 copies, 1★ = 1 copy)
        val oppResult = parser.parseOpponentBoard(
            traitSidebarText = "4 Arcana\n2 Scholar",
            boardText = "Ahri 2★\nTahm Kench\nAhri 1★",
            catalog = sampleChampions
        )
        assertEquals(listOf("Arcana", "Scholar"), oppResult.detectedTraits)
        assertEquals(3, oppResult.detectedChampions.size)
        assertEquals(4, oppResult.contestedCopiesByChampion["TFT_Ahri"])
        assertEquals(1, oppResult.contestedCopiesByChampion["TFT_TahmKench"])
    }

    @Test
    fun visionEngine_analyzesFrameWithRoomCatalogSkipsEmptyShopAndBuildsValidSnapshot() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        database.championDao().upsertAll(sampleChampions)
        database.itemDao().upsertAll(sampleItems)

        val stageBmp = createSolidBitmap(20, 10, Color.WHITE)
        val timerBmp = createSolidBitmap(20, 10, Color.WHITE)
        val phaseBmp = createSolidBitmap(20, 10, Color.rgb(30, 175, 225)) // Planning cyan
        val goldBmp = createSolidBitmap(20, 10, Color.WHITE)
        val levelBmp = createSolidBitmap(20, 10, Color.WHITE)
        val hpBmp = createSolidBitmap(20, 10, Color.WHITE)
        val playerBmp = createSolidBitmap(20, 10, Color.WHITE)

        val activeShopCard = createSolidBitmap(30, 40, Color.rgb(190, 150, 90))
        val boughtEmptyShopCard = createSolidBitmap(30, 40, Color.rgb(12, 12, 15))
        val shopName0 = createSolidBitmap(30, 12, Color.WHITE)
        val shopName1 = createSolidBitmap(30, 12, Color.WHITE)
        val shopName2 = createSolidBitmap(30, 12, Color.WHITE)
        val shopName3 = createSolidBitmap(30, 12, Color.WHITE)
        val shopName4 = createSolidBitmap(30, 12, Color.WHITE)

        val occupiedItemBmp = createSolidBitmap(24, 24, Color.rgb(230, 185, 40))
        val emptyItemBmp = createSolidBitmap(24, 24, Color.rgb(14, 16, 18))

        val ocrCalls = AtomicInteger(0)
        val fakeRecognizer = object : OcrTextRecognizer {
            var closed = false
            override suspend fun recognizeText(bitmap: Bitmap): String {
                ocrCalls.incrementAndGet()
                return when (bitmap) {
                    stageBmp -> "4-2"
                    timerBmp -> "07"
                    goldBmp -> "52"
                    levelBmp -> "Lv. 8"
                    hpBmp -> "64/100"
                    playerBmp -> "HungTFT"
                    shopName0 -> "4 Ahri"
                    shopName1 -> "SHOULD_NOT_BE_CALLED"
                    shopName2 -> "K'Sante"
                    shopName3 -> "Jinx 5"
                    shopName4 -> "Tahm Kench"
                    else -> ""
                }
            }

            override fun close() {
                closed = true
            }
        }

        val engine = VisionEngine(
            recognizer = fakeRecognizer,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher
        )
        engine.refreshCatalogFromDatabase(database)

        val rois = GameFrameRoiBitmaps(
            stageBitmap = stageBmp,
            roundTimerBitmap = timerBmp,
            phaseIndicatorBitmap = phaseBmp,
            goldBitmap = goldBmp,
            levelBitmap = levelBmp,
            hpBitmap = hpBmp,
            viewedPlayerNameBitmap = playerBmp,
            shopCardBitmaps = listOf(
                activeShopCard,
                boughtEmptyShopCard, // Slot 1 bought/empty -> OCR skipped!
                activeShopCard,
                activeShopCard,
                activeShopCard
            ),
            shopNameBitmaps = listOf(shopName0, shopName1, shopName2, shopName3, shopName4),
            itemBenchBitmaps = listOf(occupiedItemBmp, occupiedItemBmp, emptyItemBmp)
        )

        val obs = rois.use { engine.analyzeGameFrame(it, timestampMillis = 1_735_000_000_000L) }

        assertEquals("4-2", obs.stage)
        assertEquals(52, obs.gold)
        assertEquals(50, obs.interestBracket())
        assertEquals(8, obs.level)
        assertEquals(64, obs.hp)
        assertEquals(7, obs.prepRemainingSeconds)
        assertEquals(GamePhase.PLANNING, obs.phase)
        assertEquals("HungTFT", obs.viewedPlayerName)
        assertEquals(2, obs.occupiedItemBenchCount)
        assertEquals(2, obs.unslammedComponentCount)

        // Slot 1 was dark/purchased so OCR must NOT have been invoked for it (6 HUD + 4 active shop = 10)
        assertTrue(obs.shopSlots[1].isEmptyOrPurchased)
        assertNotEquals("SHOULD_NOT_BE_CALLED", obs.shopSlots[1].rawText)
        assertEquals(10, ocrCalls.get())
        assertEquals(listOf("Ahri", "K'Sante", "Jinx", "Tahm Kench"), obs.recognizedShopChampionNames())

        // Convert to Room RoundSnapshotEntity and persist with strict ForeignKey verification
        database.matchHistoryDao().upsertMatch(
            MatchHistoryEntity(
                matchId = "match_vision_01",
                timestamp = 1_735_000_000_000L,
                patchVersion = "14.24",
                userRank = RankTier.DIAMOND,
                finalPlacement = 0,
                compPlayed = "Arcana Flex"
            )
        )
        val snapshotEntity = obs.toRoundSnapshotEntity(
            matchId = "match_vision_01",
            contestedCount = 3
        )
        assertNotNull(snapshotEntity)
        val rowId = database.roundSnapshotDao().insertSnapshotVerified(snapshotEntity!!)
        assertTrue(rowId > 0L)
        assertEquals(1, database.roundSnapshotDao().countForMatch("match_vision_01"))

        engine.close()
        assertTrue(fakeRecognizer.closed)
    }

    private fun createSolidArgb(width: Int, height: Int, color: Int): IntArray =
        IntArray(width * height) { color }

    private fun createHorizontalGradientArgb(width: Int, height: Int, brightLeft: Boolean): IntArray {
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val ratio = x.toFloat() / (width - 1).coerceAtLeast(1)
                val v = if (brightLeft) ((1f - ratio) * 255).toInt() else (ratio * 255).toInt()
                pixels[y * width + x] = Color.rgb(v, v, v)
            }
        }
        return pixels
    }

    private fun createSolidBitmap(width: Int, height: Int, color: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
        }
}
