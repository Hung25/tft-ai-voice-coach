package com.tftcoach.app.data.remote

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tftcoach.app.data.local.AppDatabase
import com.tftcoach.app.data.local.model.RankTier
import com.tftcoach.app.data.remote.client.GeminiSseClient
import com.tftcoach.app.data.remote.client.NetworkClientFactory
import com.tftcoach.app.data.remote.client.OpenAiSseClient
import com.tftcoach.app.data.remote.client.UnifiedAiCoachClient
import com.tftcoach.app.data.remote.model.AiRequest
import com.tftcoach.app.data.remote.model.AiStreamEvent
import com.tftcoach.app.data.remote.sync.DataSyncManager
import com.tftcoach.app.data.remote.sync.SyncResult
import com.tftcoach.app.data.remote.sync.TftMetaApiService
import com.tftcoach.app.data.security.AiProvider
import com.tftcoach.app.data.security.SecurePreferencesManager
import java.io.File
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SseClientsAndSyncTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer
    private lateinit var database: AppDatabase
    private lateinit var securePrefs: SecurePreferencesManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        server = MockWebServer()
        server.start()
        database = AppDatabase.createInMemoryForTesting(context)
        val backingPrefs = context.getSharedPreferences("test_secure_prefs", Context.MODE_PRIVATE)
        backingPrefs.edit().clear().commit()
        securePrefs = SecurePreferencesManager(backingPrefs)
    }

    @After
    fun tearDown() {
        database.close()
        server.shutdown()
        File(context.cacheDir, DataSyncManager.CACHE_FILE_NAME).delete()
    }

    @Test
    fun geminiSseClient_streamsChunksWithHeaderAuthAndCompletes() = runTest {
        val sseBody = buildString {
            append("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Len cap 8 ngay. \"}]}}]}\n\n")
            append("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Roll tim Ahri 2 sao!\"}]}}]}\n\n")
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )

        val client = GeminiSseClient(baseUrl = server.url("/").toString())
        val events = client.streamCompletion(
            request = AiRequest(
                systemPrompt = "Ban la HLV TFT.",
                userPrompt = "Stage 4-2, 52 vang."
            ),
            apiKey = "test-gemini-secret-key",
            model = "gemini-2.5-flash"
        ).toList()

        val recorded = server.takeRequest()
        assertEquals("test-gemini-secret-key", recorded.getHeader("x-goog-api-key"))
        assertFalse(
            "API key must never appear in request URL",
            recorded.path.orEmpty().contains("test-gemini-secret-key")
        )
        assertTrue(recorded.path.orEmpty().contains("gemini-2.5-flash:streamGenerateContent?alt=sse"))

        val chunks = events.filterIsInstance<AiStreamEvent.TextChunk>().map { it.text }
        val completed = events.filterIsInstance<AiStreamEvent.Completed>().single()
        assertEquals(listOf("Len cap 8 ngay. ", "Roll tim Ahri 2 sao!"), chunks)
        assertEquals("Len cap 8 ngay. Roll tim Ahri 2 sao!", completed.fullText)
    }

    @Test
    fun openAiSseClient_streamsDeltasAndStopsAtDoneSentinel() = runTest {
        val sseBody = buildString {
            append("data: {\"choices\":[{\"delta\":{\"content\":\"Giu 50 vang. \"}}]}\n\n")
            append("data: {\"choices\":[{\"delta\":{\"content\":\"Ghep Blue Buff cho carry!\"}}]}\n\n")
            append("data: [DONE]\n\n")
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )

        val client = OpenAiSseClient(baseUrl = server.url("/").toString())
        val events = client.streamCompletion(
            request = AiRequest(
                systemPrompt = "Ban la HLV TFT.",
                userPrompt = "Stage 3-2, 48 vang."
            ),
            apiKey = "sk-test-openai-key",
            model = "gpt-4o-mini"
        ).toList()

        val recorded = server.takeRequest()
        assertEquals("Bearer sk-test-openai-key", recorded.getHeader("Authorization"))
        assertEquals("/v1/chat/completions", recorded.path)

        val chunks = events.filterIsInstance<AiStreamEvent.TextChunk>().map { it.text }
        val completed = events.filterIsInstance<AiStreamEvent.Completed>().single()
        assertEquals(listOf("Giu 50 vang. ", "Ghep Blue Buff cho carry!"), chunks)
        assertEquals("Giu 50 vang. Ghep Blue Buff cho carry!", completed.fullText)
    }

    @Test
    fun unifiedClient_routesBySelectedProviderAndGuardsMissingKey() = runTest {
        val geminiClient = GeminiSseClient(baseUrl = server.url("/").toString())
        val openAiClient = OpenAiSseClient(baseUrl = server.url("/").toString())
        val unified = UnifiedAiCoachClient(securePrefs, geminiClient, openAiClient)

        // Missing key must fail fast without network call
        val missingKeyEvents = unified.streamAdvice(AiRequest("sys", "user")).toList()
        assertEquals(1, missingKeyEvents.size)
        assertTrue(missingKeyEvents.first() is AiStreamEvent.Error)
        assertEquals(0, server.requestCount)

        // Configure OpenAI key & switch provider
        securePrefs.setProvider(AiProvider.OPENAI)
        securePrefs.setApiKey(AiProvider.OPENAI, "sk-live-test")
        securePrefs.setRankTier(RankTier.DIAMOND)
        assertTrue(securePrefs.currentSettings.hasActiveProviderKey)
        assertTrue(securePrefs.currentSettings.isHighEloCoachEnabled)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"choices":[{"message":{"role":"assistant","content":"{\"lessons\":[]}"}}]}""")
        )
        val completion = unified.completeStructured(
            AiRequest(systemPrompt = "Return JSON", userPrompt = "Analyze", expectJson = true)
        )
        assertTrue(completion.isSuccess)
        assertEquals("""{"lessons":[]}""", completion.getOrThrow())
    }

    @Test
    fun dataSyncManager_syncsRoomAtomicallyCachesJsonAndFallsBackOffline() = runTest {
        val patchJson = """
            {
              "patch_version": "14.24",
              "champions": [
                {
                  "id": "TFT_Jinx",
                  "name": "Jinx",
                  "cost": 5,
                  "traits": ["Rebel", "Ambusher"],
                  "skill_desc": "Cycles between weapons and fires Super Mega Death Rocket.",
                  "mana_start": 0,
                  "mana_max": 60
                }
              ],
              "items": [
                {
                  "id": "TFT_Item_BFSword",
                  "name": "Kiem B.F.",
                  "recipe": [],
                  "stats_desc": "+10% AD",
                  "is_component": true
                }
              ],
              "meta_comps": [
                {
                  "comp_id": "rebel_jinx_9",
                  "comp_name": "Rebel Fast 9",
                  "tier": "S",
                  "core_champions": ["TFT_Jinx", "TFT_Illaoi"],
                  "bis_items": { "TFT_Jinx": ["Spear of Shojin", "Infinity Edge"] },
                  "roll_level": 9,
                  "avg_placement": 3.55
                }
              ]
            }
        """.trimIndent()

        server.enqueue(MockResponse().setResponseCode(200).setBody(patchJson))

        val apiService = NetworkClientFactory.createRetrofit(
            baseUrl = server.url("/").toString()
        ).create(TftMetaApiService::class.java)

        val syncManager = DataSyncManager(
            context = context,
            database = database,
            securePrefs = securePrefs,
            apiService = apiService,
            clockMillis = { 1_735_000_000_000L },
            allowCleartextForTesting = true
        )

        val url = server.url("/tft_patch_data.json").toString()
        val firstResult = syncManager.syncMetaData(customUrl = url)
        assertTrue("Expected SyncResult.Success but got $firstResult", firstResult is SyncResult.Success)
        val success = firstResult as SyncResult.Success
        assertEquals("14.24", success.patchVersion)
        assertEquals(1, success.championsCount)
        assertEquals(1, success.itemsCount)
        assertEquals(1, success.compsCount)
        assertTrue(syncManager.hasLocalCache())
        assertEquals("14.24", securePrefs.currentSettings.activePatchVersion)
        assertEquals(9, database.championDao().getById("TFT_Jinx")?.poolSize)

        // Simulate server outage -> DataSyncManager must gracefully hydrate from cached JSON
        server.enqueue(MockResponse().setResponseCode(503))
        val offlineResult = syncManager.syncMetaData(customUrl = url)
        assertTrue(offlineResult is SyncResult.LoadedFromCache)
        assertEquals("14.24", (offlineResult as SyncResult.LoadedFromCache).patchVersion)
    }

    @Test
    fun dataSyncManager_parsesCommunityDragonFormatAndMigratesLegacyPlaceholderUrl() = runTest {
        // Legacy broken placeholder URL stored on older installs must auto-migrate to CommunityDragon
        securePrefs.setMetaDataUrl(com.tftcoach.app.data.security.CoachSettings.LEGACY_PLACEHOLDER_META_DATA_URL)
        assertEquals(
            com.tftcoach.app.data.security.CoachSettings.DEFAULT_META_DATA_URL,
            securePrefs.currentSettings.metaDataUrl
        )

        val champsJson = (1..12).joinToString(",") { idx ->
            val cost = ((idx - 1) % 5) + 1
            val trait = if (idx <= 6) "Pháp Sư" else "Vệ Sĩ"
            val role = if (idx <= 6) "APCarry" else "APTank"
            """
            {
              "apiName": "DA_19_Champ$idx",
              "name": "Champ$idx",
              "cost": $cost,
              "role": "$role",
              "traits": ["$trait"],
              "ability": { "name": "Kỹ năng $idx", "desc": "Gây <magicDamage>@Dmg@</magicDamage> sát thương phép." },
              "stats": { "initialMana": 20.0, "mana": 60.0 }
            }
            """.trimIndent()
        }

        val cdragonJson = """
            {
              "sets": {
                "19": {
                  "name": "Mùa 19",
                  "champions": [
                    $champsJson,
                    {
                      "apiName": "DA_19_NullDummy",
                      "name": null,
                      "cost": 1,
                      "traits": [],
                      "ability": { "name": null, "desc": null },
                      "stats": { "initialMana": null, "mana": null }
                    }
                  ],
                  "traits": [{"apiName": "Set19_Mage", "name": "Pháp Sư"}]
                }
              },
              "items": [
                {
                  "apiName": "DA_NullDescItem",
                  "name": null,
                  "desc": null,
                  "composition": [],
                  "tags": [],
                  "isAugment": false
                },
                {
                  "apiName": "DA_Component_TearOfTheGoddess",
                  "name": "Nước Mắt Nữ Thần",
                  "desc": null,
                  "composition": [],
                  "tags": ["Item.Equippable.Item.Component"],
                  "isAugment": false
                },
                {
                  "apiName": "DA_Component_BFSword",
                  "name": "Kiếm B.F.",
                  "desc": "+10% SMCK",
                  "composition": [],
                  "tags": ["Item.Equippable.Item.Component"],
                  "isAugment": false
                },
                {
                  "apiName": "DA_SpearOfShojin",
                  "name": "Ngọn Giáo Shojin",
                  "desc": "Đòn đánh hồi thêm năng lượng.",
                  "composition": ["DA_Component_TearOfTheGoddess", "DA_Component_BFSword"],
                  "tags": ["Item.Equippable.Item.Craftable"],
                  "isAugment": false
                }
              ]
            }
        """.trimIndent()

        server.enqueue(MockResponse().setResponseCode(200).setBody(cdragonJson))
        val apiService = NetworkClientFactory.createRetrofit(
            baseUrl = server.url("/").toString()
        ).create(TftMetaApiService::class.java)

        val syncManager = DataSyncManager(
            context = context,
            database = database,
            securePrefs = securePrefs,
            apiService = apiService,
            clockMillis = { 1_735_500_000_000L },
            allowCleartextForTesting = true
        )

        val result = syncManager.syncMetaData(customUrl = server.url("/cdragon/tft/vi_vn.json").toString())
        assertTrue("Expected SyncResult.Success, got $result", result is SyncResult.Success)
        val success = result as SyncResult.Success
        assertEquals("Set 19", success.patchVersion)
        assertEquals(12, success.championsCount)
        assertEquals(3, success.itemsCount)
        assertEquals(2, success.compsCount)
        assertEquals("Ngọn Giáo Shojin", database.itemDao().getById("DA_SpearOfShojin")?.name)
        assertEquals(
            listOf("DA_Component_TearOfTheGoddess", "DA_Component_BFSword"),
            database.itemDao().getById("DA_SpearOfShojin")?.recipe
        )
    }

    @Test
    fun modelDiscovery_listsGeminiModelsSkipsQuota429AndSelectsFirstWorkingModel() = runTest {
        val baseUrl = server.url("/").toString()
        val listModelsJson = """
            {
              "models": [
                {
                  "name": "models/gemini-embedding-001",
                  "supportedGenerationMethods": ["embedContent"]
                },
                {
                  "name": "models/gemini-helium",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-3.5-flash-lite",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-nano-banana-3",
                  "supportedGenerationMethods": ["generateContent"]
                }
              ]
            }
        """.trimIndent()
        val quota429Json = """
            { "error": { "code": 429, "message": "Quota exceeded for gemini-helium", "status": "RESOURCE_EXHAUSTED" } }
        """.trimIndent()
        // Include a thought=true part to also verify GeminiSseClient strips internal reasoning text
        val okProbeJson = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      { "text": "Internal reasoning that must NOT be spoken.", "thought": true },
                      { "text": "OK" }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        server.enqueue(MockResponse().setResponseCode(200).setBody(listModelsJson))
        server.enqueue(MockResponse().setResponseCode(429).setBody(quota429Json))
        server.enqueue(MockResponse().setResponseCode(200).setBody(okProbeJson))

        val geminiClient = GeminiSseClient(baseUrl = baseUrl)
        val discovery = com.tftcoach.app.data.remote.client.AiModelDiscoveryService(
            geminiClient = geminiClient,
            geminiBaseUrl = baseUrl
        )

        val result = discovery.discoverAndVerifyModel(
            provider = AiProvider.GEMINI,
            apiKey = "AIza-test-key"
        )
        assertTrue("Expected Success, got $result", result is com.tftcoach.app.data.remote.client.ModelDiscoveryResult.Success)
        val success = result as com.tftcoach.app.data.remote.client.ModelDiscoveryResult.Success
        // Skipped quota-429 gemini-helium and automatically verified gemini-3.5-flash-lite
        assertEquals("gemini-3.5-flash-lite", success.selectedModel)
        assertTrue(success.availableModels.contains("gemini-3.5-flash-lite"))
        assertFalse(success.availableModels.contains("gemini-embedding-001"))
        assertFalse(success.availableModels.contains("gemini-nano-banana-3"))
        assertEquals(1, success.skippedErrors.size)

        // Verify GeminiSseClient.complete strips thought=true parts cleanly
        server.enqueue(MockResponse().setResponseCode(200).setBody(okProbeJson))
        val cleanText = geminiClient.complete(
            request = AiRequest("", "OK"),
            apiKey = "AIza-test-key",
            model = "models/gemini-3.5-flash-lite"
        ).getOrThrow()
        assertEquals("OK", cleanText)
    }

    @Test
    fun modelDiscovery_failsFastOnInvalidApiKey401() = runTest {
        val baseUrl = server.url("/").toString()
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Invalid key"}}"""))

        val discovery = com.tftcoach.app.data.remote.client.AiModelDiscoveryService(
            openAiClient = OpenAiSseClient(baseUrl = baseUrl),
            openAiBaseUrl = baseUrl
        )
        val result = discovery.discoverAndVerifyModel(
            provider = AiProvider.OPENAI,
            apiKey = "sk-bad-key"
        )
        assertTrue("Expected AuthError, got $result", result is com.tftcoach.app.data.remote.client.ModelDiscoveryResult.AuthError)
    }
}
