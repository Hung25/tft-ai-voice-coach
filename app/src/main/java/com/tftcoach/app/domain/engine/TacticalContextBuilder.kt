package com.tftcoach.app.domain.engine

import com.tftcoach.app.data.local.entity.AiLessonEntity
import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.data.local.model.RankTier
import com.tftcoach.app.data.remote.model.AiRequest
import com.tftcoach.app.domain.vision.ContestedPoolSummary
import com.tftcoach.app.domain.vision.GameFrameObservation

/**
 * Compact tactical prompt package assembled for [DeepBrainEngine].
 */
data class TacticalContextBundle(
    val stage: String,
    val triggerContext: String,
    val selectedMetaComps: List<MetaCompEntity>,
    val appliedLessons: List<AiLessonEntity>,
    val request: AiRequest
)

/**
 * Builds low-token, high-signal tactical prompts for [DeepBrainEngine] so Gemini / OpenAI
 * deliver the first spoken Vietnamese coaching sentence in under 1.5 seconds.
 */
class TacticalContextBuilder {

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
                    // Mild penalty for comps heavily contested by scouted traits unless it's already target
                    val nameLower = comp.compName.lowercase()
                    if (comp.compId != targetCompId && scoutedTraits.any { it.length >= 4 && nameLower.contains(it) }) 1 else 0
                }
                .thenBy { it.tier.sortOrder }
                .thenBy { it.avgPlacement }
        ).take(maxComps)
    }

    /**
     * Builds the compact [AiRequest] combining current [GameFrameObservation], [ContestedPoolSummary],
     * top relevant [MetaCompEntity] rows, and up to 3 learned [AiLessonEntity] rules.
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
        triggerReason: String
    ): TacticalContextBundle {
        val stage = observation.stage?.takeIf { it.isNotBlank() } ?: "unknown"
        val triggerContext = deriveTriggerContext(observation, contestedSummary, isHighElo)
        val champNameById = championsCatalog.associate { it.id to it.name }
        val boundedLessons = relevantLessons.take(MAX_APPLIED_LESSONS)

        val systemPrompt = buildString {
            append("Bạn là HLV giọng nói Đấu Trường Chân Lý (TFT Mobile) mức rank ")
            append(rankTier.displayNameVi)
            append(" (Patch ")
            append(patchVersion)
            append("). ")
            append("Trả lời trực diện bằng tiếng Việt tự nhiên, tối đa 2-3 câu ngắn gọn, không markdown, không gạch đầu dòng, không giải thích dài dòng. ")
            append("Ưu tiên lệnh hành động ngay cho vòng chuẩn bị tiếp theo: giữ/lên cấp, roll hay eco, ghép mảnh đồ, xoay bài nếu bị tranh bể tướng.")
        }

        val userPrompt = buildString {
            appendLine("[NGỮ CẢNH: $triggerReason | trigger=$triggerContext | HighElo=$isHighElo]")
            append("Trạng thái hiện tại: Stage=$stage")
            observation.gold?.let { append(", Vàng=$it") }
            observation.level?.let { append(", Cấp=$it") }
            observation.hp?.let { append(", Máu=$it") }
            append(", Mảnh đồ chưa ghép=${observation.unslammedComponentCount}")
            appendLine()

            val shopNames = observation.recognizedShopChampionNames()
            if (shopNames.isNotEmpty()) {
                appendLine("Cửa hàng 5 ô: ${shopNames.joinToString(", ")}")
            }

            if (targetComp != null) {
                val coreNames = targetComp.coreChampions.map { champNameById[it] ?: it }
                appendLine(
                    "Đội hình mục tiêu: ${targetComp.compName} (Tier ${targetComp.tier.name}, Roll cấp ${targetComp.rollLevel}, Core: ${coreNames.joinToString(", ")})"
                )
            }

            // Scouted opponent boards & contested pool counts
            if (contestedSummary.scoutedBoards.isNotEmpty()) {
                appendLine(
                    "Soi bài lobby (${contestedSummary.scoutedBoards.size} nhà): Tranh bài=${contestedSummary.totalContestedOpponents} nhà, Tổng bản sao trùng=${contestedSummary.totalContestedCopies}"
                )
                if (contestedSummary.remainingPoolByChampionId.isNotEmpty()) {
                    val poolLine = contestedSummary.remainingPoolByChampionId.entries
                        .take(5)
                        .joinToString("; ") { (id, rem) ->
                            val name = champNameById[id] ?: id
                            val taken = contestedSummary.copiesByChampionId[id] ?: 0
                            "$name: đối thủ cầm $taken, còn ~$rem trong bể"
                        }
                    appendLine("Bể tướng: $poolLine")
                }
                contestedSummary.scoutedBoards.values.take(4).forEach { opp ->
                    val traitsStr = opp.detectedTraits.take(3).joinToString("/")
                    val champsStr = opp.detectedChampions.take(4).joinToString(", ") { "${it.name} ${it.safeStarLevel}*" }
                    appendLine("- ${opp.opponentName}: Tộc=[$traitsStr] Tướng=[$champsStr]")
                }
            } else {
                appendLine("Soi bài lobby: chưa có dữ liệu đối thủ.")
            }

            if (relevantMetaComps.isNotEmpty()) {
                appendLine("Meta liên quan:")
                relevantMetaComps.take(3).forEach { comp ->
                    val coreNames = comp.coreChampions.take(5).map { champNameById[it] ?: it }
                    val bisPreview = comp.bisItems.entries.take(2).joinToString("; ") { (carry, items) ->
                        "${champNameById[carry] ?: carry}: ${items.take(3).joinToString("+")}"
                    }
                    appendLine(
                        "- ${comp.compName} (${comp.tier.name}, avg ${comp.avgPlacement}, roll lv${comp.rollLevel}): ${coreNames.joinToString(", ")} | BiS: $bisPreview"
                    )
                }
            }

            if (boundedLessons.isNotEmpty()) {
                appendLine("Bài học tự rút kinh nghiệm bắt buộc tuân thủ:")
                boundedLessons.forEachIndexed { idx, lesson ->
                    appendLine("${idx + 1}. [${lesson.triggerContext}] ${lesson.lessonRule}")
                }
            }

            append("Hãy đọc ngay lệnh chiến thuật ngắn gọn nhất cho vòng chuẩn bị tiếp theo.")
        }

        val request = AiRequest(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            temperature = 0.30,
            maxOutputTokens = 180,
            expectJson = false
        )

        return TacticalContextBundle(
            stage = stage,
            triggerContext = triggerContext,
            selectedMetaComps = relevantMetaComps,
            appliedLessons = boundedLessons,
            request = request
        )
    }

    private fun parseMajorStage(stage: String?): Int {
        if (stage.isNullOrBlank()) return 3
        val major = stage.trim().substringBefore("-").toIntOrNull()
        return major?.coerceIn(1, 7) ?: 3
    }

    companion object {
        const val MAX_APPLIED_LESSONS: Int = 3
    }
}
