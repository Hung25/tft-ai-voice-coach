package com.tftcoach.app.data.remote.sync

import com.tftcoach.app.data.local.entity.ChampionEntity
import java.io.InputStream
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream

@Serializable
internal data class CommunityDragonRootDto(
    @SerialName("sets")
    val sets: Map<String, CommunityDragonSetDto>? = null,
    @SerialName("items")
    val items: List<CommunityDragonItemDto>? = null
)

@Serializable
internal data class CommunityDragonSetDto(
    @SerialName("name")
    val name: String? = null,
    @SerialName("champions")
    val champions: List<CommunityDragonChampionDto>? = null,
    @SerialName("traits")
    val traits: List<CommunityDragonTraitDto>? = null
)

@Serializable
internal data class CommunityDragonChampionDto(
    @SerialName("apiName")
    val apiName: String? = null,
    @SerialName("characterName")
    val characterName: String? = null,
    @SerialName("name")
    val name: String? = null,
    @SerialName("cost")
    val cost: Int? = null,
    @SerialName("role")
    val role: String? = null,
    @SerialName("traits")
    val traits: List<String>? = null,
    @SerialName("ability")
    val ability: CommunityDragonAbilityDto? = null,
    @SerialName("stats")
    val stats: CommunityDragonStatsDto? = null
)

@Serializable
internal data class CommunityDragonAbilityDto(
    @SerialName("name")
    val name: String? = null,
    @SerialName("desc")
    val desc: String? = null
)

@Serializable
internal data class CommunityDragonStatsDto(
    @SerialName("initialMana")
    val initialMana: Double? = null,
    @SerialName("mana")
    val mana: Double? = null
)

@Serializable
internal data class CommunityDragonTraitDto(
    @SerialName("apiName")
    val apiName: String? = null,
    @SerialName("name")
    val name: String? = null
)

@Serializable
internal data class CommunityDragonItemDto(
    @SerialName("apiName")
    val apiName: String? = null,
    @SerialName("name")
    val name: String? = null,
    @SerialName("desc")
    val desc: String? = null,
    @SerialName("composition")
    val composition: List<String>? = null,
    @SerialName("tags")
    val tags: List<String>? = null,
    @SerialName("isAugment")
    val isAugment: Boolean? = null
)

/**
 * Streaming, null-safe parser converting Riot's official CommunityDragon TFT Vietnamese JSON
 * (`https://raw.communitydragon.org/latest/cdragon/tft/vi_vn.json`) into our compact
 * [TftPatchPayload] without bundling any images or crashing on Riot's nullable fields.
 */
object CommunityDragonTftParser {

    private val LenientJson: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun parseStream(
        inputStream: InputStream,
        json: Json = LenientJson
    ): TftPatchPayload {
        val effectiveJson = if (json.configuration.coerceInputValues) json else LenientJson
        val root = effectiveJson.decodeFromStream<CommunityDragonRootDto>(inputStream)
        return convertToPatchPayload(root)
    }

    fun parseString(
        rawJson: String,
        json: Json = LenientJson
    ): TftPatchPayload {
        val effectiveJson = if (json.configuration.coerceInputValues) json else LenientJson
        val root = effectiveJson.decodeFromString<CommunityDragonRootDto>(rawJson)
        return convertToPatchPayload(root)
    }

    internal fun convertToPatchPayload(root: CommunityDragonRootDto): TftPatchPayload {
        val setsMap = root.sets.orEmpty()
        // Select the highest-numbered active TFT Set (e.g., Set 19) that contains playable champions
        val latestSetEntry = setsMap.entries
            .mapNotNull { (key, setDto) ->
                val setNum = key.toIntOrNull() ?: return@mapNotNull null
                val validCount = setDto.champions.orEmpty().count { isPlayableChampion(it) }
                if (validCount >= 10) setNum to setDto else null
            }
            .maxByOrNull { it.first }
            ?: throw IllegalArgumentException("Không tìm thấy dữ liệu mùa TFT hợp lệ trong CommunityDragon JSON.")

        val setNumber = latestSetEntry.first
        val setDto = latestSetEntry.second
        val patchVersion = "Set $setNumber"

        // 1. Extract playable champions for the active set
        val playableRawChamps = setDto.champions.orEmpty()
            .filter { isPlayableChampion(it) }
            .distinctBy { resolveChampionId(it) }

        val championDtos = playableRawChamps.map { champ ->
            val id = resolveChampionId(champ)
            val safeCost = (champ.cost ?: 1).coerceIn(1, 6)
            val cleanAbility = buildString {
                val abilityName = champ.ability?.name?.trim().orEmpty()
                val abilityDesc = sanitizeRiotMarkup(champ.ability?.desc.orEmpty())
                if (abilityName.isNotEmpty()) {
                    append(abilityName)
                    if (abilityDesc.isNotEmpty()) append(": ")
                }
                append(abilityDesc)
            }.take(240)

            ChampionDto(
                id = id,
                name = champ.name.orEmpty().trim(),
                cost = safeCost,
                traits = champ.traits.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                skillDesc = cleanAbility,
                manaStart = (champ.stats?.initialMana ?: 0.0).toInt().coerceAtLeast(0),
                manaMax = (champ.stats?.mana ?: 0.0).toInt().coerceAtLeast(0),
                poolSize = ChampionEntity.defaultPoolSizeForCost(safeCost)
            )
        }

        // 2. Extract base item components + craftable completed items (exclude augments & tutorial dupes)
        val itemDtos = extractStandardItems(root.items.orEmpty())

        // 3. Build vertical trait Meta Comps from active set champions + real items
        val metaCompDtos = synthesizeMetaComps(
            setNumber = setNumber,
            rawChamps = playableRawChamps,
            items = itemDtos
        )

        return TftPatchPayload(
            patchVersion = patchVersion,
            champions = championDtos,
            items = itemDtos,
            metaComps = metaCompDtos
        )
    }

    private fun resolveChampionId(champ: CommunityDragonChampionDto): String =
        champ.apiName?.trim()?.takeIf { it.isNotEmpty() }
            ?: champ.characterName?.trim().orEmpty()

    private fun isPlayableChampion(champ: CommunityDragonChampionDto): Boolean {
        val id = resolveChampionId(champ)
        val cost = champ.cost ?: 0
        return id.isNotEmpty() &&
            !champ.name.isNullOrBlank() &&
            cost in 1..6 &&
            !champ.traits.isNullOrEmpty()
    }

    private fun extractStandardItems(rawItems: List<CommunityDragonItemDto>): List<ItemDto> {
        val hasModernPrefix = rawItems.any { it.apiName.orEmpty().startsWith("DA_Component_") }

        val components = LinkedHashMap<String, ItemDto>()
        val craftables = LinkedHashMap<String, ItemDto>()

        for (item in rawItems) {
            if (item.isAugment == true) continue
            val apiName = item.apiName?.trim().orEmpty()
            val name = item.name?.trim().orEmpty()
            if (apiName.isEmpty() || name.isEmpty()) continue
            if (apiName.contains("Tutorial", ignoreCase = true)) continue

            val tags = item.tags.orEmpty()
            val composition = item.composition.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }

            val isComponentTag = tags.any {
                it.equals("component", ignoreCase = true) ||
                    it.equals("Item.Equippable.Item.Component", ignoreCase = true) ||
                    it.equals("Item.Equippable.Component", ignoreCase = true)
            } || apiName.startsWith("DA_Component_")

            val isCraftableTag = composition.size == 2 && (
                tags.any { it.contains("Craftable", ignoreCase = true) } ||
                    apiName.startsWith("TFT_Item_") ||
                    apiName.startsWith("DA_")
                )

            if (isComponentTag && composition.isEmpty()) {
                val matchesActiveSeries = if (hasModernPrefix) {
                    apiName.startsWith("DA_Component_")
                } else {
                    apiName.startsWith("TFT_Item_")
                }
                if (matchesActiveSeries && !components.containsKey(apiName)) {
                    components[apiName] = ItemDto(
                        id = apiName,
                        name = name,
                        recipe = emptyList(),
                        statsDesc = sanitizeRiotMarkup(item.desc.orEmpty()).take(160),
                        isComponent = true
                    )
                }
            } else if (isCraftableTag) {
                val matchesActiveSeries = if (hasModernPrefix) {
                    apiName.startsWith("DA_") && composition.all { it.startsWith("DA_Component_") }
                } else {
                    apiName.startsWith("TFT_Item_")
                }
                if (matchesActiveSeries && !craftables.containsKey(apiName)) {
                    craftables[apiName] = ItemDto(
                        id = apiName,
                        name = name,
                        recipe = composition,
                        statsDesc = sanitizeRiotMarkup(item.desc.orEmpty()).take(180),
                        isComponent = false
                    )
                }
            }
        }

        if (components.isEmpty() || craftables.isEmpty()) {
            for (item in rawItems) {
                if (item.isAugment == true) continue
                val apiName = item.apiName?.trim().orEmpty()
                val name = item.name?.trim().orEmpty()
                if (apiName.isEmpty() || name.isEmpty()) continue
                val tags = item.tags.orEmpty()
                val composition = item.composition.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
                if (composition.isEmpty() && tags.any { it.contains("component", ignoreCase = true) }) {
                    components.putIfAbsent(
                        apiName,
                        ItemDto(apiName, name, emptyList(), sanitizeRiotMarkup(item.desc.orEmpty()).take(160), true)
                    )
                } else if (composition.size == 2 && craftables.size < 80) {
                    craftables.putIfAbsent(
                        apiName,
                        ItemDto(apiName, name, composition, sanitizeRiotMarkup(item.desc.orEmpty()).take(180), false)
                    )
                }
            }
        }

        return (components.values + craftables.values).distinctBy { it.id }
    }

    private fun synthesizeMetaComps(
        setNumber: Int,
        rawChamps: List<CommunityDragonChampionDto>,
        items: List<ItemDto>
    ): List<MetaCompDto> {
        val champsByTrait = linkedMapOf<String, MutableList<CommunityDragonChampionDto>>()
        for (champ in rawChamps) {
            for (trait in champ.traits.orEmpty()) {
                val cleanTrait = trait.trim()
                if (cleanTrait.isNotEmpty()) {
                    champsByTrait.getOrPut(cleanTrait) { mutableListOf() }.add(champ)
                }
            }
        }

        val itemByHint = { keyword: String, fallback: String ->
            items.firstOrNull { !it.isComponent && it.id.contains(keyword, ignoreCase = true) }?.name
                ?: fallback
        }
        val shojin = itemByHint("Shojin", "Ngọn Giáo Shojin")
        val rabadon = itemByHint("Rabadon", "Mũ Phù Thủy Rabadon")
        val jg = itemByHint("JeweledGauntlet", "Găng Bảo Thạch")
        val ie = itemByHint("InfinityEdge", "Vô Cực Kiếm")
        val guinsoo = itemByHint("Guinsoo", "Cuồng Đao Guinsoo")
        val lw = itemByHint("LastWhisper", "Cung Xanh")
        val bt = itemByHint("Bloodthirster", "Huyết Kiếm")
        val titans = itemByHint("Titans", "Quyền Năng Khổng Lồ")
        val warmog = itemByHint("Warmog", "Giáp Máu Warmog")
        val gargoyle = itemByHint("Gargoyle", "Thú Tượng Thạch Giáp")
        val redemption = itemByHint("Redemption", "Dây Chuyền Chuộc Tội")

        val rankedTraits = champsByTrait.entries
            .filter { it.value.size >= 4 }
            .sortedWith(
                compareByDescending<Map.Entry<String, MutableList<CommunityDragonChampionDto>>> { entry ->
                    entry.value.count { (it.cost ?: 0) >= 4 }
                }.thenByDescending { it.value.size }
            )
            .take(12)

        return rankedTraits.mapIndexed { idx, (traitName, traitChamps) ->
            val sortedUnits = traitChamps.sortedWith(
                compareByDescending<CommunityDragonChampionDto> { it.cost ?: 0 }
                    .thenBy { it.name.orEmpty() }
            )
            val mainCarry = sortedUnits.first()
            val carryCost = mainCarry.cost ?: 4
            val carryId = resolveChampionId(mainCarry)
            val carryName = mainCarry.name.orEmpty().trim()
            val coreIds = sortedUnits.take(6).map { resolveChampionId(it) }
            val rollLevel = when {
                carryCost >= 5 -> 9
                carryCost == 4 -> 8
                carryCost == 3 -> 7
                else -> 6
            }
            val tier = when {
                idx < 4 -> "S"
                idx < 8 -> "A"
                else -> "B"
            }
            val avgPlacement = (3.75 + idx * 0.09).coerceIn(3.5, 4.9)

            val bisList = when {
                mainCarry.role?.contains("Tank", ignoreCase = true) == true ->
                    listOf(warmog, gargoyle, redemption)
                mainCarry.role?.contains("Fighter", ignoreCase = true) == true ->
                    listOf(bt, titans, ie)
                mainCarry.role?.contains("AD", ignoreCase = true) == true ->
                    listOf(ie, guinsoo, lw)
                else ->
                    listOf(shojin, jg, rabadon)
            }

            val compSlug = traitName.lowercase().replace(NON_ALNUM_REGEX, "_").trim('_').ifBlank { "comp_$idx" }
            MetaCompDto(
                compId = "set${setNumber}_$compSlug",
                compName = "$traitName $carryName",
                tier = tier,
                coreChampions = coreIds,
                bisItems = mapOf(carryId to bisList),
                rollLevel = rollLevel,
                avgPlacement = avgPlacement
            )
        }
    }

    internal fun sanitizeRiotMarkup(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace("<br>", " ", ignoreCase = true)
            .replace(HTML_TAG_REGEX, "")
            .replace(RIOT_ICON_TOKEN_REGEX, "")
            .replace(RIOT_TEMPLATE_VAR_REGEX, "")
            .replace("&nbsp;", " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    private val RIOT_ICON_TOKEN_REGEX = Regex("""%i:[^%]+%""")
    private val RIOT_TEMPLATE_VAR_REGEX = Regex("""@[^@]+@|\{[^}]+\}""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")
}
