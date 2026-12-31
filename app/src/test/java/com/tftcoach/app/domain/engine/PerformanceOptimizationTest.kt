package com.tftcoach.app.domain.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.model.RankTier
import com.tftcoach.app.data.remote.client.GeminiSseClient
import com.tftcoach.app.data.security.AiProvider
import com.tftcoach.app.data.security.MatchQueueMode
import com.tftcoach.app.data.security.OverlayHudSize
import com.tftcoach.app.data.security.PlaystyleGoal
import com.tftcoach.app.data.security.SecurePreferencesManager
import com.tftcoach.app.domain.vision.GameFrameRoiBitmaps
import com.tftcoach.app.domain.vision.GamePhase
import com.tftcoach.app.domain.vision.LightweightVisualMatcher
import com.tftcoach.app.domain.vision.OcrTextRecognizer
import com.tftcoach.app.domain.vision.TftOcrParser
import com.tftcoach.app.domain.vision.VisionEngine
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PerformanceOptimizationTest {

    @Test
    fun visionEngine_roiFingerprintCache_skipsUnchangedRoisAndReRunsOnlyChangedRoi() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ocrCalls = AtomicInteger(0)
        var nowMs = 1_000L

        val stageBmp = createPatternBitmap(width = 36, height = 18, seed = 101)
        val goldBmpV1 = createPatternBitmap(width = 36, height = 18, seed = 202)
        val goldBmpV2 = createPatternBitmap(width = 36, height = 18, seed = 999)
        val hpBmp = createPatternBitmap(width = 36, height = 18, seed = 303)
        val levelBmp = createPatternBitmap(width = 36, height = 18, seed = 404)
        val timerBmp = createPatternBitmap(width = 36, height = 18, seed = 505)
        val phaseBmp = createSolidBitmap(width = 24, height = 16, color = Color.rgb(30, 120, 210)) // PLANNING
        val shopCardOccupiedBmp = createPatternBitmap(width = 64, height = 32, seed = 606)
        val shopNameOccupiedBmp = createPatternBitmap(width = 64, height = 24, seed = 607)
        val shopEmptyBmp = createSolidBitmap(width = 64, height = 24, color = Color.rgb(12, 16, 24))

        val textByBitmap = IdentityHashMap<Bitmap, String>().apply {
            put(stageBmp, "3-2")
            put(goldBmpV1, "40")
            put(goldBmpV2, "52")
            put(hpBmp, "78")
            put(levelBmp, "Lv. 6")
            put(timerBmp, "18")
            put(shopNameOccupiedBmp, "Ahri 4")
        }

        val fakeRecognizer = object : OcrTextRecognizer {
            override suspend fun recognizeText(bitmap: Bitmap): String {
                ocrCalls.incrementAndGet()
                return textByBitmap[bitmap].orEmpty()
            }

            override fun close() = Unit
        }

        val engine = VisionEngine(
            recognizer = fakeRecognizer,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            elapsedRealtimeMs = { nowMs }
        )
        engine.updateCatalog(
            champions = listOf(
                ChampionEntity("TFT_Ahri", "Ahri", 4, listOf("Arcana"), "Orb", 20, 60, 10)
            )
        )

        fun buildFrame(goldBmp: Bitmap) = GameFrameRoiBitmaps(
            stageBitmap = stageBmp,
            roundTimerBitmap = timerBmp,
            phaseIndicatorBitmap = phaseBmp,
            goldBitmap = goldBmp,
            levelBitmap = levelBmp,
            hpBitmap = hpBmp,
            viewedPlayerNameBitmap = null,
            lobbySidebarBitmap = null,
            shopCardBitmaps = listOf(shopCardOccupiedBmp, shopEmptyBmp, shopEmptyBmp, shopEmptyBmp, shopEmptyBmp),
            shopNameBitmaps = listOf(shopNameOccupiedBmp, shopEmptyBmp, shopEmptyBmp, shopEmptyBmp, shopEmptyBmp),
            itemBenchBitmaps = emptyList()
        )

        // Frame 1: Cold cache -> runs OCR on stage, gold, hp, level, timer, and 1 occupied shop slot (6 calls)
        val obs1 = engine.analyzeGameFrame(buildFrame(goldBmpV1), timestampMillis = nowMs)
        val callsAfterFrame1 = ocrCalls.get()
        assertEquals("3-2", obs1.stage)
        assertEquals(40, obs1.gold)
        assertEquals(78, obs1.hp)
        assertEquals(6, obs1.level)
        assertEquals(listOf("Ahri"), obs1.recognizedShopChampionNames())
        assertEquals(6, callsAfterFrame1)

        // Frame 2 (1.5s later, identical pixels): 100% cache hit -> ZERO ML Kit OCR calls!
        nowMs += 1_500L
        val obs2 = engine.analyzeGameFrame(buildFrame(goldBmpV1), timestampMillis = nowMs)
        assertEquals(callsAfterFrame1, ocrCalls.get())
        assertEquals(40, obs2.gold)
        assertEquals("3-2", obs2.stage)
        assertEquals(listOf("Ahri"), obs2.recognizedShopChampionNames())

        // Frame 3 (0.4s later, ONLY gold ROI pixels changed): ONLY gold ROI invokes OCR (1 call)!
        nowMs += 400L
        val obs3 = engine.analyzeGameFrame(buildFrame(goldBmpV2), timestampMillis = nowMs)
        assertEquals(callsAfterFrame1 + 1, ocrCalls.get())
        assertEquals(52, obs3.gold)
        assertEquals("3-2", obs3.stage)

        // Reset cache -> next frame re-scans all 6 active ROIs cleanly
        engine.resetFrameCache()
        nowMs += 100L
        val obs4 = engine.analyzeGameFrame(buildFrame(goldBmpV2), timestampMillis = nowMs)
        assertEquals(callsAfterFrame1 + 1 + 6, ocrCalls.get())
        assertEquals(52, obs4.gold)

        engine.close()
    }

    @Test
    fun tftOcrParser_championCatalogIndex_matchesAccuratelyAndFast() {
        val parser = TftOcrParser()
        val catalog = (1..60).map { i ->
            ChampionEntity(
                id = "TFT_Champ$i",
                name = when (i) {
                    1 -> "Ahri"
                    2 -> "Kai'Sa"
                    3 -> "K'Sante"
                    4 -> "Cho'Gath"
                    5 -> "Jinx"
                    6 -> "Sion"
                    else -> "TacticianUnit$i"
                },
                cost = (i % 5) + 1,
                traits = listOf("Trait${i % 8}", "Origin${i % 6}"),
                skillDesc = "Skill $i",
                manaStart = 20,
                manaMax = 60,
                poolSize = 10
            )
        }
        val index = TftOcrParser.ChampionCatalogIndex(catalog)

        // Exact & noisy accuracy matches legacy linear matcher
        val queries = listOf("Ahri", "4 Ahri", "Kai'Sa", "Kaisa", "K'Sante", "Jlnx", "ChoGath", "TacticianUnit42")
        for (q in queries) {
            val indexedMatch = parser.matchChampionFromShopOcr(q, index)
            val legacyMatch = parser.matchChampionFromShopOcr(q, catalog)
            assertEquals("Mismatch for query '$q'", legacyMatch?.champion?.id, indexedMatch?.champion?.id)
            assertNotNull("Expected match for query '$q'", indexedMatch)
        }

        // Throughput check: 1,000 indexed lookups must finish effortlessly within budget
        val startNs = System.nanoTime()
        repeat(1_000) { iter ->
            val q = queries[iter % queries.size]
            assertNotNull(parser.matchChampionFromShopOcr(q, index))
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("Expected 1,000 indexed lookups < 250ms, took ${elapsedMs}ms", elapsedMs < 250L)
    }

    @Test
    fun lightweightVisualMatcher_zeroAllocBitmapApis_matchArgbArrayApis() {
        val matcher = LightweightVisualMatcher()

        // 1. Patterned bitmap: dHash + hasVisualDetail + shop occupied
        val patterned = createPatternBitmap(width = 64, height = 32, seed = 42)
        val pixels = IntArray(patterned.width * patterned.height)
        patterned.getPixels(pixels, 0, patterned.width, 0, 0, patterned.width, patterned.height)

        assertEquals(
            matcher.computeDHash64FromArgb(pixels, patterned.width, patterned.height),
            matcher.computeDHash64(patterned)
        )
        assertTrue(matcher.computeRoiFingerprint(patterned).hasVisualDetail)
        assertEquals(
            matcher.isShopSlotOccupiedFromArgb(pixels, patterned.width, patterned.height),
            matcher.isShopSlotOccupied(patterned)
        )

        // 2. Uniform solid dark bitmap: hasVisualDetail == false, shop empty
        val solidDark = createSolidBitmap(width = 48, height = 24, color = Color.rgb(10, 12, 16))
        assertFalse(matcher.computeRoiFingerprint(solidDark).hasVisualDetail)
        assertFalse(matcher.isShopSlotOccupied(solidDark))

        // 3. Red combat indicator bitmap matches COMBAT phase
        val combatRed = createSolidBitmap(width = 32, height = 16, color = Color.rgb(215, 45, 38))
        val combatPixels = IntArray(combatRed.width * combatRed.height)
        combatRed.getPixels(combatPixels, 0, combatRed.width, 0, 0, combatRed.width, combatRed.height)
        assertEquals(GamePhase.COMBAT, matcher.detectPhaseFromIndicator(combatRed))
        assertEquals(
            matcher.detectPhaseFromIndicatorArgb(combatPixels, combatRed.width, combatRed.height),
            matcher.detectPhaseFromIndicator(combatRed)
        )
    }

    @Test
    fun geminiSseClient_resolveFastThinkingConfig_returnsVerifiedSafeConfigs() {
        // Flash / Lite 3.x models -> MINIMAL thinking
        val flash36 = GeminiSseClient.resolveFastThinkingConfig("gemini-3.6-flash")
        assertNotNull(flash36)
        assertEquals("MINIMAL", flash36!!.thinkingLevel)
        assertEquals(false, flash36.includeThoughts)
        assertNull(flash36.thinkingBudget)

        val flashLite = GeminiSseClient.resolveFastThinkingConfig("gemini-3.1-flash-lite-preview")
        assertEquals("MINIMAL", flashLite?.thinkingLevel)

        // Gemini 4 / 3.8 / Pro models -> LOW thinking
        val gemini4 = GeminiSseClient.resolveFastThinkingConfig("gemini-4-hydrogen")
        assertEquals("LOW", gemini4?.thinkingLevel)
        assertEquals(false, gemini4?.includeThoughts)

        val pro31 = GeminiSseClient.resolveFastThinkingConfig("gemini-3.1-pro")
        assertEquals("LOW", pro31?.thinkingLevel)

        // Gemini 2.5 Flash -> thinkingBudget = 0
        val flash25 = GeminiSseClient.resolveFastThinkingConfig("gemini-2.5-flash")
        assertEquals(0, flash25?.thinkingBudget)
        assertNull(flash25?.thinkingLevel)
        assertEquals(false, flash25?.includeThoughts)

        // Unverified / legacy models -> null (never trigger HTTP 400)
        assertNull(GeminiSseClient.resolveFastThinkingConfig("gemini-helium"))
        assertNull(GeminiSseClient.resolveFastThinkingConfig("gemini-2.0-flash"))
        assertNull(GeminiSseClient.resolveFastThinkingConfig("unknown-custom-model"))
    }

    @Test
    fun securePreferencesManager_incrementalStateUpdates_remainConsistentWithStorage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_perf_prefs_sync", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val manager = SecurePreferencesManager(prefs)
        manager.setProvider(AiProvider.OPENAI)
        manager.setApiKey(AiProvider.OPENAI, "sk-fast-test")
        manager.setModel(AiProvider.OPENAI, "gpt-4.1-mini")
        manager.setRankTier(RankTier.MASTER)
        manager.setMatchQueueMode(MatchQueueMode.RANKED)
        manager.setPlaystyleGoal(PlaystyleGoal.REROLL_3_STAR)
        manager.setOverlayHudSize(OverlayHudSize.LARGE)
        manager.setTtsConfig(1.35f, 1.05f)

        val inMemory = manager.currentSettings
        assertEquals(AiProvider.OPENAI, inMemory.provider)
        assertTrue(inMemory.hasOpenAiKey)
        assertFalse(inMemory.hasGeminiKey)
        assertEquals("gpt-4.1-mini", inMemory.openAiModel)
        assertEquals(RankTier.MASTER, inMemory.rankTier)
        assertEquals(MatchQueueMode.RANKED, inMemory.matchQueueMode)
        assertEquals(PlaystyleGoal.REROLL_3_STAR, inMemory.playstyleGoal)
        assertEquals(OverlayHudSize.LARGE, inMemory.overlayHudSize)
        assertEquals(1.35f, inMemory.ttsSpeechRate, 0.001f)
        assertEquals(1.05f, inMemory.ttsPitch, 0.001f)

        // Fresh manager reading from the same SharedPreferences must match the incremental snapshot 100%
        val reloaded = SecurePreferencesManager(prefs).currentSettings
        assertEquals(inMemory, reloaded)

        manager.clearApiKey(AiProvider.OPENAI)
        assertFalse(manager.currentSettings.hasOpenAiKey)
        assertNull(manager.getApiKey(AiProvider.OPENAI))
    }

    private fun createSolidBitmap(width: Int, height: Int, color: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        return bmp
    }

    private fun createPatternBitmap(width: Int, height: Int, seed: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val hash = ((x * 31 + y * 17 + seed * 13) xor (seed shl 3)) and 0xFF
                val bright = (hash > 110)
                val r = if (bright) 225 else 24
                val g = if (bright) ((hash + seed) and 0xFF).coerceIn(140, 245) else 28
                val b = if (bright) ((hash * 3 + seed) and 0xFF).coerceIn(90, 240) else 42
                bmp.setPixel(x, y, Color.rgb(r, g, b))
            }
        }
        return bmp
    }
}
