package com.tftcoach.app.data.local.model

import kotlinx.serialization.Serializable

/**
 * Player rank tiers in Teamfight Tactics.
 * [isHighElo] controls stricter coaching rules (e.g., item-slam reminders with < 8s left).
 */
@Serializable
enum class RankTier(
    val displayNameVi: String,
    val isHighElo: Boolean
) {
    IRON("Sắt", false),
    BRONZE("Đồng", false),
    SILVER("Bạc", false),
    GOLD("Vàng", false),
    PLATINUM("Bạch Kim", false),
    EMERALD("Lục Bảo", false),
    DIAMOND("Kim Cương", true),
    MASTER("Cao Thủ", true),
    GRANDMASTER("Đại Cao Thủ", true),
    CHALLENGER("Thách Đấu", true);

    companion object {
        fun fromString(raw: String?): RankTier {
            if (raw.isNullOrBlank()) return GOLD
            val normalized = raw.trim()
            return entries.firstOrNull {
                it.name.equals(normalized, ignoreCase = true) ||
                    it.displayNameVi.equals(normalized, ignoreCase = true)
            } ?: GOLD
        }
    }
}
