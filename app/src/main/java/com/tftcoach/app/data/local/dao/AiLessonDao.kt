package com.tftcoach.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.tftcoach.app.data.local.entity.AiLessonEntity
import com.tftcoach.app.data.local.model.RankTier
import kotlinx.coroutines.flow.Flow

@Dao
interface AiLessonDao {

    @Query("SELECT * FROM ai_lessons ORDER BY weight DESC, created_at DESC")
    fun observeAllLessons(): Flow<List<AiLessonEntity>>

    @Query("SELECT * FROM ai_lessons WHERE patch_version = :patchVersion ORDER BY weight DESC, created_at DESC")
    fun observeLessonsByPatch(patchVersion: String): Flow<List<AiLessonEntity>>

    @Query("SELECT * FROM ai_lessons ORDER BY weight DESC, created_at DESC")
    suspend fun getAllLessons(): List<AiLessonEntity>

    @Query("SELECT * FROM ai_lessons WHERE lesson_id = :lessonId LIMIT 1")
    suspend fun getLessonById(lessonId: Long): AiLessonEntity?

    /**
     * Selects up to [limit] (default 3 for DeepBrainEngine) most relevant lessons for the active
     * patch, prioritizing exact rank + trigger_context matches, then trigger_context matches,
     * then category-suffix matches (e.g. contested / rolldown / item_slam / econ), then rank
     * matches, ordered by proven weight DESC and recency.
     */
    @Query(
        """
        SELECT * FROM ai_lessons
        WHERE patch_version = :patchVersion
        ORDER BY
            CASE
                WHEN rank_tier = :rankTier AND trigger_context = :triggerContext THEN 4
                WHEN trigger_context = :triggerContext THEN 3
                WHEN :categoryKeyword != '' AND trigger_context LIKE '%' || :categoryKeyword || '%' THEN 2
                WHEN rank_tier = :rankTier THEN 1
                ELSE 0
            END DESC,
            weight DESC,
            created_at DESC
        LIMIT :limit
        """
    )
    suspend fun getTopRelevantLessons(
        patchVersion: String,
        rankTier: RankTier,
        triggerContext: String,
        limit: Int = 3,
        categoryKeyword: String = ""
    ): List<AiLessonEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(lesson: AiLessonEntity): Long

    @Query(
        """
        UPDATE ai_lessons
        SET weight = MIN(:maxWeight, weight + :boostDelta),
            created_at = :updatedAt
        WHERE patch_version = :patchVersion
          AND trigger_context = :triggerContext
          AND lesson_rule = :lessonRule
        """
    )
    suspend fun reinforceDuplicateLesson(
        patchVersion: String,
        triggerContext: String,
        lessonRule: String,
        boostDelta: Double,
        updatedAt: Long,
        maxWeight: Double = AiLessonEntity.MAX_WEIGHT
    ): Int

    @Query(
        """
        UPDATE ai_lessons
        SET weight = MIN(:maxWeight, weight + :boostDelta)
        WHERE lesson_id = :lessonId
        """
    )
    suspend fun reinforceLessonById(
        lessonId: Long,
        boostDelta: Double,
        maxWeight: Double = AiLessonEntity.MAX_WEIGHT
    ): Int

    @Transaction
    suspend fun reinforceLessonsByIds(
        lessonIds: Collection<Long>,
        boostDelta: Double = 0.25,
        maxWeight: Double = AiLessonEntity.MAX_WEIGHT
    ): Int {
        var updated = 0
        for (id in lessonIds.distinct()) {
            if (id > 0L) {
                updated += reinforceLessonById(id, boostDelta, maxWeight)
            }
        }
        return updated
    }

    @Query(
        """
        SELECT lesson_id FROM ai_lessons
        WHERE patch_version = :patchVersion
          AND trigger_context = :triggerContext
          AND lesson_rule = :lessonRule
        LIMIT 1
        """
    )
    suspend fun findExistingLessonId(
        patchVersion: String,
        triggerContext: String,
        lessonRule: String
    ): Long?

    @Query("UPDATE ai_lessons SET weight = :newWeight WHERE lesson_id = :lessonId")
    suspend fun updateWeight(lessonId: Long, newWeight: Double): Int

    @Query("DELETE FROM ai_lessons WHERE lesson_id = :lessonId")
    suspend fun deleteById(lessonId: Long): Int

    @Query("DELETE FROM ai_lessons WHERE weight < :minWeight")
    suspend fun pruneLowWeightLessons(minWeight: Double = 0.25): Int

    @Query("SELECT EXISTS(SELECT 1 FROM match_history WHERE match_id = :matchId)")
    suspend fun matchExistsInternal(matchId: String): Boolean

    @Query("UPDATE match_history SET is_analyzed = 1 WHERE match_id = :matchId")
    suspend fun markMatchAnalyzedInternal(matchId: String): Int

    /**
     * Inserts a new lesson or boosts weight of an identical existing rule in the same patch/context.
     */
    @Transaction
    suspend fun upsertLessonWithReinforcement(
        lesson: AiLessonEntity,
        reinforcementDelta: Double = 0.5
    ): Long {
        val sanitized = lesson.copy(
            patchVersion = lesson.patchVersion.trim(),
            triggerContext = lesson.triggerContext.trim(),
            lessonRule = lesson.lessonRule.trim()
        )
        sanitized.validateForWrite()

        val insertedId = insertOrIgnore(sanitized)
        if (insertedId != -1L) {
            return insertedId
        }

        reinforceDuplicateLesson(
            patchVersion = sanitized.patchVersion,
            triggerContext = sanitized.triggerContext,
            lessonRule = sanitized.lessonRule,
            boostDelta = reinforcementDelta,
            updatedAt = sanitized.createdAt
        )
        return findExistingLessonId(
            patchVersion = sanitized.patchVersion,
            triggerContext = sanitized.triggerContext,
            lessonRule = sanitized.lessonRule
        ) ?: -1L
    }

    /**
     * Atomically stores 1..N reflection lessons extracted from a losing match and marks that match
     * as analyzed so PostGameReflectionEngine never double-processes or leaves partial state.
     */
    @Transaction
    suspend fun saveReflectionLessonsAndMarkAnalyzed(
        matchId: String,
        lessons: List<AiLessonEntity>,
        reinforcementDelta: Double = 0.5
    ): List<Long> {
        require(matchId.isNotBlank()) { "matchId must not be blank" }
        if (!matchExistsInternal(matchId)) {
            throw IllegalStateException("Cannot save reflection lessons for missing match '$matchId'")
        }

        val savedIds = lessons.map { lesson ->
            upsertLessonWithReinforcement(
                lesson = lesson.copy(sourceMatchId = matchId),
                reinforcementDelta = reinforcementDelta
            )
        }
        markMatchAnalyzedInternal(matchId)
        return savedIds
    }
}
