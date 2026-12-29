package com.tftcoach.app.service

import android.graphics.Bitmap
import android.graphics.Color
import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.domain.vision.CaptureEvent
import com.tftcoach.app.domain.vision.GameFrameRoiBitmaps
import com.tftcoach.app.domain.vision.GamePhase
import com.tftcoach.app.domain.vision.OcrTextRecognizer
import com.tftcoach.app.domain.vision.ScoutedOpponentBoard
import com.tftcoach.app.domain.vision.VisionEngine
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenCapturePipelineTest {

    private val catalog = listOf(
        ChampionEntity(
            id = "TFT_Ahri",
            name = "Ahri",
            cost = 4,
            traits = listOf("Arcana", "Scholar"),
            skillDesc = "Orbs",
            manaStart = 20,
            manaMax = 60,
            poolSize = 10
        ),
        ChampionEntity(
            id = "TFT_Jinx",
            name = "Jinx",
            cost = 5,
            traits = listOf("Rebel", "Ambusher"),
            skillDesc = "Rocket",
            manaStart = 0,
            manaMax = 60,
            poolSize = 9
        )
    )

    @Test
    fun optimalCaptureSize_capsLongEdgeAt1280AndEnforcesEvenDimensions() {
        val (w20x9, h20x9) = MediaProjectionFrameSource.computeOptimalCaptureSize(2400, 1080)
        assertEquals(1280, w20x9)
        assertEquals(576, h20x9)
        assertEquals(0, w20x9 % 2)
        assertEquals(0, h20x9 % 2)

        val (wOdd, hOdd) = MediaProjectionFrameSource.computeOptimalCaptureSize(1081, 721)
        assertEquals(1080, wOdd)
        assertEquals(720, hOdd)
    }

    @Test
    fun semiAutoScoutTracker_gatesWithDHashHandlesJitterBounds7OpponentsAndComputesPool() {
        val tracker = SemiAutoScoutTracker(opponentRescoutCooldownMs = 2_000L)
        tracker.setOwnPlayerName("HungTFT")

        // First probe always runs OCR; identical hashes afterwards skip OCR
        assertTrue(tracker.shouldRunNameOcr(headerHash = 0x1111L, lobbyHash = 0x2222L))
        assertFalse(tracker.shouldRunNameOcr(headerHash = 0x1111L, lobbyHash = 0x2222L))
        // Large hash delta (>8 bits) triggers OCR
        assertTrue(tracker.shouldRunNameOcr(headerHash = 0xFFFF0000L, lobbyHash = 0x2222L))

        // Viewing own board -> no scout capture
        assertEquals(ScoutSwitchDecision.NoChange, tracker.evaluateViewedBoard("HungTFT", 10_000L))

        // Switch to Opponent 1 -> triggers capture
        val firstOpp = tracker.evaluateViewedBoard("KennenPro", 10_500L)
        assertTrue(firstOpp is ScoutSwitchDecision.CaptureOpponentBoard)
        assertEquals("KennenPro", (firstOpp as ScoutSwitchDecision.CaptureOpponentBoard).opponentName)

        // 1-char OCR jitter on same opponent within cooldown -> ignored
        assertEquals(ScoutSwitchDecision.NoChange, tracker.evaluateViewedBoard("KennenPr0", 11_000L))

        // Record Opponent 1 holding Ahri 2★ (3 copies)
        val summary1 = tracker.recordScoutedBoard(
            board = ScoutedOpponentBoard(
                opponentName = "KennenPro",
                normalizedOpponentKey = "kennenpro",
                stage = "4-2",
                timestampMillis = 11_100L,
                detectedTraits = listOf("Arcana"),
                contestedCopiesByChampion = mapOf("TFT_Ahri" to 3)
            ),
            catalog = catalog,
            trackedChampionIds = setOf("TFT_Ahri"),
            ownCopiesByChampion = mapOf("TFT_Ahri" to 3),
            nowMillis = 11_100L
        )
        assertEquals(1, summary1.totalContestedOpponents)
        assertEquals(3, summary1.totalContestedCopies)
        // Ahri pool_size=10 minus 3 opponent copies minus 3 own copies = 4 remaining
        assertEquals(4, summary1.remainingPoolByChampionId["TFT_Ahri"])

        // Switch to Opponent 2 -> triggers capture
        val secondOpp = tracker.evaluateViewedBoard("YasuoMain", 11_500L)
        assertTrue(secondOpp is ScoutSwitchDecision.CaptureOpponentBoard)
        val summary2 = tracker.recordScoutedBoard(
            board = ScoutedOpponentBoard(
                opponentName = "YasuoMain",
                normalizedOpponentKey = "yasuomain",
                stage = "4-2",
                timestampMillis = 11_600L,
                contestedCopiesByChampion = mapOf("TFT_Ahri" to 2, "TFT_Jinx" to 1)
            ),
            catalog = catalog,
            trackedChampionIds = setOf("TFT_Ahri"),
            ownCopiesByChampion = mapOf("TFT_Ahri" to 3),
            nowMillis = 11_600L
        )
        assertEquals(2, summary2.totalContestedOpponents)
        assertEquals(5, summary2.totalContestedCopies)
        assertEquals(2, summary2.remainingPoolByChampionId["TFT_Ahri"])
        assertEquals(8, summary2.remainingPoolByChampionId["TFT_Jinx"])

        // Return to own board -> signals ReturnedToOwnBoard(2) for DeepBrainEngine pre-fetching
        val returned = tracker.evaluateViewedBoard("HungTFT", 12_000L)
        assertEquals(ScoutSwitchDecision.ReturnedToOwnBoard(2), returned)

        // Bound check: recording 8 distinct opponents caps map size at 7
        for (i in 1..8) {
            tracker.recordScoutedBoard(
                board = ScoutedOpponentBoard(
                    opponentName = "Opp$i",
                    normalizedOpponentKey = "opp$i",
                    timestampMillis = 20_000L + i * 100L,
                    contestedCopiesByChampion = mapOf("TFT_Jinx" to 1)
                ),
                catalog = catalog,
                trackedChampionIds = setOf("TFT_Jinx"),
                nowMillis = 20_000L + i * 100L
            )
        }
        assertEquals(SemiAutoScoutTracker.MAX_LOBBY_OPPONENTS, tracker.currentSummary().scoutedBoards.size)
    }

    @Test
    fun screenCapturePipeline_detectsCombatTransitionScoutsOpponentAndRecyclesBitmaps() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val nowClock = AtomicLong(1_000_000L)
        val coordinator = ScreenCaptureCoordinator()
        coordinator.updateTrackedChampions(
            championIds = setOf("TFT_Ahri"),
            ownCopies = mapOf("TFT_Ahri" to 3)
        )

        val createdBitmaps = mutableListOf<Bitmap>()
        fun trackedBitmap(color: Int, brightLeftGradient: Boolean? = null): Bitmap {
            val bmp = Bitmap.createBitmap(24, 16, Bitmap.Config.ARGB_8888)
            if (brightLeftGradient != null) {
                for (y in 0 until 16) {
                    for (x in 0 until 24) {
                        val raw = (x * 255) / 23
                        val v = if (brightLeftGradient) 255 - raw else raw
                        bmp.setPixel(x, y, Color.rgb(v, v, v))
                    }
                }
            } else {
                bmp.eraseColor(color)
            }
            createdBitmaps.add(bmp)
            return bmp
        }

        val frameIndex = AtomicInteger(0)
        val scoutProbeIndex = AtomicInteger(0)

        // Tag text responses via unique bitmap identity map
        val ocrByBitmap = HashMap<Bitmap, String>()
        val fakeRecognizer = object : OcrTextRecognizer {
            override suspend fun recognizeText(bitmap: Bitmap): String = ocrByBitmap[bitmap].orEmpty()
            override fun close() = Unit
        }

        val visionEngine = VisionEngine(
            recognizer = fakeRecognizer,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher
        ).apply { updateCatalog(catalog) }

        val fakeSource = object : FrameAcquisitionSource {
            override val captureWidth: Int = 1280
            override val captureHeight: Int = 720

            override suspend fun acquireGameFrameRois(): GameFrameRoiBitmaps {
                val idx = frameIndex.getAndIncrement()
                val stageBmp = trackedBitmap(Color.WHITE).also { ocrByBitmap[it] = if (idx == 0) "3-1" else "3-2" }
                val goldBmp = trackedBitmap(Color.WHITE).also { ocrByBitmap[it] = if (idx == 0) "40" else "45" }
                val phaseBmp = trackedBitmap(
                    if (idx == 0) Color.rgb(30, 175, 225) else Color.rgb(220, 45, 30)
                )
                val playerBmp = trackedBitmap(Color.WHITE).also { ocrByBitmap[it] = "HungPlayer" }
                return GameFrameRoiBitmaps(
                    stageBitmap = stageBmp,
                    goldBitmap = goldBmp,
                    phaseIndicatorBitmap = phaseBmp,
                    viewedPlayerNameBitmap = playerBmp
                )
            }

            override suspend fun acquireScoutProbe(
                shouldCaptureBoard: (Bitmap?, Bitmap?) -> Boolean
            ): ScoutProbeCapture? {
                val step = scoutProbeIndex.getAndIncrement()
                val isOpponentStep = step == 0
                val headerBmp = trackedBitmap(
                    color = Color.BLUE,
                    brightLeftGradient = isOpponentStep
                ).also {
                    ocrByBitmap[it] = if (isOpponentStep) "RivalCarry" else "HungPlayer"
                }
                val lobbyBmp = trackedBitmap(
                    color = Color.RED,
                    brightLeftGradient = !isOpponentStep
                )
                if (!shouldCaptureBoard(headerBmp, lobbyBmp)) {
                    headerBmp.recycle()
                    lobbyBmp.recycle()
                    return null
                }
                val boardBmp = trackedBitmap(Color.DKGRAY).also {
                    ocrByBitmap[it] = "Ahri 2★"
                }
                val traitBmp = trackedBitmap(Color.DKGRAY).also {
                    ocrByBitmap[it] = "4 Arcana"
                }
                return ScoutProbeCapture(
                    headerBitmap = headerBmp,
                    lobbyBitmap = lobbyBmp,
                    opponentBoardBitmap = boardBmp,
                    traitSidebarBitmap = traitBmp
                )
            }

            override fun close() = Unit
        }

        val tracker = SemiAutoScoutTracker(opponentRescoutCooldownMs = 1_500L)
        val pipeline = ScreenCapturePipeline(
            frameSource = fakeSource,
            visionEngine = visionEngine,
            scoutTracker = tracker,
            coordinator = coordinator,
            defaultDispatcher = dispatcher,
            matchIntervalMs = 60_000L, // Drive deterministic manual steps in test
            scoutProbeIntervalMs = 60_000L,
            clockMillis = { nowClock.addAndGet(500L) }
        )

        val collectedEvents = mutableListOf<CaptureEvent>()
        val collectorJob = launch(dispatcher) {
            coordinator.captureEvents.take(4).collect { collectedEvents.add(it) }
        }

        // Start background scout worker & settings sync without infinite timer loops
        pipeline.start(launchPollingLoops = false)
        advanceUntilIdle()

        // Capture Frame 0 (PLANNING 3-1) -> auto-learns own player name "HungPlayer"
        pipeline.captureAndAnalyzeMatchFrame()
        // Capture Frame 1 (COMBAT 3-2) -> emits transition to combat + stage changed
        pipeline.captureAndAnalyzeMatchFrame()

        // Step 1 scout probe: swipes onto RivalCarry holding Ahri 2★ (3 copies)
        pipeline.runScoutProbeStep()
        advanceUntilIdle()

        // Step 2 scout probe: returns to HungPlayer -> emits ScoutingSessionFinished
        pipeline.runScoutProbeStep()
        advanceUntilIdle()

        pipeline.close()
        collectorJob.cancel()
        advanceUntilIdle()
        visionEngine.close()

        val frameEvents = collectedEvents.filterIsInstance<CaptureEvent.FrameAnalyzed>()
        assertTrue("Expected at least 2 frame events, got $collectedEvents", frameEvents.size >= 2)
        val combatFrame = frameEvents.first { it.observation.phase == GamePhase.COMBAT }
        assertTrue(combatFrame.isPhaseTransitionToCombat)
        assertTrue(combatFrame.isStageChanged)
        assertEquals("3-2", combatFrame.observation.stage)

        val scoutEvent = collectedEvents.filterIsInstance<CaptureEvent.OpponentScouted>().first()
        assertEquals("RivalCarry", scoutEvent.opponentBoard.opponentName)
        assertEquals(3, scoutEvent.contestedSummary.totalContestedCopies)
        assertEquals(4, scoutEvent.contestedSummary.remainingPoolByChampionId["TFT_Ahri"])

        val finishedEvent = collectedEvents.filterIsInstance<CaptureEvent.ScoutingSessionFinished>().first()
        assertEquals(1, finishedEvent.scoutedOpponentsCount)

        // Memory leak verification: EVERY single Bitmap allocated during capture & scouting must be recycled!
        assertTrue("Expected bitmaps to be allocated during test", createdBitmaps.isNotEmpty())
        assertTrue(
            "All captured ROI Bitmaps must be recycled after pipeline processing & shutdown",
            createdBitmaps.all { it.isRecycled }
        )
    }
}
