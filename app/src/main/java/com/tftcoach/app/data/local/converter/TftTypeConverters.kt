package com.tftcoach.app.data.local.converter

import androidx.room.TypeConverter
import com.tftcoach.app.data.local.model.BenchUnitSnapshot
import com.tftcoach.app.data.local.model.BoardUnitSnapshot
import com.tftcoach.app.data.local.model.CompTier
import com.tftcoach.app.data.local.model.RankTier
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Room TypeConverters backed by kotlinx.serialization (zero reflection overhead, R8 safe).
 * All decoders are defensive: malformed JSON degrades safely to empty collections or fallback enums.
 */
class TftTypeConverters {

    private val json: Json = SharedJson

    @TypeConverter
    fun fromStringList(value: List<String>?): String =
        json.encodeToString(value.orEmpty())

    @TypeConverter
    fun toStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<String>>(raw) }
            .getOrDefault(emptyList())
    }

    @TypeConverter
    fun fromStringListMap(value: Map<String, List<String>>?): String =
        json.encodeToString(value.orEmpty())

    @TypeConverter
    fun toStringListMap(raw: String?): Map<String, List<String>> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, List<String>>>(raw) }
            .getOrDefault(emptyMap())
    }

    @TypeConverter
    fun fromBoardUnitList(value: List<BoardUnitSnapshot>?): String =
        json.encodeToString(value.orEmpty())

    @TypeConverter
    fun toBoardUnitList(raw: String?): List<BoardUnitSnapshot> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<BoardUnitSnapshot>>(raw) }
            .getOrDefault(emptyList())
    }

    @TypeConverter
    fun fromBenchUnitList(value: List<BenchUnitSnapshot>?): String =
        json.encodeToString(value.orEmpty())

    @TypeConverter
    fun toBenchUnitList(raw: String?): List<BenchUnitSnapshot> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<BenchUnitSnapshot>>(raw) }
            .getOrDefault(emptyList())
    }

    @TypeConverter
    fun fromCompTier(tier: CompTier?): String =
        (tier ?: CompTier.B).name

    @TypeConverter
    fun toCompTier(raw: String?): CompTier =
        CompTier.fromString(raw)

    @TypeConverter
    fun fromRankTier(rank: RankTier?): String =
        (rank ?: RankTier.GOLD).name

    @TypeConverter
    fun toRankTier(raw: String?): RankTier =
        RankTier.fromString(raw)

    companion object {
        val SharedJson: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            isLenient = true
            coerceInputValues = true
            explicitNulls = false
        }
    }
}
