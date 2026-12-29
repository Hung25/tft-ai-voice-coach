package com.tftcoach.app.data.local.model

import kotlinx.serialization.Serializable

/**
 * Snapshot of a champion unit positioned on the active 4x7 TFT hex board.
 */
@Serializable
data class BoardUnitSnapshot(
    val championId: String,
    val name: String,
    val starLevel: Int = 1,
    val items: List<String> = emptyList(),
    val hexRow: Int = -1,
    val hexCol: Int = -1
) {
    val safeStarLevel: Int
        get() = starLevel.coerceIn(1, 4)
}

/**
 * Snapshot of a champion unit sitting on the 9-slot TFT bench.
 */
@Serializable
data class BenchUnitSnapshot(
    val championId: String,
    val name: String,
    val starLevel: Int = 1,
    val slotIndex: Int = -1
) {
    val safeStarLevel: Int
        get() = starLevel.coerceIn(1, 4)
}

/**
 * Utility to convert TFT stage strings (e.g. "2-1", "4-2", "5-5") into a sortable integer key.
 */
object StageOrder {
    fun parseSortKey(stage: String): Int {
        val parts = stage.trim().split("-")
        val major = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
        return major * 100 + minor
    }
}
