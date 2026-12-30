package com.tftcoach.app.domain.engine

import android.content.Context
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
import com.tftcoach.app.data.security.MatchQueueMode
import com.tftcoach.app.data.security.OverlayHudSize
import com.tftcoach.app.data.security.PlaystyleGoal
import com.tftcoach.app.data.security.SecurePreferencesManager
import com.tftcoach.app.domain.reflection.PostGameReflectionEngine
import com.tftcoach.app.domain.reflection.ReflectionResult
import com.tftcoach.app.domain.vision.ContestedPoolSummary
import com.tftcoach.app.domain.vision.GameFrameObservation
import com.tftcoach.app.domain.vision.GamePhase
import com.tftcoach.app.domain.vision.ScoutedOpponentBoard
import com.tftcoach.app.domain.vision.ShopSlotObservation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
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
class TacticalSimulationEngineTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var securePrefs: SecurePreferencesManager
    private val simulator = TacticalSimulationEngine()

    private val champions = listOf(
        ChampionEntity("TFT_Ahri", "Ahri", 4, listOf("Arcana", "Scholar"), "Orb", 20, 60, 10),
        ChampionEntity("TFT_TahmKench", "Tahm Kench", 4, listOf("Arcana", "Vanguard"), "Dive", 30, 90, 10),
        ChampionEntity("TFT_Varus", "Varus", 4, listOf("Pyro", "Blaster"), "Supernova", 30, 100, 10),
        ChampionEntity("TFT_Nasus", "Nasus", 4, listOf("Pyro", "Shapeshifter"), "Fury", 0, 80, 10),
        ChampionEntity("TFT_Jinx", "Jinx", 3, listOf("Sugarcraft", "Hunter"), "Excited", 0, 50, 18)
    )

    private val items = listOf(
        ItemEntity("TFT_Item_Tear", "Tear", emptyList(), "+15 Mana", isComponent = true),
        ItemEntity("TFT_Item_BFSword", "BF Sword", emptyList(), "+10 AD", isComponent = true),
        ItemEntity("TFT_Item_BlueBuff", "Blue Buff", listOf("TFT_Item_Tear", "TFT_Item_Tear"), "Mana", isComponent = false),
        ItemEntity("TFT_Item_IE", "Infinity Edge", listOf("TFT_Item_BFSword", "TFT_Item_BFSword"), "Crit", isComponent = false)
    )

    private val compAhri = MetaCompEntity(
        compId = "comp_ahri",
        patchVersion = "14.24",
        compName = "Ahri Arcana Flex",
        tier = CompTier.S,
        coreChampions = listOf("TFT_Ahri", "TFT_TahmKench"),
        bisItems = mapOf("TFT_Ahri" to listOf("Blue Buff")),
        rollLevel = 8,
        avgPlacement = 3.70
    )

    private val compVarus = MetaCompEntity(
        compId = "comp_varus",
        patchVersion = "14.24",
        compName = "Varus Pyro Blaster",
        tier = CompTier.S,
        coreChampions = listOf("TFT_Varus", "TFT_Nasus"),
        bisItems = mapOf("TFT_Varus" to listOf("Infinity Edge")),
        rollLevel = 8,
        avgPlacement = 3.65
    )

    private val compJinxReroll = MetaCompEntity(
        compId = "comp_jinx",
        patchVersion = "14.24",
        compName = "Jinx Hunter Reroll",
        tier = CompTier.A,
        coreChampions = listOf("TFT_Jinx"),
        bisItems = mapOf("TFT_Jinx" to listOf("Infinity Edge")),
        rollLevel = 7,
        avgPlacement = 3.95
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = AppDatabase.createInMemoryForTesting(context)
        val prefs = context.getSharedPreferences("test_tactical_sim_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        securePrefs = SecurePreferencesManager(prefs)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun simulator_detectsContestedTargetAndRecommendsOpenPivotComp() {
        val obs = GameFrameObservation(
            timestampMillis = 1_000L,
            stage = "4-1",
            gold = 48,
            level = 7,
            hp = 68,
            phase = GamePhase.PLANNING,
            shopSlots = listOf(ShopSlotObservation(0, "Varus", "TFT_Varus", "Varus", 4, 0.99f))
        )
        val contested = ContestedPoolSummary(
            totalContestedOpponents = 2,
            totalContestedCopies = 6,
            copiesByChampionId = mapOf("TFT_Ahri" to 6),
            remainingPoolByChampionId = mapOf("TFT_Ahri" to 4),
            scoutedBoards = mapOf(
                "opp1" to ScoutedOpponentBoard(
                    "Opp1", "opp1", "4-1", 900L, listOf("Arcana"),
                    contestedCopiesByChampion = mapOf("TFT_Ahri" to 3)
                ),
                "opp2" to ScoutedOpponentBoard(
                    "Opp2", "opp2", "4-1", 950L, listOf("Arcana"),
                    contestedCopiesByChampion = mapOf("TFT_Ahri" to 3)
                )
            ),
            updatedAtMillis = 950L
        )

        val plan = simulator.analyze(
            observation = obs,
            contestedSummary = contested,
            targetComp = compAhri,
            allMetaComps = listOf(compAhri, compVarus, compJinxReroll),
            championsCatalog = champions,
            itemsCatalog = items,
            rankTier = RankTier.DIAMOND,
            isHighElo = true,
            queueMode = MatchQueueMode.RANKED,
            playstyleGoal = PlaystyleGoal.SAFE_2_STAR
        )

        assertEquals(TacticalActionType.PIVOT_COMP, plan.recommendedAction)
        assertNotNull(plan.suggestedPivot)
        assertEquals("comp_varus", plan.suggestedPivot!!.comp.compId)
        assertEquals(0, plan.suggestedPivot!!.contestedOpponents)
        assertTrue(plan.evaluationTimeMs < 50L)

        // FastBrainEngine should also fire instant pivot warning once
        val fastBrain = FastBrainEngine(clockMillis = { 1_000L })
        val alerts = fastBrain.evaluate(obs, isHighEloMode = true, tacticalPlan = plan)
        assertTrue(alerts.any { it.type == FastAlertType.CONTESTED_PIVOT_WARNING })
        assertTrue(alerts.first { it.type == FastAlertType.CONTESTED_PIVOT_WARNING }.spokenMessage.contains("Varus"))
    }

    @Test
    fun simulator_triggersEmergencyRollStabilizeOnCriticalHpAndWarnsFastBrain() {
        val obs = GameFrameObservation(
            timestampMillis = 2_000L,
            stage = "4-5",
            gold = 38,
            level = 8,
            hp = 24,
            phase = GamePhase.PLANNING
        )

        val plan = simulator.analyze(
            observation = obs,
            contestedSummary = ContestedPoolSummary(),
            targetComp = compVarus,
            allMetaComps = listOf(compVarus, compAhri),
            championsCatalog = champions,
            itemsCatalog = items,
            rankTier = RankTier.PLATINUM,
            isHighElo = true,
            queueMode = MatchQueueMode.RANKED,
            playstyleGoal = PlaystyleGoal.SAFE_2_STAR,
            recentHpDelta = -16
        )

        assertEquals(TacticalActionType.ROLL_STABILIZE, plan.recommendedAction)
        assertTrue(plan.simulation.recommendedRollFloorGold <= 10)
        assertNotNull(plan.primaryCarryOdds)
        assertTrue(plan.primaryCarryOdds!!.hitInBudgetChancePercent > 40.0)

        val fastBrain = FastBrainEngine(clockMillis = { 2_000L })
        val alerts = fastBrain.evaluate(obs, isHighEloMode = true, tacticalPlan = plan)
        assertTrue(alerts.any { it.type == FastAlertType.LOW_HP_STABILIZE })
    }

    @Test
    fun simulator_checks3StarFeasibilityAndSlowRollDiscipline() {
        val obs = GameFrameObservation(
            timestampMillis = 3_000L,
            stage = "3-5",
            gold = 54,
            level = 7,
            hp = 72,
            phase = GamePhase.PLANNING
        )

        // Open pool -> safe slow-roll above 50g
        val openPlan = simulator.analyze(
            observation = obs,
            contestedSummary = ContestedPoolSummary(),
            targetComp = compJinxReroll,
            allMetaComps = listOf(compJinxReroll),
            championsCatalog = champions,
            itemsCatalog = items,
            rankTier = RankTier.GOLD,
            isHighElo = false,
            queueMode = MatchQueueMode.NORMAL,
            playstyleGoal = PlaystyleGoal.REROLL_3_STAR
        )
        assertEquals(TacticalActionType.SLOW_ROLL_50, openPlan.recommendedAction)
        assertTrue(openPlan.primaryCarryOdds!!.canSafelyChase3Star)

        // Heavily contested 3-cost pool -> aborts 3* chase and pushes level instead
        val contested = ContestedPoolSummary(
            totalContestedOpponents = 1,
            totalContestedCopies = 6,
            copiesByChampionId = mapOf("TFT_Jinx" to 6),
            remainingPoolByChampionId = mapOf("TFT_Jinx" to 12)
        )
        val contestedPlan = simulator.analyze(
            observation = obs,
            contestedSummary = contested,
            targetComp = compJinxReroll,
            allMetaComps = listOf(compJinxReroll),
            championsCatalog = champions,
            itemsCatalog = items,
            rankTier = RankTier.GOLD,
            isHighElo = false,
            queueMode = MatchQueueMode.NORMAL,
            playstyleGoal = PlaystyleGoal.REROLL_3_STAR
        )
        assertFalse(contestedPlan.primaryCarryOdds!!.canSafelyChase3Star)
        assertEquals(TacticalActionType.PUSH_LEVEL_XP, contestedPlan.recommendedAction)
    }

    @Test
    fun reflectionEngine_diagnosesQuantitativeLeaksAndReinforcesWinningLessons() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeClient = object : AiStreamingClient {
            override fun streamCompletion(request: AiRequest, apiKey: String, model: String): Flow<AiStreamEvent> = flowOf()
            override suspend fun complete(request: AiRequest, apiKey: String, model: String): Result<String> = Result.success("{}")
        }
        val unified = UnifiedAiCoachClient(securePrefs, geminiClient = fakeClient, openAiClient = fakeClient)
        val engine = PostGameReflectionEngine(database = database, aiClient = unified, ioDispatcher = dispatcher)

        // 1. Quantitative mistake diagnostics
        val snapshots = listOf(
            RoundSnapshotEntity(0, "m1", "3-1", gold = 14, level = 5, hp = 80, board = emptyList(), bench = emptyList(), items = listOf("Tear", "Rod", "Belt"), contestedCount = 4),
            RoundSnapshotEntity(0, "m1", "4-2", gold = 36, level = 7, hp = 24, board = emptyList(), bench = emptyList(), items = listOf("Tear", "Rod", "Belt", "Sword"), contestedCount = 4)
        )
        val findings = engine.diagnoseMatchMistakes(snapshots)
        assertTrue(findings.any { it.contains("36 vàng") })
        assertTrue(findings.any { it.contains("tranh bài") })
        assertTrue(findings.any { it.contains("-56 HP") })
        assertTrue(findings.any { it.contains("Vỡ kinh tế sớm") })

        // 2. Top 1-4 win reinforces applied lessons in Room DB
        val lessonId = database.aiLessonDao().upsertLessonWithReinforcement(
            AiLessonEntity(
                patchVersion = "14.24",
                rankTier = RankTier.DIAMOND,
                triggerContext = "stage_3_contested",
                lessonRule = "Xoay bài ngay khi có 2 nhà tranh carry chính.",
                createdAt = 1000L,
                weight = 1.0
            )
        )
        database.matchHistoryDao().upsertMatch(
            MatchHistoryEntity("m_win", 2000L, "14.24", RankTier.DIAMOND, 0, "Varus Pyro", false)
        )

        val winResult = engine.recordPlacementAndReflect(
            matchId = "m_win",
            finalPlacement = 2,
            compPlayed = "Varus Pyro",
            appliedLessonIds = setOf(lessonId)
        )
        assertTrue(winResult is ReflectionResult.Skipped)
        assertTrue((winResult as ReflectionResult.Skipped).reason.contains("củng cố trọng số"))
        val reinforced = database.aiLessonDao().getLessonById(lessonId)!!
        assertEquals(1.25, reinforced.weight, 0.001)

        // 3. Category-aware lesson retrieval matches stage_3_contested when querying stage_4_contested
        val matched = database.aiLessonDao().getTopRelevantLessons(
            patchVersion = "14.24",
            rankTier = RankTier.GOLD,
            triggerContext = "stage_4_contested",
            limit = 3,
            categoryKeyword = "contested"
        )
        assertEquals(1, matched.size)
        assertEquals(lessonId, matched.first().lessonId)
    }

    @Test
    fun securePreferences_persistsQueueModePlaystyleAndHudSize() {
        securePrefs.setMatchQueueMode(MatchQueueMode.RANKED)
        securePrefs.setPlaystyleGoal(PlaystyleGoal.REROLL_3_STAR)
        securePrefs.setOverlayHudSize(OverlayHudSize.LARGE)

        val settings = securePrefs.currentSettings
        assertEquals(MatchQueueMode.RANKED, settings.matchQueueMode)
        assertEquals(PlaystyleGoal.REROLL_3_STAR, settings.playstyleGoal)
        assertEquals(OverlayHudSize.LARGE, settings.overlayHudSize)
        assertEquals(OverlayHudSize.SMALL, settings.overlayHudSize.next())
    }
}
