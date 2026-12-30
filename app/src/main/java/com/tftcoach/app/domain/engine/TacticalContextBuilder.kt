package com.tftcoach.app.domain.engine

import com.tftcoach.app.data.local.converter.TftTypeConverters
import com.tftcoach.app.data.local.entity.AiLessonEntity
import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.entity.ItemEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.data.local.model.BenchUnitSnapshot
import com.tftcoach.app.data.local.model.BoardUnitSnapshot
import com.tftcoach.app.data.local.model.RankTier
import com.tftcoach.app.data.remote.model.AiRequest
import com.tftcoach.app.data.security.MatchQueueMode
import com.tftcoach.app.data.security.PlaystyleGoal
import com.tftcoach.app.domain.vision.ContestedPoolSummary
import com.tftcoach.app.domain.vision.GameFrameObservation
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Compact tactical prompt package assembled for [DeepBrainEngine].
 */
data class TacticalContextBundle(
    val stage: String,
    val triggerContext: String,
    val selectedMetaComps: List<MetaCompEntity>,
    val appliedLessons: List<AiLessonEntity>,
    val tacticalPlan: TacticalPlanSnapshot? = null,
    val request: AiRequest
)

@Serializable
private data class GameStatePromptPayload(
    @SerialName("stage")
    val stage: String,
    @SerialName("phase")
    val phase: String,
    @SerialName("gold")
    val gold: Int? = null,
    @SerialName("level")
    val level: Int? = null,
    @SerialName("hp")
    val hp: Int? = null,
    @SerialName("prep_seconds")
    val prepSeconds: Int? = null,
    @SerialName("queue_mode")
    val queueMode: String = "NORMAL",
    @SerialName("playstyle")
    val playstyle: String = "SAFE_2_STAR",
    @SerialName("sim_action")
    val simAction: String? = null,
    @SerialName("sim_hold_3r_gold")
    val simHold3RoundsGold: Int? = null,
    @SerialName("roll_floor_gold")
    val rollFloorGold: Int? = null,
    @SerialName("top4_est_pct")
    val top4EstPercent: Int? = null,
    @SerialName("shop")
    val shop: List<String> = emptyList(),
    @SerialName("board")
    val board: List<String> = emptyList(),
    @SerialName("bench")
    val bench: List<String> = emptyList(),
    @SerialName("items")
    val items: List<String> = emptyList(),
    @SerialName("unslammed_components")
    val unslammedComponents: Int = 0
)

@Serializable
private data class ScoutDataPromptPayload(
    @SerialName("scouted_boards_count")
    val scoutedBoardsCount: Int,
    @SerialName("contested_opponents")
    val contestedOpponents: Int,
    @SerialName("contested_copies")
    val contestedCopies: Int,
    @SerialName("remaining_pool")
    val remainingPool: Map<String, Int> = emptyMap(),
    @SerialName("carry_hit_pct")
    val carryHitPercent: Double? = null,
    @SerialName("carry_exp_gold")
    val carryExpectedGold: Int? = null,
    @SerialName("can_chase_3star")
    val canChase3Star: Boolean? = null,
    @SerialName("suggested_pivot")
    val suggestedPivot: String? = null,
    @SerialName("opponents")
    val opponents: List<OpponentScoutPromptItem> = emptyList()
)

@Serializable
private data class OpponentScoutPromptItem(
    @SerialName("name")
    val name: String,
    @SerialName("traits")
    val traits: List<String> = emptyList(),
    @SerialName("units")
    val units: List<String> = emptyList()
)

@Serializable
private data class MetaContextPromptPayload(
    @SerialName("patch")
    val patch: String,
    @SerialName("target_comp")
    val targetComp: String? = null,
    @SerialName("ranked_open_comps")
    val rankedOpenComps: List<String> = emptyList(),
    @SerialName("meta_comps")
    val metaComps: List<MetaCompPromptItem> = emptyList(),
    @SerialName("champions")
    val champions: List<ChampionSkillPromptItem> = emptyList(),
    @SerialName("item_recipes")
    val itemRecipes: List<ItemRecipePromptItem> = emptyList()
)

@Serializable
private data class MetaCompPromptItem(
    @SerialName("name")
    val name: String,
    @SerialName("tier")
    val tier: String,
    @SerialName("roll_level")
    val rollLevel: Int,
    @SerialName("avg_placement")
    val avgPlacement: Double,
    @SerialName("core")
    val core: List<String> = emptyList(),
    @SerialName("bis")
    val bis: Map<String, List<String>> = emptyMap()
)

@Serializable
private data class ChampionSkillPromptItem(
    @SerialName("name")
    val name: String,
    @SerialName("cost")
    val cost: Int,
    @SerialName("pool_size")
    val poolSize: Int,
    @SerialName("mana")
    val mana: String,
    @SerialName("skill")
    val skill: String
)

@Serializable
private data class ItemRecipePromptItem(
    @SerialName("name")
    val name: String,
    @SerialName("recipe")
    val recipe: List<String>,
    @SerialName("stats")
    val stats: String
)

/**
 * Builds low-token, structured JSON tactical prompts rendered into
 * [PromptTemplates.COACH_SYSTEM_PROMPT] for [DeepBrainEngine] so Gemini / OpenAI
 * deliver the first spoken Vietnamese coaching command in under 1.5 seconds.
 */
class TacticalContextBuilder(
    private val json: Json = TftTypeConverters.SharedJson
) {

    /**
     * Derives a normalized `trigger_context` tag matching `ai_lessons` rows
     * (e.g. `"stage_3_contested"`, `"stage_4_rolldown"`, `"low_hp_stabilize"`).
     */
    fun deriveTriggerContext(
        observation: GameFrameObservation,
        contestedSummary: ContestedPoolSummary,
        isHighElo: Boolean
    ): String {
        val majorStage = parseMajorStage(observation.stage)
        val hp = observation.hp
        val gold = observation.gold ?: 0

        return when {
            contestedSummary.totalContestedOpponents >= 2 || contestedSummary.totalContestedCopies >= 4 ->
                "stage_${majorStage}_contested"
            hp != null && hp <= 35 ->
                "low_hp_stabilize"
            majorStage >= 4 && gold >= 30 ->
                "stage_${majorStage}_rolldown"
            isHighElo && observation.unslammedComponentCount >= 2 ->
                "stage_${majorStage}_item_slam"
            else ->
                "stage_${majorStage}_econ"
        }
    }

    /**
     * Selects up to [maxComps] most relevant MetaComps for the active state, always prioritizing
     * the user's chosen target composition and high-overlap S/A-tier lines.
     */
    fun selectRelevantMetaComps(
        allComps: List<MetaCompEntity>,
        targetCompId: String?,
        shopChampionIds: List<String>,
        contestedSummary: ContestedPoolSummary,
        maxComps: Int = 3
    ): List<MetaCompEntity> {
        if (allComps.isEmpty() || maxComps <= 0) return emptyList()

        val shopSet = shopChampionIds.toSet()
        val scoutedTraits = contestedSummary.scoutedBoards.values
            .flatMap { it.detectedTraits }
            .map { it.lowercase() }
            .toSet()

        return allComps.sortedWith(
            compareByDescending<MetaCompEntity> { it.compId == targetCompId }
                .thenByDescending { comp -> comp.coreChampions.count { it in shopSet } }
                .thenBy { comp ->
                    val nameLower = comp.compName.lowercase()
                    if (comp.compId != targetCompId && scoutedTraits.any { it.length >= 4 && nameLower.contains(it) }) 1 else 0
                }
                .thenBy { it.tier.sortOrder }
                .thenBy { it.avgPlacement }
        ).take(maxComps)
    }

    fun extractCategoryKeyword(triggerContext: String): String = when {
        triggerContext.contains("contested") -> "contested"
        triggerContext.contains("rolldown") -> "rolldown"
        triggerContext.contains("item_slam") -> "item_slam"
        triggerContext.contains("low_hp") || triggerContext.contains("stabilize") -> "stabilize"
        triggerContext.contains("econ") -> "econ"
        else -> ""
    }

    /**
     * Renders [PromptTemplates.COACH_SYSTEM_PROMPT] with compact JSON payloads for:
     * - `{{USER_RANK}}`
     * - `{{GAME_STATE_JSON}}`
     * - `{{SCOUT_DATA_JSON}}`
     * - `{{META_CONTEXT_JSON}}`
     * - `{{PAST_LESSONS}}`
     */
    fun buildTacticalContext(
        observation: GameFrameObservation,
        contestedSummary: ContestedPoolSummary,
        patchVersion: String,
        rankTier: RankTier,
        isHighElo: Boolean,
        targetComp: MetaCompEntity?,
        relevantMetaComps: List<MetaCompEntity>,
        relevantLessons: List<AiLessonEntity>,
        championsCatalog: List<ChampionEntity>,
        itemsCatalog: List<ItemEntity> = emptyList(),
        boardUnits: List<BoardUnitSnapshot> = emptyList(),
        benchUnits: List<BenchUnitSnapshot> = emptyList(),
        triggerReason: String,
        queueMode: MatchQueueMode = MatchQueueMode.NORMAL,
        playstyleGoal: PlaystyleGoal = PlaystyleGoal.SAFE_2_STAR,
        tacticalPlan: TacticalPlanSnapshot? = null
    ): TacticalContextBundle {
        val stage = observation.stage?.takeIf { it.isNotBlank() } ?: "unknown"
        val triggerContext = deriveTriggerContext(observation, contestedSummary, isHighElo)
        val champById = championsCatalog.associateBy { it.id }
        val itemNameById = itemsCatalog.associate { it.id to it.name }
        val boundedLessons = relevantLessons.take(MAX_APPLIED_LESSONS)

        // 1. {{USER_RANK}}
        val userRankText = "${rankTier.displayNameVi} (${rankTier.name}) | ${queueMode.shortLabel} | ${playstyleGoal.shortLabel}"

        // 2. {{GAME_STATE_JSON}}
        val itemBenchLabels = observation.itemBenchSlots
            .filter { it.isOccupied }
            .map { slot ->
                slot.matchedItemName?.takeIf { it.isNotBlank() }
                    ?: if (slot.isComponent) "Mảnh đồ chưa nhận diện" else "Trang bị hoàn chỉnh"
            }
        val gameStatePayload = GameStatePromptPayload(
            stage = stage,
            phase = observation.phase.name,
            gold = observation.gold,
            level = observation.level,
            hp = observation.hp,
            prepSeconds = observation.prepRemainingSeconds,
            queueMode = queueMode.name,
            playstyle = playstyleGoal.name,
            simAction = tacticalPlan?.recommendedAction?.name,
            simHold3RoundsGold = tacticalPlan?.simulation?.projectedGoldHold3Rounds,
            rollFloorGold = tacticalPlan?.simulation?.recommendedRollFloorGold,
            top4EstPercent = tacticalPlan?.estimatedTop4ChancePercent,
            shop = observation.recognizedShopChampionNames(),
            board = boardUnits.take(10).map { "${it.name} ${it.safeStarLevel}*" },
            bench = benchUnits.take(9).map { "${it.name} ${it.safeStarLevel}*" },
            items = itemBenchLabels,
            unslammedComponents = observation.unslammedComponentCount
        )
        val gameStateJson = json.encodeToString(gameStatePayload)

        // 3. {{SCOUT_DATA_JSON}}
        val remainingPoolByName = linkedMapOf<String, Int>()
        contestedSummary.remainingPoolByChampionId.entries.take(6).forEach { (champId, remaining) ->
            val displayName = champById[champId]?.name ?: champId
            remainingPoolByName[displayName] = remaining
        }
        val carryOdds = tacticalPlan?.primaryCarryOdds
        val pivotSuggestionText = tacticalPlan?.suggestedPivot?.let { pivot ->
            "${pivot.comp.compName} (Score ${pivot.totalScore}, ${pivot.contestedOpponents} tranh)"
        }
        val scoutPayload = ScoutDataPromptPayload(
            scoutedBoardsCount = contestedSummary.scoutedBoards.size,
            contestedOpponents = contestedSummary.totalContestedOpponents,
            contestedCopies = contestedSummary.totalContestedCopies,
            remainingPool = remainingPoolByName,
            carryHitPercent = carryOdds?.hitInBudgetChancePercent,
            carryExpectedGold = carryOdds?.expectedGoldPerCopy,
            canChase3Star = carryOdds?.canSafelyChase3Star,
            suggestedPivot = pivotSuggestionText,
            opponents = contestedSummary.scoutedBoards.values.take(4).map { opp ->
                OpponentScoutPromptItem(
                    name = opp.opponentName,
                    traits = opp.detectedTraits.take(3),
                    units = opp.detectedChampions.take(5).map { "${it.name} ${it.safeStarLevel}*" }
                )
            }
        )
        val scoutDataJson = json.encodeToString(scoutPayload)

        // 4. {{META_CONTEXT_JSON}} (Relevant Comps + Core Champion Skills/Pool + Related Item Recipes)
        val relevantCompsSlice = relevantMetaComps.take(3)
        val relevantChampIds = linkedSetOf<String>().apply {
            targetComp?.coreChampions?.forEach(::add)
            relevantCompsSlice.forEach { comp -> comp.coreChampions.take(4).forEach(::add) }
            observation.recognizedShopChampionIds().forEach(::add)
        }
        val championSkills = relevantChampIds
            .mapNotNull { champById[it] }
            .take(MAX_CHAMPION_SKILLS_IN_CONTEXT)
            .map { champ ->
                ChampionSkillPromptItem(
                    name = champ.name,
                    cost = champ.cost,
                    poolSize = champ.poolSize,
                    mana = "${champ.manaStart}/${champ.manaMax}",
                    skill = champ.skillDesc.take(MAX_SKILL_DESC_CHARS)
                )
            }

        val itemRecipes = selectRelevantItemRecipes(
            itemsCatalog = itemsCatalog,
            itemNameById = itemNameById,
            relevantComps = relevantCompsSlice,
            heldItemIds = observation.itemBenchSlots.mapNotNull { it.matchedItemId }.toSet()
        )

        val rankedOpenSummary = tacticalPlan?.rankedComps
            ?.take(3)
            ?.map { "${it.comp.compName} [${it.comp.tier.name}, score=${it.totalScore}, tranh=${it.contestedOpponents}]" }
            .orEmpty()

        val metaPayload = MetaContextPromptPayload(
            patch = patchVersion,
            targetComp = targetComp?.compName,
            rankedOpenComps = rankedOpenSummary,
            metaComps = relevantCompsSlice.map { comp ->
                MetaCompPromptItem(
                    name = comp.compName,
                    tier = comp.tier.name,
                    rollLevel = comp.rollLevel,
                    avgPlacement = comp.avgPlacement,
                    core = comp.coreChampions.take(5).map { champById[it]?.name ?: it },
                    bis = comp.bisItems.entries.take(2).associate { (carryId, items) ->
                        (champById[carryId]?.name ?: carryId) to items.take(3)
                    }
                )
            },
            champions = championSkills,
            itemRecipes = itemRecipes
        )
        val metaContextJson = json.encodeToString(metaPayload)

        // 5. {{PAST_LESSONS}}
        val pastLessonsText = if (boundedLessons.isEmpty()) {
            "Chưa có bài học nào."
        } else {
            boundedLessons.mapIndexed { idx, lesson ->
                "${idx + 1}. [${lesson.triggerContext}] ${lesson.lessonRule}"
            }.joinToString(" | ")
        }

        val renderedSystemPrompt = PromptTemplates.renderCoachSystemPrompt(
            userRank = userRankText,
            gameStateJson = gameStateJson,
            scoutDataJson = scoutDataJson,
            metaContextJson = metaContextJson,
            pastLessons = pastLessonsText
        )

        val simHint = tacticalPlan?.let { " | Gợi ý toán học: ${it.recommendedAction.badgeLabelVi}" }.orEmpty()
        val userPrompt = "Tình huống: $triggerReason (Stage $stage, trigger=$triggerContext$simHint). Đọc ngay lệnh chiến thuật ngắn gọn nhất theo đúng quy tắc đầu ra."

        val request = AiRequest(
            systemPrompt = renderedSystemPrompt,
            userPrompt = userPrompt,
            temperature = 0.2,
            maxOutputTokens = MAX_VOICE_OUTPUT_TOKENS,
            expectJson = false
        )

        return TacticalContextBundle(
            stage = stage,
            triggerContext = triggerContext,
            selectedMetaComps = relevantCompsSlice,
            appliedLessons = boundedLessons,
            tacticalPlan = tacticalPlan,
            request = request
        )
    }

    private fun selectRelevantItemRecipes(
        itemsCatalog: List<ItemEntity>,
        itemNameById: Map<String, String>,
        relevantComps: List<MetaCompEntity>,
        heldItemIds: Set<String>
    ): List<ItemRecipePromptItem> {
        if (itemsCatalog.isEmpty()) return emptyList()

        val bisNamesLower = relevantComps
            .flatMap { it.bisItems.values.flatten() }
            .map { it.trim().lowercase() }
            .toSet()

        return itemsCatalog
            .asSequence()
            .filter { !it.isComponent && it.recipe.isNotEmpty() }
            .sortedWith(
                compareByDescending<ItemEntity> { item ->
                    item.name.lowercase() in bisNamesLower || item.id.lowercase() in bisNamesLower
                }.thenByDescending { item ->
                    item.recipe.count { compId -> compId in heldItemIds }
                }
            )
            .take(MAX_ITEM_RECIPES_IN_CONTEXT)
            .map { item ->
                ItemRecipePromptItem(
                    name = item.name,
                    recipe = item.recipe.map { compId -> itemNameById[compId] ?: compId },
                    stats = item.statsDesc.take(80)
                )
            }
            .toList()
    }

    private fun parseMajorStage(stage: String?): Int {
        if (stage.isNullOrBlank()) return 3
        val major = stage.trim().substringBefore("-").toIntOrNull()
        return major?.coerceIn(1, 7) ?: 3
    }

    companion object {
        const val MAX_APPLIED_LESSONS: Int = 3
        private const val MAX_CHAMPION_SKILLS_IN_CONTEXT: Int = 6
        private const val MAX_SKILL_DESC_CHARS: Int = 110
        private const val MAX_ITEM_RECIPES_IN_CONTEXT: Int = 6
        private const val MAX_VOICE_OUTPUT_TOKENS: Int = 384
    }
}
