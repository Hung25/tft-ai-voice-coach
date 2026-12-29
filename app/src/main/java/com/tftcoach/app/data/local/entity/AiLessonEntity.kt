package com.tftcoach.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.tftcoach.app.data.local.model.RankTier

/**
 * Table 6: Self-learned tactical rules distilled by PostGameReflectionEngine from Top 5-8 losses.
 * Optional [sourceMatchId] links back to [MatchHistoryEntity] with ON DELETE SET NULL so deleting
 * old match logs preserves learned lessons without ever creating orphan foreign keys.
 */
@Entity(
    tableName = "ai_lessons",
    foreignKeys = [
        ForeignKey(
            entity = MatchHistoryEntity::class,
            parentColumns = ["match_id"],
            childColumns = ["source_match_id"],
            onDelete = ForeignKey.SET_NULL,
            onUpdate = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["patch_version", "rank_tier", "trigger_context", "weight"]),
        Index(value = ["source_match_id"]),
        Index(value = ["patch_version", "trigger_context", "lesson_rule"], unique = true)
    ]
)
data class AiLessonEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "lesson_id")
    val lessonId: Long = 0L,

    @ColumnInfo(name = "patch_version")
    val patchVersion: String,

    @ColumnInfo(name = "rank_tier")
    val rankTier: RankTier,

    @ColumnInfo(name = "trigger_context")
    val triggerContext: String,

    @ColumnInfo(name = "lesson_rule")
    val lessonRule: String,

    @ColumnInfo(name = "created_at")
    val createdAt: Long,

    @ColumnInfo(name = "weight")
    val weight: Double = 1.0,

    @ColumnInfo(name = "source_match_id")
    val sourceMatchId: String? = null
) {
    fun validateForWrite() {
        require(patchVersion.isNotBlank()) { "AiLesson patch_version must not be blank" }
        require(triggerContext.isNotBlank()) { "AiLesson trigger_context must not be blank" }
        require(lessonRule.isNotBlank()) { "AiLesson lesson_rule must not be blank" }
        require(createdAt > 0L) { "AiLesson created_at must be positive" }
        require(weight in MIN_WEIGHT..MAX_WEIGHT) {
            "AiLesson weight must be in $MIN_WEIGHT..$MAX_WEIGHT, got $weight"
        }
    }

    companion object {
        const val MIN_WEIGHT: Double = 0.1
        const val MAX_WEIGHT: Double = 10.0
    }
}
