package com.tftcoach.app.ui

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import com.tftcoach.app.data.local.AppDatabase
import com.tftcoach.app.data.local.entity.AiLessonEntity
import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.entity.MatchHistoryEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.data.local.entity.RoundSnapshotEntity
import com.tftcoach.app.data.local.model.CompTier
import com.tftcoach.app.data.local.model.RankTier
import com.tftcoach.app.data.remote.client.AiStreamingClient
import com.tftcoach.app.data.remote.client.UnifiedAiCoachClient
import com.tftcoach.app.data.remote.model.AiRequest
import com.tftcoach.app.data.remote.model.AiStreamEvent
import com.tftcoach.app.data.remote.sync.DataSyncManager
import com.tftcoach.app.data.security.AiProvider
import com.tftcoach.app.data.security.SecurePreferencesManager
import com.tftcoach.app.domain.engine.CoachSessionOrchestrator
import com.tftcoach.app.service.CoachActionReceiver
import com.tftcoach.app.service.FloatingOverlayService
import com.tftcoach.app.service.ScreenCaptureCoordinator
import com.tftcoach.app.service.ScreenCaptureService
import com.tftcoach.app.service.SentenceStreamBuffer
import com.tftcoach.app.service.StreamingTTSManager
import com.tftcoach.app.service.TtsEngineAdapter
import com.tftcoach.app.service.TtsUtteranceCallback
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainViewModelAndOverlayLifecycleTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var securePrefs: SecurePreferencesManager
    private lateinit var ttsManager: StreamingTTSManager
    private lateinit var orchestrator: CoachSessionOrchestrator
    private lateinit var coordinator: ScreenCaptureCoordinator

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        database = AppDatabase.createInMemoryForTesting(context)
        val prefs = context.getSharedPreferences("test_phase5_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        securePrefs = SecurePreferencesManager(prefs)
        coordinator = ScreenCaptureCoordinator()

        val noopEngine = object : TtsEngineAdapter {
            override fun configureAudioAndLocale(locale: Locale, speechRate: Float, pitch: Float): Boolean = true
            override fun setSpeechRateAndPitch(speechRate: Float, pitch: Float) = Unit
            override fun speak(text: String, queueMode: Int, utteranceId: String): Int = TextToSpeech.SUCCESS
            override fun stop() = Unit
            override fun shutdown() = Unit
        }
        ttsManager = StreamingTTSManager(
            sentenceBuffer = SentenceStreamBuffer(),
            initialSpeechRate = 1.15f,
            initialPitch = 1.0f,
            engineFactory = { onInit, _ -> onInit(true, noopEngine) }
        )

        val stubClient = object : AiStreamingClient {
            override fun streamCompletion(request: AiRequest, apiKey: String, model: String): Flow<AiStreamEvent> =
                flowOf()

            override suspend fun complete(request: AiRequest, apiKey: String, model: String): Result<String> =
                Result.success("{}")
        }
        orchestrator = CoachSessionOrchestrator(
            database = database,
            securePrefs = securePrefs,
            aiClient = UnifiedAiCoachClient(securePrefs, stubClient, stubClient),
            ttsManager = ttsManager,
            captureCoordinator = coordinator,
            defaultDispatcher = testDispatcher,
            ioDispatcher = testDispatcher
        )
    }

    @After
    fun tearDown() {
        orchestrator.close()
        ttsManager.release()
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun floatingOverlayService_andScreenCaptureService_createAndDestroyWithoutLifecycleCrash() {
        // Specifically verifies SavedStateRegistryController.performAttach() runs before super.onCreate()
        val overlayController = Robolectric.buildService(FloatingOverlayService::class.java)
        val overlayService = overlayController.create().get()
        assertNotNull(overlayService.savedStateRegistry)
        assertNotNull(overlayService.viewModelStore)
        overlayController.destroy()

        // Verifies ScreenCaptureService handles STOP action and clean teardown safely
        val stopIntent = ScreenCaptureService.createStopIntent(context)
        val captureController = Robolectric.buildService(ScreenCaptureService::class.java, stopIntent)
        captureController.create().startCommand(0, 1).destroy()
    }

    @Test
    fun coachActionReceiver_handlesToggleCoachScoutAndStopSafely() {
        val shared = ScreenCaptureCoordinator.Shared
        shared.resetMatchSession()
        shared.setCoachingActive(true)
        shared.setManualScoutingActive(false)
        val receiver = CoachActionReceiver()

        try {
            receiver.onReceive(context, Intent(CoachActionReceiver.ACTION_TOGGLE_COACH))
            assertFalse(shared.isCoachingActive.value)

            // Enabling manual scouting while paused should also resume coaching automatically
            receiver.onReceive(context, Intent(CoachActionReceiver.ACTION_TOGGLE_SCOUT))
            assertTrue(shared.isCoachingActive.value)
            assertTrue(shared.isManualScoutingActive.value)

            // Toggling scout again turns scouting off while keeping coach active
            receiver.onReceive(context, Intent(CoachActionReceiver.ACTION_TOGGLE_SCOUT))
            assertTrue(shared.isCoachingActive.value)
            assertFalse(shared.isManualScoutingActive.value)

            // Stop action disables coaching and stops services cleanly without throwing
            receiver.onReceive(context, Intent(CoachActionReceiver.ACTION_STOP_COACH))
            assertFalse(shared.isCoachingActive.value)
        } finally {
            shared.resetMatchSession()
            shared.setCoachingActive(true)
        }
    }

    @Test
    fun screenCaptureService_buildForegroundNotification_includesLiveTelemetrySubtitleAndQuickActions() {
        val captureController = Robolectric.buildService(ScreenCaptureService::class.java)
        val service = captureController.create().get()
        try {
            val activeNotification = service.buildForegroundNotification(
                ScreenCaptureService.CaptureNotificationSnapshot(
                    isCoachingActive = true,
                    isScoutingActive = false,
                    stage = "3-2",
                    gold = 42,
                    contestedOpponents = 2,
                    subtitle = "Roll xuống 30 vàng tìm Ahri hai sao ngay."
                )
            )
            val activeTitle = activeNotification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
            val activeText = activeNotification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
            assertTrue(activeTitle.contains("3-2"))
            assertTrue(activeTitle.contains("42V"))
            assertTrue(activeTitle.contains("Tranh 2 nhà"))
            assertTrue(activeText.contains("Roll xuống 30 vàng tìm Ahri hai sao ngay."))
            assertNotNull(activeNotification.contentIntent)
            assertEquals(3, activeNotification.actions.size)
            assertEquals("Tạm dừng", activeNotification.actions[0].title.toString())
            assertEquals("Hỏi AI", activeNotification.actions[1].title.toString())
            assertEquals("Dừng", activeNotification.actions[2].title.toString())

            val pausedNotification = service.buildForegroundNotification(
                ScreenCaptureService.CaptureNotificationSnapshot(
                    isCoachingActive = false,
                    isScoutingActive = false
                )
            )
            val pausedTitle = pausedNotification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
            assertTrue(pausedTitle.contains("Tạm dừng"))
            assertEquals("Tiếp tục", pausedNotification.actions[0].title.toString())
        } finally {
            captureController.destroy()
        }
    }

    @Test
    fun mainViewModel_wiresSettingsTargetCompAndCascadingMatchDeleteCleanly() = runTest(testDispatcher) {
        val champion = ChampionEntity("TFT_Ahri", "Ahri", 4, listOf("Arcana"), "Orb", 20, 60, 10)
        val comp = MetaCompEntity(
            compId = "comp_ahri",
            patchVersion = "14.24",
            compName = "Ahri Arcana",
            tier = CompTier.S,
            coreChampions = listOf("TFT_Ahri"),
            bisItems = emptyMap(),
            rollLevel = 8,
            avgPlacement = 3.7
        )
        database.championDao().upsertAll(listOf(champion))
        database.metaCompDao().upsertAll(listOf(comp))

        val match = MatchHistoryEntity(
            matchId = "m_ui_1",
            timestamp = 1_735_000_000_000L,
            patchVersion = "14.24",
            userRank = RankTier.GOLD,
            finalPlacement = 6,
            compPlayed = "Ahri Arcana",
            isAnalyzed = true
        )
        database.matchHistoryDao().insertMatchWithSnapshots(
            match,
            listOf(RoundSnapshotEntity(0, "m_ui_1", "3-2", 40, 6, 60, emptyList(), emptyList(), emptyList()))
        )
        database.aiLessonDao().saveReflectionLessonsAndMarkAnalyzed(
            matchId = "m_ui_1",
            lessons = listOf(
                AiLessonEntity(
                    patchVersion = "14.24",
                    rankTier = RankTier.GOLD,
                    triggerContext = "stage_3_econ",
                    lessonRule = "Giữ 50 vàng ở vòng 3 không roll sớm.",
                    createdAt = 1_735_000_000_000L
                )
            )
        )

        val fakeDiscoverer = object : com.tftcoach.app.data.remote.client.AiModelDiscoverer {
            override suspend fun discoverAndVerifyModel(
                provider: AiProvider,
                apiKey: String,
                preferredModel: String?
            ): com.tftcoach.app.data.remote.client.ModelDiscoveryResult =
                com.tftcoach.app.data.remote.client.ModelDiscoveryResult.Success(
                    selectedModel = "gpt-4.1-mini",
                    latencyMs = 185L,
                    availableModels = listOf("gpt-4.1-mini", "gpt-4o-mini")
                )
        }

        val vm = MainViewModel(
            database = database,
            securePrefs = securePrefs,
            dataSyncManager = DataSyncManager(context, database, securePrefs, ioDispatcher = testDispatcher),
            ttsManager = ttsManager,
            captureCoordinator = coordinator,
            sessionOrchestrator = orchestrator,
            modelDiscoveryService = fakeDiscoverer,
            ioDispatcher = testDispatcher
        )
        advanceUntilIdle()

        // Settings updates: saving API Key automatically discovers & selects fastest working model!
        vm.selectProvider(AiProvider.OPENAI)
        vm.saveApiKey(AiProvider.OPENAI, "sk-ui-secret-test")
        vm.selectRankTier(RankTier.DIAMOND)
        advanceUntilIdle()

        assertEquals(AiProvider.OPENAI, vm.uiState.value.settings.provider)
        assertTrue(vm.uiState.value.settings.hasOpenAiKey)
        assertEquals("gpt-4.1-mini", vm.uiState.value.settings.openAiModel)
        assertTrue(vm.uiState.value.activeDiscoveredModels.contains("gpt-4.1-mini"))
        assertFalse(vm.uiState.value.activeDiscoveredModels.contains("whisper-1"))
        assertNotNull(vm.uiState.value.verifiedModelStatus)
        assertTrue(vm.uiState.value.settings.isHighEloCoachEnabled)

        // Manual scouting toggle from Dashboard/PiP updates coordinator & auto-resumes coaching
        vm.toggleCoachingActive()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isCoachingActive)
        vm.toggleManualScouting()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isCoachingActive)
        assertTrue(vm.uiState.value.isManualScoutingActive)
        vm.toggleManualScouting()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isManualScoutingActive)

        // Selecting target MetaComp updates both FastBrain and ScreenCaptureCoordinator tracked IDs
        vm.selectTargetComp(comp)
        advanceUntilIdle()
        assertEquals("comp_ahri", vm.uiState.value.sessionState.selectedTargetComp?.compId)
        assertEquals(setOf("TFT_Ahri"), coordinator.trackedChampionIds.value)

        // Deleting match cascades RoundSnapshots while preserving learned AiLesson
        assertEquals(1, vm.uiState.value.matchesWithSnapshots.size)
        assertEquals(1, vm.uiState.value.aiLessons.size)
        vm.deleteMatch("m_ui_1")
        advanceUntilIdle()

        assertEquals(0, database.matchHistoryDao().count())
        assertEquals(0, database.roundSnapshotDao().countAll())
        assertEquals(1, database.aiLessonDao().getAllLessons().size)
        assertFalse(vm.uiState.value.isSyncingMeta)
    }
}
