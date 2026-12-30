package com.tftcoach.app.domain.reflection

import com.tftcoach.app.data.local.AppDatabase
import com.tftcoach.app.data.local.converter.TftTypeConverters
import com.tftcoach.app.data.local.entity.AiLessonEntity
import com.tftcoach.app.data.local.entity.RoundSnapshotEntity
import com.tftcoach.app.data.local.model.MatchWithSnapshots
import com.tftcoach.app.data.remote.client.UnifiedAiCoachClient
import com.tftcoach.app.data.remote.model.AiRequest
import com.tftcoach.app.domain.vision.TftOcrParser
import com.tftcoach.app.service.SentenceStreamBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Expected strict JSON schema returned by Gemini / OpenAI during post-game loss analysis.
 */
@Serializable
data class ReflectionJsonResponse(
    @SerialName("loss_summary")
    val lossSummary: String = "",
    @SerialName("lessons")
    val lessons: List<ReflectionLessonDto> = emptyList()
)

@Serializable
data class ReflectionLessonDto(
    @SerialName("trigger_context")
    val triggerContext: String = "",
    @SerialName("lesson_rule")
    val lessonRule: String = "",
    @SerialName("mistake_category")
    val mistakeCategory: String = ""
)

/**
 * Outcome of running [PostGameReflectionEngine] on a losing match (Top 5-8).
 */
sealed interface ReflectionResult {
    data class Success(
        val matchId: String,
        val summary: String,
        val savedLessonIds: List<Long>,
        val savedLessons: List<AiLessonEntity>
    ) : ReflectionResult

    data class Skipped(
        val matchId: String,
        val reason: String
    ) : ReflectionResult

    data class Failure(
        val matchId: String,
        val message: String,
        val cause: Throwable? = null
    ) : ReflectionResult
}

/**
 * Module 5: Self-learning Post-Game Reflection Engine.
 *
 * When a player finishes Top 5-8 (either automatically at match end or manually entered in UI):
 * 1. Loads all chronological `round_snapshots` for `match_id` from Room DB (`Dispatchers.IO`).
 * 2. Sends the match timeline to Gemini/OpenAI requesting strict JSON with 1-2 concrete tactical lessons.
 * 3. Strictly validates & sanitizes the JSON payload (normalizing `trigger_context` and rule bounds).
 * 4. Persists lessons atomically via `aiLessonDao.saveReflectionLessonsAndMarkAnalyzed` (`@Transaction`)
 *    so they feed back into [com.tftcoach.app.domain.engine.DeepBrainEngine] on future matches.
 */
class PostGameReflectionEngine(
    private val database: AppDatabase,
    private val aiClient: UnifiedAiCoachClient,
    private val json: Json = TftTypeConverters.SharedJson,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {

    /**
     * Records the player's final placement (1..8):
     * - Top 1-4: Reinforces any [appliedLessonIds] that helped win this match (`+0.25` weight) so
     *   winning habits bubble up into future Ranked/Normal games.
     * - Top 5-8: Immediately runs quantitative mistake diagnostics + LLM self-learning reflection.
     */
    suspend fun recordPlacementAndReflect(
        matchId: String,
        finalPlacement: Int,
        compPlayed: String = "",
        appliedLessonIds: Set<Long> = emptySet()
    ): ReflectionResult = withContext(ioDispatcher) {
        if (matchId.isBlank() || finalPlacement !in 1..8) {
            return@withContext ReflectionResult.Failure(
                matchId = matchId,
                message = "Thứ hạng không hợp lệ (phải từ Top 1 đến Top 8)."
            )
        }
        try {
            database.matchHistoryDao().finalizeMatch(
                matchId = matchId,
                finalPlacement = finalPlacement,
                compPlayed = compPlayed
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return@withContext ReflectionResult.Failure(
                matchId = matchId,
                message = e.localizedMessage ?: "Không thể lưu kết quả trận đấu.",
                cause = e
            )
        }

        if (finalPlacement in 1..4) {
            val reinforcedCount = if (appliedLessonIds.isNotEmpty()) {
                runCatching {
                    database.aiLessonDao().reinforceLessonsByIds(
                        lessonIds = appliedLessonIds,
                        boostDelta = WIN_REINFORCEMENT_DELTA
                    )
                }.getOrDefault(0)
            } else {
                0
            }
            val winNote = if (reinforcedCount > 0) {
                "Chúc mừng Top $finalPlacement! Đã củng cố trọng số cho $reinforcedCount bài học giúp thắng trận."
            } else {
                "Chúc mừng Top $finalPlacement! Chỉ tự học bài mới từ các trận thua Top 5-8."
            }
            return@withContext ReflectionResult.Skipped(
                matchId = matchId,
                reason = winNote
            )
        }

        analyzeLosingMatch(matchId)
    }

    /**
     * Runs loss reflection on a specific stored match (`final_placement` in 5..8, `is_analyzed = 0`).
     */
    suspend fun analyzeLosingMatch(matchId: String): ReflectionResult = withContext(ioDispatcher) {
        val relation = database.matchHistoryDao().getMatchWithSnapshots(matchId)
            ?: return@withContext ReflectionResult.Failure(
                matchId = matchId,
                message = "Không tìm thấy trận đấu '$matchId' trong cơ sở dữ liệu."
            )

        val match = relation.match
        if (match.isAnalyzed) {
            return@withContext ReflectionResult.Skipped(
                matchId = matchId,
                reason = "Trận đấu này đã được phân tích trước đó."
            )
        }
        if (match.finalPlacement !in 5..8) {
            return@withContext ReflectionResult.Skipped(
                matchId = matchId,
                reason = "Chỉ phân tích các trận thua Top 5-8 (hiện tại: Top ${match.finalPlacement})."
            )
        }

        val orderedSnapshots = relation.orderedSnapshots()
        if (orderedSnapshots.isEmpty()) {
            return@withContext ReflectionResult.Skipped(
                matchId = matchId,
                reason = "Trận đấu chưa có dữ liệu round_snapshots để phân tích."
            )
        }

        val request = buildReflectionRequest(relation, orderedSnapshots)
        val completionResult = try {
            aiClient.completeStructured(request)
        } catch (ce: CancellationException) {
            throw ce
        }

        val rawResponse = completionResult.getOrElse { err ->
            return@withContext ReflectionResult.Failure(
                matchId = matchId,
                message = err.localizedMessage ?: "Gọi AI phân tích trận thua thất bại.",
                cause = err
            )
        }

        val parsed = parseAndValidateResponse(rawResponse)
            ?: return@withContext ReflectionResult.Failure(
                matchId = matchId,
                message = "Phản hồi JSON từ AI không hợp lệ hoặc không có bài học đạt chuẩn."
            )

        val now = clockMillis()
        val lessonEntities = parsed.lessons.map { dto ->
            AiLessonEntity(
                patchVersion = match.patchVersion,
                rankTier = match.userRank,
                triggerContext = dto.triggerContext,
                lessonRule = dto.lessonRule,
                createdAt = now,
                weight = INITIAL_LESSON_WEIGHT,
                sourceMatchId = match.matchId
            )
        }

        return@withContext try {
            val savedIds = database.aiLessonDao().saveReflectionLessonsAndMarkAnalyzed(
                matchId = match.matchId,
                lessons = lessonEntities
            )
            ReflectionResult.Success(
                matchId = match.matchId,
                summary = parsed.lossSummary,
                savedLessonIds = savedIds,
                savedLessons = lessonEntities
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            ReflectionResult.Failure(
                matchId = matchId,
                message = e.localizedMessage ?: "Không thể lưu bài học vào Room Database.",
                cause = e
            )
        }
    }

    /**
     * Batch-analyzes up to [maxMatches] unanalyzed Top 5-8 matches stored in Room DB.
     */
    suspend fun analyzePendingLosses(maxMatches: Int = 3): List<ReflectionResult> = withContext(ioDispatcher) {
        val pending = database.matchHistoryDao().getUnanalyzedLosses(limit = maxMatches.coerceIn(1, 10))
        pending.map { match -> analyzeLosingMatch(match.matchId) }
    }

    internal fun buildReflectionRequest(
        relation: MatchWithSnapshots,
        orderedSnapshots: List<RoundSnapshotEntity>
    ): AiRequest {
        val match = relation.match
        val diagnostics = diagnoseMatchMistakes(orderedSnapshots)
        val systemPrompt = buildString {
            append("Bạn là chuyên gia phân tích replay Đấu Trường Chân Lý (TFT Mobile) trình độ Thách Đấu. ")
            append("Nhiệm vụ: dựa trên chuỗi round_snapshots và chẩn đoán định lượng, chỉ ra nguyên nhân gốc rễ gây thua Top 5-8 ")
            append("(chết còn dư vàng chưa roll, giữ mảnh đồ quá lâu gây tụt máu, cố chấp không xoay bài khi bị tranh, vỡ kinh tế sớm, roll sai mốc cấp) ")
            append("và rút ra ĐÚNG 1 đến 2 quy tắc hành động CỤ THỂ, có ngưỡng số rõ ràng bằng tiếng Việt để tránh lặp lại ở các trận sau. ")
            append("BẮT BUỘC trả về duy nhất 1 đối tượng JSON hợp lệ đúng cấu trúc: ")
            append("""{"loss_summary":"tóm tắt 1 câu","lessons":[{"trigger_context":"snake_case_tag","lesson_rule":"quy tắc hành động cụ thể dưới 180 ký tự","mistake_category":"econ|items|contested|tempo"}]}""")
        }

        val userPrompt = buildString {
            appendLine("Thông tin trận đấu:")
            appendLine("- Patch: ${match.patchVersion}")
            appendLine("- Mức Rank: ${match.userRank.displayNameVi} (${match.userRank.name})")
            appendLine("- Kết quả: Top ${match.finalPlacement}")
            appendLine("- Đội hình đã chơi: ${match.compPlayed.ifBlank { "Chưa xác định" }}")
            appendLine("Diễn biến từng vòng đấu (round_snapshots):")
            orderedSnapshots.take(MAX_SNAPSHOTS_IN_PROMPT).forEach { snap ->
                val boardStr = snap.board.take(8).joinToString(",") { "${it.name}${it.safeStarLevel}*" }
                val itemsStr = snap.items.take(8).joinToString(",")
                appendLine(
                    "Stage ${snap.stage}: Gold=${snap.gold}, Lv=${snap.level}, HP=${snap.hp}, Contested=${snap.contestedCount}, Items=[$itemsStr], Board=[$boardStr]"
                )
            }
            if (diagnostics.isNotEmpty()) {
                appendLine("Chẩn đoán sai lầm định lượng (tự động phát hiện):")
                diagnostics.forEach { finding -> appendLine("* $finding") }
            }
            append("Trả về JSON phân tích nguyên nhân thua và 1-2 bài học quan trọng nhất.")
        }

        return AiRequest(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            temperature = 0.2,
            maxOutputTokens = 480,
            expectJson = true
        )
    }

    /**
     * Deterministic pre-LLM quantitative replay analyzer that detects concrete macro leaks
     * from chronological `round_snapshots` so post-game AI lessons are grounded in exact numbers.
     */
    internal fun diagnoseMatchMistakes(orderedSnapshots: List<RoundSnapshotEntity>): List<String> {
        if (orderedSnapshots.isEmpty()) return emptyList()
        val findings = mutableListOf<String>()

        // 1. Died with unspent gold (missed stabilization roll-down)
        val lastSnap = orderedSnapshots.last()
        if (lastSnap.hp <= 28 && lastSnap.gold >= 24) {
            findings.add(
                "Chết/nguy kịch ở Stage ${lastSnap.stage} (HP=${lastSnap.hp}) nhưng vẫn ôm ${lastSnap.gold} vàng chưa xả roll ổn định."
            )
        }

        // 2. Stubbornly stayed in heavily contested line
        val contestedStages = orderedSnapshots.filter { it.contestedCount >= 3 }
        if (contestedStages.size >= 2 || orderedSnapshots.any { it.contestedCount >= 5 }) {
            val peak = orderedSnapshots.maxBy { it.contestedCount }
            findings.add(
                "Bị tranh bài nặng qua ${contestedStages.size} vòng (đỉnh ${peak.contestedCount} bản sao bị tranh ở Stage ${peak.stage}) nhưng không xoay bài sớm."
            )
        }

        // 3. Steepest HP bleed window & item hoarding check
        var maxDrop = 0
        var maxDropStage = ""
        var itemsDuringBleed = 0
        for (i in 1 until orderedSnapshots.size) {
            val prev = orderedSnapshots[i - 1]
            val curr = orderedSnapshots[i]
            val drop = prev.hp - curr.hp
            if (drop > maxDrop) {
                maxDrop = drop
                maxDropStage = "${prev.stage}->${curr.stage}"
                itemsDuringBleed = maxOf(prev.items.size, curr.items.size)
            }
        }
        if (maxDrop >= 22) {
            val itemNote = if (itemsDuringBleed >= 3) " trong khi vẫn giữ $itemsDuringBleed mảnh đồ chưa ghép" else ""
            findings.add("Tụt máu nhanh nhất -$maxDrop HP ở đoạn $maxDropStage$itemNote.")
        }

        // 4. Broken early economy before Stage 3-5 while HP was still safe
        val brokenEconSnap = orderedSnapshots.firstOrNull { snap ->
            val major = snap.stage.substringBefore("-").toIntOrNull() ?: 0
            major == 3 && snap.gold < 20 && snap.hp >= 60
        }
        if (brokenEconSnap != null) {
            findings.add(
                "Vỡ kinh tế sớm ở Stage ${brokenEconSnap.stage} (chỉ còn ${brokenEconSnap.gold}g dù máu còn ${brokenEconSnap.hp}), mất lợi tức lên cấp 8."
            )
        }

        return findings
    }

    /**
     * Strictly parses and validates the LLM JSON response:
     * - Strips accidental Markdown code fences (` ```json ... ``` `)
     * - Validates 1..2 non-empty, well-formed lessons with normalized `snake_case` trigger contexts
     */
    internal fun parseAndValidateResponse(rawText: String): ReflectionJsonResponse? {
        val jsonPayload = extractJsonObject(rawText) ?: return null
        val decoded = runCatching {
            json.decodeFromString<ReflectionJsonResponse>(jsonPayload)
        }.getOrNull() ?: return null

        val validatedLessons = decoded.lessons
            .mapNotNull { dto -> sanitizeLessonDto(dto) }
            .distinctBy { "${it.triggerContext}|${it.lessonRule.lowercase()}" }
            .take(MAX_LESSONS_PER_MATCH)

        if (validatedLessons.isEmpty()) return null

        val cleanSummary = SentenceStreamBuffer.sanitizeForSpeech(decoded.lossSummary)
            .ifBlank { "Đã rút ra ${validatedLessons.size} bài học từ trận thua." }
            .take(260)

        return ReflectionJsonResponse(
            lossSummary = cleanSummary,
            lessons = validatedLessons
        )
    }

    private fun sanitizeLessonDto(dto: ReflectionLessonDto): ReflectionLessonDto? {
        val cleanRule = SentenceStreamBuffer.sanitizeForSpeech(dto.lessonRule).trim()
        if (cleanRule.length < MIN_LESSON_RULE_LENGTH) return null
        val boundedRule = cleanRule.take(MAX_LESSON_RULE_LENGTH)

        val normalizedTrigger = normalizeTriggerContext(dto.triggerContext)
        val normalizedCategory = normalizeTriggerContext(dto.mistakeCategory).ifBlank { "general" }

        return ReflectionLessonDto(
            triggerContext = normalizedTrigger,
            lessonRule = boundedRule,
            mistakeCategory = normalizedCategory
        )
    }

    private fun normalizeTriggerContext(raw: String): String {
        val ascii = TftOcrParser.stripDiacritics(raw).lowercase().trim()
        val snake = NON_SNAKE_CHAR_REGEX.replace(ascii, "_")
            .replace(MULTI_UNDERSCORE_REGEX, "_")
            .trim('_')
            .take(MAX_TRIGGER_CONTEXT_LENGTH)
        return snake.ifBlank { DEFAULT_TRIGGER_CONTEXT }
    }

    private fun extractJsonObject(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val unfenced = MARKDOWN_FENCE_REGEX.replace(trimmed, "").trim()
        val start = unfenced.indexOf('{')
        val end = unfenced.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return unfenced.substring(start, end + 1)
    }

    companion object {
        const val MAX_LESSONS_PER_MATCH: Int = 2
        private const val INITIAL_LESSON_WEIGHT: Double = 1.0
        private const val WIN_REINFORCEMENT_DELTA: Double = 0.25
        private const val MIN_LESSON_RULE_LENGTH: Int = 10
        private const val MAX_LESSON_RULE_LENGTH: Int = 220
        private const val MAX_TRIGGER_CONTEXT_LENGTH: Int = 48
        private const val MAX_SNAPSHOTS_IN_PROMPT: Int = 24
        private const val DEFAULT_TRIGGER_CONTEXT: String = "general_macro"

        private val MARKDOWN_FENCE_REGEX = Regex("""```(?:json)?|```""", RegexOption.IGNORE_CASE)
        private val NON_SNAKE_CHAR_REGEX = Regex("""[^a-z0-9_]+""")
        private val MULTI_UNDERSCORE_REGEX = Regex("""_+""")
    }
}
