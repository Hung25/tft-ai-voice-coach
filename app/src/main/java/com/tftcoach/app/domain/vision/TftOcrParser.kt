package com.tftcoach.app.domain.vision

import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.model.BoardUnitSnapshot
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/**
 * Fuzzy-matched champion result from shop or opponent board OCR text.
 */
data class ChampionMatchResult(
    val champion: ChampionEntity,
    val confidence: Float
)

/**
 * Parsed opponent board traits and unit copies extracted during Semi-Auto Scouting.
 */
data class OpponentBoardParseResult(
    val detectedTraits: List<String>,
    val detectedChampions: List<BoardUnitSnapshot>,
    val contestedCopiesByChampion: Map<String, Int>
)

/**
 * Deterministic, pure-Kotlin OCR text parser and fuzzy catalog matcher for TFT Mobile HUD text.
 *
 * Resilient against common mobile OCR noise:
 * - Numeric confusions (`O`->`0`, `I`/`l`/`|`->`1`, `S`->`5`, `B`->`8`)
 * - Vietnamese diacritics, apostrophes (`K'Sante`, `Kai'Sa`, `Cho'Gath`), and cost badges (`4 Ahri`)
 * - 1-character jitter in opponent tactician names during Semi-Auto Scouting
 */
class TftOcrParser {

    /**
     * Parses a TFT stage string such as `"2-1"`, `"3 - 2"`, `"Stage 4_5"`, `"2-l"` -> `"2-1"`.
     * Validates major stage in `1..8` and minor round in `1..7`.
     */
    fun parseStage(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = STAGE_PREFIX_REGEX.replace(raw, " ")
            .replace('—', '-')
            .replace('–', '-')
            .replace('_', '-')
            .replace(':', '-')
            .trim()

        val match = STAGE_PATTERN.find(cleaned) ?: return null
        val major = normalizeOcrDigitChar(match.groupValues[1].firstOrNull()) ?: return null
        val minor = normalizeOcrDigitChar(match.groupValues[2].firstOrNull()) ?: return null
        if (major !in 1..8 || minor !in 1..7) return null
        return "$major-$minor"
    }

    /**
     * Returns true for standard TFT Carousel rounds (`2-4`, `3-4`, `4-4`, `5-4`, `6-4`).
     */
    fun isCarouselStage(stage: String?): Boolean {
        if (stage.isNullOrBlank()) return false
        val parts = stage.split("-")
        val major = parts.getOrNull(0)?.toIntOrNull() ?: return false
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: return false
        return major in 2..6 && minor == 4
    }

    /**
     * Returns true for standard TFT Augment selection rounds (`2-1`, `3-2`, `4-2`).
     */
    fun isAugmentStage(stage: String?): Boolean =
        stage == "2-1" || stage == "3-2" || stage == "4-2"

    /**
     * Extracts gold amount (`0..999`) from the gold counter ROI, ignoring stage (`3-2`) or XP (`12/36`).
     */
    fun parseGold(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val stripped = XP_FRACTION_REGEX.replace(raw, " ")
            .let { STAGE_HYPHEN_REGEX.replace(it, " ") }

        val tokens = WHITESPACE_REGEX.split(stripped.trim()).filter { it.isNotEmpty() }
        for (token in tokens) {
            val numeric = normalizeOcrDigits(token)
            val parsed = numeric.toIntOrNull()
            if (parsed != null && parsed in 0..999) {
                return parsed
            }
        }
        return null
    }

    /**
     * Extracts player HP (`0..150`) from formats like `"84"`, `"84 HP"`, `"84/100"`.
     */
    fun parseHp(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val fraction = HP_FRACTION_REGEX.find(raw)
        if (fraction != null) {
            val current = normalizeOcrDigits(fraction.groupValues[1]).toIntOrNull()
            if (current != null && current in 0..150) return current
        }

        val cleaned = raw.replace("HP", "", ignoreCase = true).trim()
        val tokens = WHITESPACE_REGEX.split(cleaned).filter { it.isNotEmpty() }
        for (token in tokens) {
            val numeric = normalizeOcrDigits(token)
            val parsed = numeric.toIntOrNull()
            if (parsed != null && parsed in 0..150) {
                return parsed
            }
        }
        return null
    }

    /**
     * Extracts tactician Level (`1..11`) from `"Lv. 7"`, `"Lvl 8"`, `"Cấp 7"`, or standalone token,
     * explicitly ignoring XP progress fractions such as `"12/36"`.
     */
    fun parseLevel(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val noDiacritics = stripDiacritics(raw)
        val labeled = LEVEL_LABELED_REGEX.find(noDiacritics)
        if (labeled != null) {
            val parsed = normalizeOcrDigits(labeled.groupValues[1]).toIntOrNull()
            if (parsed != null && parsed in 1..11) return parsed
        }

        val withoutXp = XP_FRACTION_REGEX.replace(noDiacritics, " ")
        val tokens = WHITESPACE_REGEX.split(withoutXp.trim()).filter { it.isNotEmpty() }
        for (token in tokens) {
            val parsed = normalizeOcrDigits(token).toIntOrNull()
            if (parsed != null && parsed in 1..11) {
                return parsed
            }
        }
        return null
    }

    /**
     * Parses round countdown timer seconds (`0..60`) from `"25"`, `"07"`, `"0:07"`, `"7s"`.
     */
    fun parseTimerSeconds(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()

        val mmSs = TIMER_MMSS_REGEX.find(cleaned)
        if (mmSs != null) {
            val mins = normalizeOcrDigits(mmSs.groupValues[1]).toIntOrNull() ?: 0
            val secs = normalizeOcrDigits(mmSs.groupValues[2]).toIntOrNull() ?: return null
            val total = mins * 60 + secs
            return total.takeIf { it in 0..60 }
        }

        val withoutStage = STAGE_HYPHEN_REGEX.replace(cleaned, " ")
        val tokens = WHITESPACE_REGEX.split(withoutStage.trim()).filter { it.isNotEmpty() }
        for (token in tokens) {
            val trimmedToken = token.trimEnd('s', 'S', 'g', 'G')
            val parsed = normalizeOcrDigits(trimmedToken).toIntOrNull()
            if (parsed != null && parsed in 0..60) {
                return parsed
            }
        }
        return null
    }

    /**
     * Cleans an OCR-read tactician/player name banner for Semi-Auto Scouting.
     */
    fun normalizePlayerName(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val firstMeaningfulLine = raw.lines()
            .map { line ->
                PLAYER_NAME_NOISE_REGEX.replace(line, " ")
                    .replace(WHITESPACE_REGEX, " ")
                    .trim()
            }
            .firstOrNull { candidate ->
                candidate.count { it.isLetterOrDigit() } >= 2
            } ?: return null

        return firstMeaningfulLine.take(32)
    }

    /**
     * Canonical comparison key for player names (lowercased, diacritic-free alphanumeric).
     */
    fun playerNameKey(raw: String?): String {
        val normalized = normalizePlayerName(raw) ?: return ""
        return canonicalAlphaNum(normalized)
    }

    /**
     * Tolerates 1-character OCR jitter on the same player name (e.g. `"KennenPro"` vs `"KennenPr0"`)
     * so Semi-Auto Scouting never fires duplicate captures while staying on one opponent's board.
     */
    fun areLikelySamePlayerName(nameA: String?, nameB: String?): Boolean {
        val keyA = playerNameKey(nameA)
        val keyB = playerNameKey(nameB)
        if (keyA.isEmpty() || keyB.isEmpty()) return false
        if (keyA == keyB) return true
        val distance = levenshteinDistance(keyA, keyB)
        val maxLen = max(keyA.length, keyB.length)
        if (maxLen >= 5 && distance <= 1) return true
        val similarity = 1f - (distance.toFloat() / maxLen)
        return similarity >= PLAYER_NAME_SAME_THRESHOLD
    }

    /**
     * Pre-computed immutable lookup index built once when the Room DB catalog loads, eliminating
     * repeated Unicode Normalizer / regex / canonicalization work on every shop and board frame.
     */
    class ChampionCatalogIndex(
        val champions: List<ChampionEntity>
    ) {
        internal data class IndexedChampion(
            val canonicalKey: String,
            val entity: ChampionEntity
        )

        internal data class IndexedTrait(
            val canonicalKey: String,
            val displayName: String
        )

        internal val exactByCanonical: Map<String, ChampionEntity>
        internal val indexedChampions: List<IndexedChampion>
        internal val indexedTraits: List<IndexedTrait>

        init {
            val exact = HashMap<String, ChampionEntity>(champions.size * 2)
            val entries = ArrayList<IndexedChampion>(champions.size)
            val seenTraits = LinkedHashMap<String, String>()

            for (champ in champions) {
                val key = canonicalAlphaNum(champ.name)
                if (key.isNotEmpty()) {
                    exact[key] = champ
                    entries.add(IndexedChampion(key, champ))
                }
                for (rawTrait in champ.traits) {
                    val clean = rawTrait.trim()
                    if (clean.isNotEmpty()) {
                        val tKey = canonicalAlphaNum(clean)
                        if (tKey.isNotEmpty() && !seenTraits.containsKey(tKey)) {
                            seenTraits[tKey] = clean
                        }
                    }
                }
            }
            exactByCanonical = exact
            indexedChampions = entries
            indexedTraits = seenTraits.map { (k, v) -> IndexedTrait(k, v) }
        }

        val isEmpty: Boolean get() = indexedChampions.isEmpty()

        companion object {
            val EMPTY = ChampionCatalogIndex(emptyList())
        }
    }

    /**
     * Matches noisy OCR text from a TFT shop card name ROI against the Room DB [catalog].
     */
    fun matchChampionFromShopOcr(
        rawText: String?,
        catalog: List<ChampionEntity>
    ): ChampionMatchResult? {
        if (rawText.isNullOrBlank() || catalog.isEmpty()) return null
        return matchChampionFromShopOcr(rawText, ChampionCatalogIndex(catalog))
    }

    /**
     * Ultra-fast O(1) exact + length-pruned fuzzy matcher using a pre-built [ChampionCatalogIndex].
     */
    fun matchChampionFromShopOcr(
        rawText: String?,
        index: ChampionCatalogIndex
    ): ChampionMatchResult? {
        if (rawText.isNullOrBlank() || index.isEmpty) return null

        // Prepare candidate lines (strip leading/trailing cost digits like "4 Ahri" or "Ahri 4")
        val candidates = ArrayList<String>(4)
        for (line in rawText.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val rawKey = canonicalAlphaNum(trimmed)
            if (rawKey.length >= 2 && rawKey !in candidates) {
                candidates.add(rawKey)
            }
            val strippedCost = SHOP_COST_STRIP_REGEX.replace(trimmed, " ").trim()
            if (strippedCost != trimmed) {
                val strippedKey = canonicalAlphaNum(strippedCost)
                if (strippedKey.length >= 2 && strippedKey !in candidates) {
                    candidates.add(strippedKey)
                }
            }
        }
        if (candidates.isEmpty()) return null

        // O(1) fast path: exact HashMap lookup hits > 85% of clean shop OCR frames immediately
        for (candidate in candidates) {
            index.exactByCanonical[candidate]?.let { exactChamp ->
                return ChampionMatchResult(champion = exactChamp, confidence = 1.0f)
            }
        }

        var bestChampion: ChampionEntity? = null
        var bestChampLen = 0
        var bestScore = 0f

        for (entry in index.indexedChampions) {
            val champKey = entry.canonicalKey
            val champLen = champKey.length
            for (candidate in candidates) {
                val maxLen = max(candidate.length, champLen)
                // Upper-bound length prune: impossible to beat current bestScore or min threshold
                val lenDiff = kotlin.math.abs(candidate.length - champLen)
                val optimisticScore = 1f - (lenDiff.toFloat() / maxLen)
                if (optimisticScore < STANDARD_NAME_MATCH_THRESHOLD &&
                    !(champLen >= 4 && candidate.length <= champLen + 3 && candidate.contains(champKey))
                ) {
                    continue
                }

                val score = computeChampionSimilarity(candidate, champKey)
                if (score > bestScore) {
                    bestScore = score
                    bestChampion = entry.entity
                    bestChampLen = champLen
                }
            }
        }

        val resolved = bestChampion ?: return null
        val requiredThreshold = if (bestChampLen <= 4) SHORT_NAME_MATCH_THRESHOLD else STANDARD_NAME_MATCH_THRESHOLD
        return if (bestScore >= requiredThreshold) {
            ChampionMatchResult(champion = resolved, confidence = bestScore.coerceIn(0f, 1f))
        } else {
            null
        }
    }

    /**
     * Parses opponent active traits (from left sidebar OCR) and spotted champions (from board OCR +
     * optional 4x7 hex star-level hints) to compute [contestedCopiesByChampion] accurately.
     */
    fun parseOpponentBoard(
        traitSidebarText: String?,
        boardText: String?,
        catalog: List<ChampionEntity>,
        starHints: List<DetectedHexUnitHint> = emptyList()
    ): OpponentBoardParseResult = parseOpponentBoard(
        traitSidebarText = traitSidebarText,
        boardText = boardText,
        index = ChampionCatalogIndex(catalog),
        starHints = starHints
    )

    fun parseOpponentBoard(
        traitSidebarText: String?,
        boardText: String?,
        index: ChampionCatalogIndex,
        starHints: List<DetectedHexUnitHint> = emptyList()
    ): OpponentBoardParseResult {
        val detectedTraits = extractTraitsFromSidebar(traitSidebarText, index)
        val detectedChampions = mutableListOf<BoardUnitSnapshot>()
        val copiesByChampion = linkedMapOf<String, Int>()

        if (!boardText.isNullOrBlank() && !index.isEmpty) {
            val lines = boardText.lines()
                .map { it.trim() }
                .filter { it.length >= 2 }

            lines.forEachIndexed { idx, line ->
                val explicitStar = parseStarLevelFromLine(line)
                val nameOnlyLine = STAR_LEVEL_REGEX.replace(line, " ")
                    .replace("★", " ")
                    .replace("*", " ")
                    .trim()
                val match = matchChampionFromShopOcr(nameOnlyLine, index) ?: return@forEachIndexed
                val hint = starHints.getOrNull(idx)
                val resolvedStar = (explicitStar ?: hint?.estimatedStarLevel ?: 1).coerceIn(1, 3)

                detectedChampions.add(
                    BoardUnitSnapshot(
                        championId = match.champion.id,
                        name = match.champion.name,
                        starLevel = resolvedStar,
                        items = emptyList(),
                        hexRow = hint?.hexRow ?: -1,
                        hexCol = hint?.hexCol ?: -1
                    )
                )

                val copies = copiesForStarLevel(resolvedStar)
                copiesByChampion[match.champion.id] =
                    (copiesByChampion[match.champion.id] ?: 0) + copies
            }
        }

        return OpponentBoardParseResult(
            detectedTraits = detectedTraits,
            detectedChampions = detectedChampions,
            contestedCopiesByChampion = copiesByChampion
        )
    }

    internal fun extractTraitsFromSidebar(
        sidebarText: String?,
        catalog: List<ChampionEntity>
    ): List<String> = extractTraitsFromSidebar(sidebarText, ChampionCatalogIndex(catalog))

    internal fun extractTraitsFromSidebar(
        sidebarText: String?,
        index: ChampionCatalogIndex
    ): List<String> {
        if (sidebarText.isNullOrBlank() || index.indexedTraits.isEmpty()) return emptyList()

        val found = linkedSetOf<String>()
        for (rawLine in sidebarText.lines()) {
            val cleaned = TRAIT_COUNT_STRIP_REGEX.replace(rawLine, " ").trim()
            if (cleaned.length < 3) continue
            val lineKey = canonicalAlphaNum(cleaned)
            if (lineKey.length < 3) continue

            var bestTrait: String? = null
            var bestScore = 0f
            for (trait in index.indexedTraits) {
                val traitKey = trait.canonicalKey
                val score = if (lineKey == traitKey || lineKey.contains(traitKey)) {
                    1.0f
                } else {
                    computeChampionSimilarity(lineKey, traitKey)
                }
                if (score > bestScore) {
                    bestScore = score
                    bestTrait = trait.displayName
                    if (bestScore >= 1.0f) break
                }
            }
            if (bestTrait != null && bestScore >= TRAIT_MATCH_THRESHOLD) {
                found.add(bestTrait)
            }
        }
        return found.toList()
    }

    private fun parseStarLevelFromLine(line: String): Int? {
        val starRegexMatch = STAR_LEVEL_REGEX.find(line)
        if (starRegexMatch != null) {
            return starRegexMatch.groupValues[1].toIntOrNull()?.coerceIn(1, 3)
        }
        val starSymbolCount = line.count { it == '★' || it == '*' }
        return starSymbolCount.takeIf { it in 1..3 }
    }

    private fun computeChampionSimilarity(candidate: String, target: String): Float {
        val maxLen = max(candidate.length, target.length)
        if (maxLen == 0) return 0f

        val dist = levenshteinDistance(candidate, target)
        var score = 1f - (dist.toFloat() / maxLen)

        // Bonus when noisy OCR contains the full champion name plus stray edge glyphs (e.g. "xahrix")
        if (target.length >= 4 && candidate.contains(target) && candidate.length <= target.length + 3) {
            score = max(score, 0.88f)
        }
        return score
    }

    private fun normalizeOcrDigits(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val mapped = normalizeOcrDigitChar(ch)
            if (mapped != null) {
                sb.append(mapped)
            }
        }
        return sb.toString()
    }

    private fun normalizeOcrDigitChar(ch: Char?): Int? = when (ch) {
        in '0'..'9' -> ch!! - '0'
        'O', 'o', 'Q', 'D' -> 0
        'I', 'l', '|', '!' -> 1
        'Z', 'z' -> 2
        'S', 's', '$' -> 5
        'B' -> 8
        else -> null
    }

    companion object {
        private const val STANDARD_NAME_MATCH_THRESHOLD: Float = 0.72f
        private const val SHORT_NAME_MATCH_THRESHOLD: Float = 0.75f
        private const val TRAIT_MATCH_THRESHOLD: Float = 0.76f
        private const val PLAYER_NAME_SAME_THRESHOLD: Float = 0.80f

        private val STAGE_PREFIX_REGEX = Regex("""(?i)\b(?:stage|round|vong|vòng)\s*""")
        private val STAGE_PATTERN = Regex("""(?:^|[^0-9A-Za-z])([1-8Il|S])\s*-\s*([1-7Il|S])(?=$|[^0-9A-Za-z])""")
        private val STAGE_HYPHEN_REGEX = Regex("""\b[0-9Il|OSB]\s*[-–—_]\s*[0-9Il|OSB]\b""")
        private val XP_FRACTION_REGEX = Regex("""\b\d{1,3}\s*/\s*\d{1,3}\b""")
        private val HP_FRACTION_REGEX = Regex("""([0-9OoIl|SB]{1,3})\s*/\s*100\b""")
        private val LEVEL_LABELED_REGEX = Regex("""(?i)(?:lv\.?|lvl\.?|level|cap)\s*([0-9OoIl|SB]{1,2})\b""")
        private val TIMER_MMSS_REGEX = Regex("""\b([0-9OoIl|]{1,2})\s*:\s*([0-9OoIl|SB]{2})\b""")
        private val SHOP_COST_STRIP_REGEX = Regex("""(?:^\s*[$€£]?\d+\s+|\s+[$€£]?\d+\s*$)""")
        private val TRAIT_COUNT_STRIP_REGEX = Regex("""\b\d+\s*/\s*\d+\b|\b\d+\b""")
        private val STAR_LEVEL_REGEX = Regex("""\b([1-3])\s*(?:\*|★|(?:sao|star)\b)""", RegexOption.IGNORE_CASE)
        private val PLAYER_NAME_NOISE_REGEX = Regex("""[|\[\]{}*•~`^<>]+""")
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val DIACRITICS_REGEX = Regex("""\p{InCombiningDiacriticalMarks}+""")

        /**
         * Standard TFT champion bag copy equivalence: 1★ = 1 copy, 2★ = 3 copies, 3★ = 9 copies.
         */
        fun copiesForStarLevel(starLevel: Int): Int = when (starLevel.coerceIn(1, 3)) {
            3 -> 9
            2 -> 3
            else -> 1
        }

        fun stripDiacritics(input: String): String {
            val normalized = Normalizer.normalize(input, Normalizer.Form.NFD)
            return DIACRITICS_REGEX.replace(normalized, "")
                .replace('đ', 'd')
                .replace('Đ', 'D')
        }

        fun canonicalAlphaNum(input: String): String {
            val stripped = stripDiacritics(input).lowercase()
            val sb = StringBuilder(stripped.length)
            for (ch in stripped) {
                if (ch.isLetterOrDigit()) sb.append(ch)
            }
            return sb.toString()
        }

        internal fun levenshteinDistance(a: String, b: String): Int {
            if (a == b) return 0
            if (a.isEmpty()) return b.length
            if (b.isEmpty()) return a.length

            var prev = IntArray(b.length + 1) { it }
            var curr = IntArray(b.length + 1)

            for (i in 1..a.length) {
                curr[0] = i
                val ca = a[i - 1]
                for (j in 1..b.length) {
                    val cost = if (ca == b[j - 1]) 0 else 1
                    curr[j] = min(
                        min(curr[j - 1] + 1, prev[j] + 1),
                        prev[j - 1] + cost
                    )
                }
                val tmp = prev
                prev = curr
                curr = tmp
            }
            return prev[b.length]
        }
    }
}
