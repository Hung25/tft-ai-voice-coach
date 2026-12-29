package com.tftcoach.app.domain.engine

import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import com.tftcoach.app.data.local.AppDatabase
import com.tftcoach.app.data.local.entity.AiLessonEntity
import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.entity.ItemEntity
import com.tftcoach.app.data.local.entity.MatchHistoryEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.data.local.entity.RoundSnapshotEntity
import com.tftcoach.app.data.local.model.CompTier
import com.tftcoach.app.data.local.model.RankTier
import com.tftcoach.app.data.remote.client.AiStreamingClient
import com.tftcoach.app.data.remote.client.UnifiedAiCoachClient
import com.tftcoach.app.data.remote.model.AiRequest
import com.tftcoach.app.data.remote.model.AiStreamEvent
import com.tftcoach.app.data.security.AiProvider
import com.tftcoach.app.data.security.SecurePreferencesManager
import com.tftcoach.app.domain.reflection.PostGameReflectionEngine
import com.tftcoach.app.domain.reflection.ReflectionResult
import com.tftcoach.app.domain.vision.CaptureEvent
import com.tftcoach.app.domain.vision.ContestedPoolSummary
import com.tftcoach.app.domain.vision.GameFrameObservation
import com.tftcoach.app.domain.vision.GamePhase
import com.tftcoach.app.domain.vision.ScoutedOpponentBoard
import com.tftcoach.app.domain.vision.ShopSlotObservation
import com.tftcoach.app.service.ScreenCaptureCoordinator
import com.tftcoach.app.service.SentenceStreamBuffer
import com.tftcoach.app.service.StreamingTTSManager
import com.tftcoach.app.service.TtsEngineAdapter
import com.tftcoach.app.service.TtsUtteranceCallback
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrainsAndReflectionTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var securePrefs: SecurePreferencesManager
    private lateinit var fakeTtsEngine: RecordingTtsEngine
    private lateinit var ttsManager: StreamingTTSManager

    private data class SpokenLine(val text: String, val queueMode: Int)

    private class RecordingTtsEngine(
        private val callback: TtsUtteranceCallback
    ) : TtsEngineAdapter {
        val spoken = mutableListOf<SpokenLine>()
        override fun configureAudioAndLocale(locale: Locale, speechRate: Float, pitch: Float): Boolean = true
        override fun setSpeechRateAndPitch(speechRate: Float, pitch: Float) = Unit
        override fun speak(text: String, queueMode: Int, utteranceId: String): Int {
            spoken.add(SpokenLine(text, queueMode))
            callback.onStart(utteranceId)
            callback.onDone(utteranceId)
            return TextToSpeech.SUCCESS
        }
        override fun stop() = Unit
        override fun shutdown() = Unit
    }

    private val sampleChampions = listOf(
        ChampionEntity("TFT_Ahri", "Ahri", 4, listOf("Arcana", "Scholar"), "Orb", 20, 60, 10),
        ChampionEntity("TFT_TahmKench", "Tahm Kench", 4, listOf("Arcana", "Vanguard"), "Dive", 30, 90, 10),
        ChampionEntity("TFT_Jinx", "Jinx", 5, listOf("Rebel", "Ambusher"), "Rocket", 0, 60, 9)
    )

    private val sampleComp = MetaCompEntity(
        compId = "comp_arcana_ahri",
        patchVersion = "14.24",
        compName = "Ahri Arcana Flex",
        tier = CompTier.S,
        coreChampions = listOf("TFT_Ahri", "TFT_TahmKench"),
        bisItems = mapOf("TFT_Ahri" to listOf("Blue Buff", "Jeweled Gauntlet")),
        rollLevel = 8,
        avgPlacement = 3.68
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = AppDatabase.createInMemoryForTesting(context)
        val prefs = context.getSharedPreferences("test_phase4_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        securePrefs = SecurePreferencesManager(prefs)
        securePrefs.setProvider(AiProvider.GEMINI)
        securePrefs.setApiKey(AiProvider.GEMINI, "test-key-123")
        securePrefs.setRankTier(RankTier.DIAMOND)
        securePrefs.recordMetaSync("14.24", 1_735_000_000_000L)

        ttsManager = StreamingTTSManager(
            sentenceBuffer = SentenceStreamBuffer(),
            initialSpeechRate = 1.15f,
            initialPitch = 1.0f,
            engineFactory = { onInit, callback ->
                fakeTtsEngine = RecordingTtsEngine(callback)
                onInit(true, fakeTtsEngine)
            }
        )
    }

    @After
    fun tearDown() {
        ttsManager.release()
        database.close()
    }

    @Test
    fun fastBrainEngine_triggersShopInterestAndHighEloLowTimerUnder50msWithDeduplication() {
        var now = 10_000L
        val fastBrain = FastBrainEngine(clockMillis = { now })
        fastBrain.setTargetComp(sampleComp, sampleChampions)

        val obs1 = GameFrameObservation(
            timestampMillis = now,
            stage = "3-2",
            gold = 50,
            level = 6,
            hp = 78,
            prepRemainingSeconds = 6,
            phase = GamePhase.PLANNING,
            shopSlots = listOf(
                ShopSlotObservation(0, "Ahri", "TFT_Ahri", "Ahri", 4, 0.99f),
                ShopSlotObservation(1, "Jinx", "TFT_Jinx", "Jinx", 5, 0.98f)
            ),
            unslammedComponentCount = 3
        )

        val alerts = fastBrain.evaluate(obs1, isHighEloMode = true)
        assertEquals(3, alerts.size)
        assertTrue(alerts.all { it.evaluationTimeMs < 50L })
        assertEquals(FastAlertType.TARGET_CHAMPION_IN_SHOP, alerts[0].type)
        assertEquals(AlertPriority.URGENT_INTERRUPT, alerts[0].priority)
        assertEquals(FastAlertType.INTEREST_THRESHOLD_REACHED, alerts[1].type)
        assertEquals(AlertPriority.NORMAL_QUEUED, alerts[1].priority)
        assertEquals(FastAlertType.UNSLAMMED_ITEMS_LOW_TIMER, alerts[2].type)
        assertEquals(AlertPriority.URGENT_INTERRUPT, alerts[2].priority)

        // Dispatch to StreamingTTSManager -> urgent uses QUEUE_FLUSH, interest uses QUEUE_ADD
        fastBrain.dispatchAlerts(alerts, ttsManager)
        assertEquals(2, fakeTtsEngine.spoken.size)
        assertEquals(TextToSpeech.QUEUE_FLUSH, fakeTtsEngine.spoken[0].queueMode)
        assertTrue(fakeTtsEngine.spoken[0].text.contains("Ahri"))
        assertTrue(fakeTtsEngine.spoken[0].text.contains("mảnh đồ"))
        assertEquals(TextToSpeech.QUEUE_ADD, fakeTtsEngine.spoken[1].queueMode)
        assertTrue(fakeTtsEngine.spoken[1].text.contains("50 vàng"))

        // Re-evaluating unchanged frame 1.5s later must NOT spam duplicate alerts
        now += 1_500L
        assertTrue(fastBrain.evaluate(obs1.copy(timestampMillis = now), isHighEloMode = true).isEmpty())

        // High-Elo disabled on a new stage must suppress unslammed low-timer alert
        now += 5_000L
        val obsLowElo = obs1.copy(
            timestampMillis = now,
            stage = "3-3",
            shopSlots = emptyList(),
            prepRemainingSeconds = 5,
            unslammedComponentCount = 4
        )
        assertTrue(fastBrain.evaluate(obsLowElo, isHighEloMode = false).isEmpty())
    }

    @Test
    fun promptTemplates_coachSystemPromptContainsVerbatimTemplateAndAll5Placeholders() {
        val prompt = PromptTemplates.COACH_SYSTEM_PROMPT
        assertTrue(prompt.startsWith("Bạn là một Huấn luyện viên (Coach) Đấu Trường Chân Lý (TFT) trình độ Thách Đấu."))
        assertTrue(prompt.contains("- Mức rank hiện tại của người chơi: {{USER_RANK}}"))
        assertTrue(prompt.contains("- Trạng thái hiện tại (Stage, Vàng, Cấp, Máu, Tướng trên bàn/hàng chờ, Mảnh đồ): {{GAME_STATE_JSON}}"))
        assertTrue(prompt.contains("- Kết quả soi bài đối thủ (Số nhà đang tranh bài và tướng họ đang giữ): {{SCOUT_DATA_JSON}}"))
        assertTrue(prompt.contains("- Dữ liệu Meta bản vá hiện tại (Đội hình mạnh, kỹ năng tướng, công thức đồ liên quan): {{META_CONTEXT_JSON}}"))
        assertTrue(prompt.contains("- Bài học kinh nghiệm rút ra từ các trận thua trước: {{PAST_LESSONS}}"))
        assertTrue(prompt.contains("QUY TẮC TƯ DUY THEO MỨC RANK:"))
        assertTrue(prompt.contains("QUY TẮC ĐẦU RA (BẮT BUỘC ĐỂ ĐỌC GIỌNG NÓI NHANH):"))
        assertTrue(prompt.endsWith("- Tổng độ dài toàn bộ câu trả lời KHÔNG VƯỢT QUÁ 30 TỪ."))
    }

    @Test
    fun deepBrainEngine_prefetchesWithTop3LessonsAndSupportsImmediateAndMidStreamHandoff() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        database.championDao().upsertAll(sampleChampions)
        database.itemDao().upsertAll(
            listOf(
                ItemEntity("TFT_Item_Tear", "Nước Mắt Nữ Thần", emptyList(), "+15 Mana", isComponent = true),
                ItemEntity(
                    "TFT_Item_BlueBuff",
                    "Blue Buff",
                    listOf("TFT_Item_Tear", "TFT_Item_Tear"),
                    "Giảm năng lượng tối đa",
                    isComponent = false
                )
            )
        )
        database.metaCompDao().upsertAll(listOf(sampleComp))

        // Insert 4 lessons; DeepBrainEngine MUST select at most 3 most relevant ones
        repeat(4) { idx ->
            database.aiLessonDao().upsertLessonWithReinforcement(
                AiLessonEntity(
                    patchVersion = "14.24",
                    rankTier = if (idx < 3) RankTier.DIAMOND else RankTier.BRONZE,
                    triggerContext = if (idx < 2) "stage_3_contested" else "stage_4_rolldown",
                    lessonRule = "Quy tac chien thuat so ${idx + 1} giu kinh te va xoay bai.",
                    createdAt = 1_735_000_000_000L + idx,
                    weight = 2.0 - idx * 0.2
                )
            )
        }

        val capturedRequests = mutableListOf<AiRequest>()
        val midStreamGate = CompletableDeferred<Unit>()
        var callCount = 0

        val fakeClient = object : AiStreamingClient {
            override fun streamCompletion(request: AiRequest, apiKey: String, model: String): Flow<AiStreamEvent> {
                capturedRequests.add(request)
                val currentCall = ++callCount
                return if (currentCall == 1) {
                    flowOf(
                        AiStreamEvent.TextChunk("Có hai nhà tranh Ahri, "),
                        AiStreamEvent.TextChunk("giữ 50 vàng lên cấp 8 xoay bài ngay!"),
                        AiStreamEvent.Completed(
                            fullText = "Có hai nhà tranh Ahri, giữ 50 vàng lên cấp 8 xoay bài ngay!",
                            latencyToFirstTokenMs = 120L,
                            totalDurationMs = 380L
                        )
                    )
                } else {
                    flow {
                        emit(AiStreamEvent.TextChunk("Lên cấp 8 ở 4-2. "))
                        midStreamGate.await()
                        emit(AiStreamEvent.TextChunk("Roll giữ khung 2 sao ngay!"))
                        emit(
                            AiStreamEvent.Completed(
                                fullText = "Lên cấp 8 ở 4-2. Roll giữ khung 2 sao ngay!",
                                latencyToFirstTokenMs = 90L,
                                totalDurationMs = 500L
                            )
                        )
                    }
                }
            }

            override suspend fun complete(request: AiRequest, apiKey: String, model: String): Result<String> =
                Result.success("{}")
        }

        val unified = UnifiedAiCoachClient(securePrefs, geminiClient = fakeClient, openAiClient = fakeClient)
        val deepBrain = DeepBrainEngine(
            database = database,
            securePrefs = securePrefs,
            aiClient = unified,
            ttsManager = ttsManager,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            clockMillis = { 1_735_000_100_000L }
        )

        val contestedSummary = ContestedPoolSummary(
            totalContestedOpponents = 2,
            totalContestedCopies = 5,
            copiesByChampionId = mapOf("TFT_Ahri" to 5),
            remainingPoolByChampionId = mapOf("TFT_Ahri" to 2),
            scoutedBoards = mapOf(
                "opp1" to ScoutedOpponentBoard("Opp1", "opp1", "3-2", 1_735_000_050_000L, listOf("Arcana")),
                "opp2" to ScoutedOpponentBoard("Opp2", "opp2", "3-2", 1_735_000_060_000L, listOf("Scholar"))
            ),
            updatedAtMillis = 1_735_000_060_000L
        )
        val combatObs = GameFrameObservation(
            timestampMillis = 1_735_000_070_000L,
            stage = "3-2",
            gold = 48,
            level = 6,
            hp = 74,
            phase = GamePhase.COMBAT
        )

        // 1. Combat Pre-fetch completes silently without interrupting combat
        deepBrain.prefetchForNextRound(combatObs, contestedSummary, sampleComp, "Combat Pre-fetch")
        advanceUntilIdle()

        assertEquals(0, fakeTtsEngine.spoken.size)
        val cached = deepBrain.getPrefetchedAdviceSnapshot()
        assertNotNull(cached)
        assertEquals(3, cached!!.appliedLessonsCount)

        val firstRequest = capturedRequests.first()
        val sysPrompt = firstRequest.systemPrompt
        // All 5 placeholders in COACH_SYSTEM_PROMPT must be cleanly populated
        assertFalse("Unreplaced template placeholder found in systemPrompt", sysPrompt.contains("{{"))
        assertTrue(sysPrompt.contains("Kim Cương (DIAMOND)"))
        assertTrue(sysPrompt.contains("\"stage\":\"3-2\""))
        assertTrue(sysPrompt.contains("\"contested_opponents\":2"))
        assertTrue(sysPrompt.contains("Ahri Arcana Flex"))
        assertTrue(sysPrompt.contains("Blue Buff"))
        assertTrue(sysPrompt.contains("Nước Mắt Nữ Thần"))
        assertTrue(sysPrompt.contains("Quy tac chien thuat so 1"))
        assertFalse(sysPrompt.contains("Quy tac chien thuat so 4"))
        assertTrue(sysPrompt.contains("KHÔNG VƯỢT QUÁ 30 TỪ"))
        assertTrue(firstRequest.userPrompt.contains("stage_3_contested"))

        // 2. Next planning round starts -> delivers pre-fetched advice immediately!
        assertTrue(deepBrain.deliverPrefetchedForPlanningRound("3-3"))
        assertEquals(1, fakeTtsEngine.spoken.size)
        assertTrue(fakeTtsEngine.spoken.first().text.contains("xoay bài ngay!"))

        // 3. Mid-stream handoff: Planning starts while pre-fetch SSE is still streaming
        deepBrain.prefetchForNextRound(
            observation = combatObs.copy(stage = "4-1"),
            contestedSummary = contestedSummary.copy(updatedAtMillis = 1_735_000_200_000L),
            targetComp = sampleComp,
            reason = "Combat 4-1"
        )
        advanceUntilIdle() // Receives first chunk then suspends on midStreamGate

        assertTrue(deepBrain.deliverPrefetchedForPlanningRound("4-2"))
        // First buffered sentence is spoken immediately on handoff
        assertEquals(2, fakeTtsEngine.spoken.size)
        assertEquals("Lên cấp 8 ở 4-2.", fakeTtsEngine.spoken[1].text)

        // Release remaining SSE chunk -> piped live into TTS
        midStreamGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(3, fakeTtsEngine.spoken.size)
        assertEquals("Roll giữ khung 2 sao ngay!", fakeTtsEngine.spoken[2].text)

        deepBrain.close()
    }

    @Test
    fun postGameReflectionEngine_validatesMarkdownJsonPersistsMax2LessonsAndPreventsDoubleRun() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)

        val match = MatchHistoryEntity(
            matchId = "match_loss_7",
            timestamp = 1_735_000_000_000L,
            patchVersion = "14.24",
            userRank = RankTier.DIAMOND,
            finalPlacement = 0,
            compPlayed = "Ahri Arcana Flex",
            isAnalyzed = false
        )
        val snapshots = listOf(
            RoundSnapshotEntity(0, "match_loss_7", "4-2", 12, 7, 32, emptyList(), emptyList(), listOf("BFSword", "Rod"), contestedCount = 4),
            RoundSnapshotEntity(0, "match_loss_7", "2-1", 10, 4, 96, emptyList(), emptyList(), listOf("BFSword"), contestedCount = 0),
            RoundSnapshotEntity(0, "match_loss_7", "3-2", 44, 6, 65, emptyList(), emptyList(), listOf("BFSword", "Rod"), contestedCount = 3)
        )
        database.matchHistoryDao().insertMatchWithSnapshots(match, snapshots)

        // LLM returns markdown-fenced JSON with 1 invalid short rule + 3 valid rules (must cap at 2!)
        val fakeJsonResponse = """
            ```json
            {
              "loss_summary": "Cố chấp roll Ahri khi có 2 nhà tranh bài và giữ đồ quá lâu ở Stage 3.",
              "lessons": [
                {
                  "trigger_context": "Stage 3 Contested!",
                  "lesson_rule": "Không roll cạn tiền ở cấp 7 khi có từ 2 nhà tranh carry 4 vàng, giữ 50 vàng lên 8 xoay bài.",
                  "mistake_category": "contested"
                },
                {
                  "trigger_context": "bad",
                  "lesson_rule": "Quá ngắn",
                  "mistake_category": "econ"
                },
                {
                  "trigger_context": "Stage 3 Item Slam",
                  "lesson_rule": "Ghép ngay đồ đa dụng giữ máu khi dư từ 3 mảnh đồ trở lên trước vòng 3-5.",
                  "mistake_category": "items"
                },
                {
                  "trigger_context": "extra_third_rule",
                  "lesson_rule": "Bài học thứ 3 phải bị cắt bỏ vì tối đa chỉ lưu 2 bài học mỗi trận.",
                  "mistake_category": "tempo"
                }
              ]
            }
            ```
        """.trimIndent()

        var capturedPrompt = ""
        val fakeClient = object : AiStreamingClient {
            override fun streamCompletion(request: AiRequest, apiKey: String, model: String): Flow<AiStreamEvent> =
                flowOf()

            override suspend fun complete(request: AiRequest, apiKey: String, model: String): Result<String> {
                capturedPrompt = request.userPrompt
                assertTrue(request.expectJson)
                return Result.success(fakeJsonResponse)
            }
        }
        val unified = UnifiedAiCoachClient(securePrefs, geminiClient = fakeClient, openAiClient = fakeClient)
        val reflectionEngine = PostGameReflectionEngine(
            database = database,
            aiClient = unified,
            ioDispatcher = dispatcher,
            clockMillis = { 1_735_000_500_000L }
        )

        val result = reflectionEngine.recordPlacementAndReflect(
            matchId = "match_loss_7",
            finalPlacement = 7,
            compPlayed = "Ahri Arcana Flex"
        )
        assertTrue("Expected Success, got $result", result is ReflectionResult.Success)
        val success = result as ReflectionResult.Success
        assertEquals(2, success.savedLessons.size)
        assertEquals("stage_3_contested", success.savedLessons[0].triggerContext)
        assertEquals("stage_3_item_slam", success.savedLessons[1].triggerContext)

        // Snapshots must have been presented chronologically (2-1 -> 3-2 -> 4-2)
        val idx21 = capturedPrompt.indexOf("Stage 2-1")
        val idx32 = capturedPrompt.indexOf("Stage 3-2")
        val idx42 = capturedPrompt.indexOf("Stage 4-2")
        assertTrue(idx21 in 0 until idx32 && idx32 < idx42)

        // Room DB must mark match analyzed & persist exactly 2 lessons linked to sourceMatchId
        val updatedMatch = database.matchHistoryDao().getMatchById("match_loss_7")!!
        assertTrue(updatedMatch.isAnalyzed)
        assertEquals(7, updatedMatch.finalPlacement)
        assertEquals(2, database.aiLessonDao().getAllLessons().size)

        // Re-running reflection on the already-analyzed match must skip cleanly
        val secondRun = reflectionEngine.analyzeLosingMatch("match_loss_7")
        assertTrue(secondRun is ReflectionResult.Skipped)
    }

    @Test
    fun coachSessionOrchestrator_recordsUniqueStageSnapshotsAndDrivesBothBrains() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        database.championDao().upsertAll(sampleChampions)
        database.metaCompDao().upsertAll(listOf(sampleComp))

        val coordinator = ScreenCaptureCoordinator()
        val fakeClient = object : AiStreamingClient {
            override fun streamCompletion(request: AiRequest, apiKey: String, model: String): Flow<AiStreamEvent> =
                flowOf(
                    AiStreamEvent.TextChunk("Lên cấp 7 giữ chuỗi thắng nhé!"),
                    AiStreamEvent.Completed("Lên cấp 7 giữ chuỗi thắng nhé!", 100L, 250L)
                )

            override suspend fun complete(request: AiRequest, apiKey: String, model: String): Result<String> =
                Result.success("{}")
        }
        val unified = UnifiedAiCoachClient(securePrefs, geminiClient = fakeClient, openAiClient = fakeClient)
        val deepBrain = DeepBrainEngine(
            database = database,
            securePrefs = securePrefs,
            aiClient = unified,
            ttsManager = ttsManager,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        val orchestrator = CoachSessionOrchestrator(
            database = database,
            securePrefs = securePrefs,
            aiClient = unified,
            ttsManager = ttsManager,
            captureCoordinator = coordinator,
            deepBrainEngine = deepBrain,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            clockMillis = { 1_735_001_000_000L }
        )

        orchestrator.selectTargetComp(sampleComp)
        assertEquals(setOf("TFT_Ahri", "TFT_TahmKench"), coordinator.trackedChampionIds.value)

        // 1. Planning 3-1 with Ahri in shop -> FastBrain speaks immediately + records 1 snapshot
        orchestrator.handleCaptureEvent(
            CaptureEvent.FrameAnalyzed(
                observation = GameFrameObservation(
                    timestampMillis = 1_735_001_001_000L,
                    stage = "3-1",
                    gold = 30,
                    level = 6,
                    hp = 88,
                    phase = GamePhase.PLANNING,
                    shopSlots = listOf(ShopSlotObservation(0, "Ahri", "TFT_Ahri", "Ahri", 4, 0.99f))
                ),
                isPhaseTransitionToCombat = false,
                isStageChanged = true
            )
        )
        advanceUntilIdle()
        assertEquals(1, database.matchHistoryDao().count())
        assertEquals(1, database.roundSnapshotDao().countAll())
        assertTrue(fakeTtsEngine.spoken.any { it.text.contains("Ahri") })

        // 2. Duplicate frame on same stage 3-1 -> must NOT duplicate snapshot in Room
        orchestrator.handleCaptureEvent(
            CaptureEvent.FrameAnalyzed(
                observation = GameFrameObservation(
                    timestampMillis = 1_735_001_002_500L,
                    stage = "3-1",
                    gold = 30,
                    level = 6,
                    hp = 88,
                    phase = GamePhase.COMBAT
                ),
                isPhaseTransitionToCombat = true,
                isStageChanged = false
            )
        )
        advanceUntilIdle()
        assertEquals(1, database.roundSnapshotDao().countAll())
        assertNotNull(deepBrain.getPrefetchedAdviceSnapshot())

        // 3. New Planning stage 3-2 -> records 2nd snapshot & speaks pre-fetched combat advice!
        orchestrator.handleCaptureEvent(
            CaptureEvent.FrameAnalyzed(
                observation = GameFrameObservation(
                    timestampMillis = 1_735_001_030_000L,
                    stage = "3-2",
                    gold = 40,
                    level = 6,
                    hp = 88,
                    phase = GamePhase.PLANNING
                ),
                isPhaseTransitionToCombat = false,
                isStageChanged = true
            )
        )
        advanceUntilIdle()
        assertEquals(2, database.roundSnapshotDao().countAll())
        assertTrue(fakeTtsEngine.spoken.any { it.text.contains("giữ chuỗi thắng") })

        orchestrator.close()
    }
}
