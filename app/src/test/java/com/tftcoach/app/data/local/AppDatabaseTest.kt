package com.tftcoach.app.data.local

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import com.tftcoach.app.data.local.converter.TftTypeConverters
import com.tftcoach.app.data.local.entity.AiLessonEntity
import com.tftcoach.app.data.local.entity.ChampionEntity
import com.tftcoach.app.data.local.entity.ItemEntity
import com.tftcoach.app.data.local.entity.MatchHistoryEntity
import com.tftcoach.app.data.local.entity.MetaCompEntity
import com.tftcoach.app.data.local.entity.RoundSnapshotEntity
import com.tftcoach.app.data.local.model.BenchUnitSnapshot
import com.tftcoach.app.data.local.model.BoardUnitSnapshot
import com.tftcoach.app.data.local.model.CompTier
import com.tftcoach.app.data.local.model.RankTier
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppDatabaseTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = AppDatabase.createInMemoryForTesting(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun diskDatabase_enablesWalJournalModeAndForeignKeys() {
        val dbName = "wal_verify_test.db"
        context.deleteDatabase(dbName)
        val diskDb = AppDatabase.createDiskBackedForTesting(context, dbName)
        try {
            val sqliteDb = diskDb.openHelper.writableDatabase
            val journalMode = sqliteDb.query("PRAGMA journal_mode;").use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getString(0).lowercase()
            }
            val foreignKeysEnabled = sqliteDb.query("PRAGMA foreign_keys;").use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getInt(0)
            }
            assertEquals("wal", journalMode)
            assertEquals(1, foreignKeysEnabled)
        } finally {
            diskDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun roundSnapshot_rejectsOrphanForeignKeyAtSqliteAndTransactionLayer() = runTest {
        val orphanSnapshot = sampleSnapshot(matchId = "non_existent_match", stage = "2-1")

        try {
            db.roundSnapshotDao().insertSnapshot(orphanSnapshot)
            fail("Expected SQLiteConstraintException when inserting snapshot without parent match")
        } catch (_: SQLiteConstraintException) {
            // Expected SQLite FOREIGN KEY enforcement
        }

        try {
            db.roundSnapshotDao().insertSnapshotVerified(orphanSnapshot)
            fail("Expected IllegalStateException from insertSnapshotVerified without parent match")
        } catch (_: IllegalStateException) {
            // Expected transactional pre-check
        }

        assertEquals(0, db.roundSnapshotDao().countAll())
    }

    @Test
    fun deleteMatch_cascadesRoundSnapshotsAndPreservesLessonsWithNullSource() = runTest {
        val match = sampleMatch(matchId = "match_001", finalPlacement = 6)
        val snapshots = listOf(
            sampleSnapshot(matchId = "match_001", stage = "3-2"),
            sampleSnapshot(matchId = "match_001", stage = "2-1"),
            sampleSnapshot(matchId = "match_001", stage = "4-2")
        )
        db.matchHistoryDao().insertMatchWithSnapshots(match, snapshots)

        val lesson = AiLessonEntity(
            patchVersion = "14.23",
            rankTier = RankTier.DIAMOND,
            triggerContext = "stage_3_contested",
            lessonRule = "Khong roll sau o 3-2 khi da co 2 nha tranh bai, giu 50 vang len 8 xoay bai.",
            createdAt = 1_700_000_000_000L,
            weight = 1.5
        )
        val savedIds = db.aiLessonDao().saveReflectionLessonsAndMarkAnalyzed(
            matchId = "match_001",
            lessons = listOf(lesson)
        )
        assertEquals(1, savedIds.size)

        // Verify relational read + chronological stage ordering
        val relation = db.matchHistoryDao().getMatchWithSnapshots("match_001")
        assertNotNull(relation)
        assertTrue(relation!!.match.isAnalyzed)
        assertEquals(listOf("2-1", "3-2", "4-2"), relation.orderedSnapshots().map { it.stage })

        // Delete parent match -> snapshots must CASCADE delete; lesson must remain with sourceMatchId = null
        val deleted = db.matchHistoryDao().deleteMatchById("match_001")
        assertEquals(1, deleted)
        assertEquals(0, db.roundSnapshotDao().countForMatch("match_001"))
        assertEquals(0, db.roundSnapshotDao().countAll())

        val persistedLesson = db.aiLessonDao().getLessonById(savedIds.first())
        assertNotNull(persistedLesson)
        assertNull(persistedLesson!!.sourceMatchId)
    }

    @Test
    fun replacePatchMetaData_isAtomicAndRollsBackOnValidationFailure() = runTest {
        val validChamps = listOf(
            ChampionEntity(
                id = "TFT_Ahri",
                name = "Ahri",
                cost = 4,
                traits = listOf("Arcana", "Scholar"),
                skillDesc = "Fires an orb of spirit magic dealing magic damage.",
                manaStart = 20,
                manaMax = 60,
                poolSize = ChampionEntity.defaultPoolSizeForCost(4)
            )
        )
        val validItems = listOf(
            ItemEntity(
                id = "TFT_Item_NeedlesslyLargeRod",
                name = "Gay Qua Kho",
                recipe = emptyList(),
                statsDesc = "+10 AP",
                isComponent = true
            ),
            ItemEntity(
                id = "TFT_Item_JeweledGauntlet",
                name = "Gang Bao Thach",
                recipe = listOf("TFT_Item_NeedlesslyLargeRod", "TFT_Item_SparringGloves"),
                statsDesc = "Ability can critically strike",
                isComponent = false
            )
        )
        val validComps = listOf(
            MetaCompEntity(
                compId = "comp_ahri_arcana",
                patchVersion = "14.23",
                compName = "Ahri Arcana Flex",
                tier = CompTier.S,
                coreChampions = listOf("TFT_Ahri", "TFT_TahmKench"),
                bisItems = mapOf("TFT_Ahri" to listOf("Blue Buff", "Jeweled Gauntlet")),
                rollLevel = 8,
                avgPlacement = 3.72
            )
        )

        db.tftMetaTransactionDao().replacePatchMetaData(
            patchVersion = "14.23",
            champions = validChamps,
            items = validItems,
            metaComps = validComps
        )
        assertEquals(1, db.championDao().count())
        assertEquals(2, db.itemDao().count())
        assertEquals(1, db.metaCompDao().count())

        // Attempt invalid sync with mismatched patch version -> transaction must reject & keep prior data intact
        val mismatchedComp = validComps.first().copy(patchVersion = "14.99")
        try {
            db.tftMetaTransactionDao().replacePatchMetaData(
                patchVersion = "14.23",
                champions = validChamps,
                items = validItems,
                metaComps = listOf(mismatchedComp)
            )
            fail("Expected IllegalArgumentException for mismatched patch version")
        } catch (_: IllegalArgumentException) {
            // Expected rollback before mutation
        }

        assertEquals(1, db.championDao().count())
        assertEquals("Ahri", db.championDao().findByNameIgnoreCase("ahri")?.name)
        assertEquals("14.23", db.metaCompDao().getLatestPatchVersion())
    }

    @Test
    fun aiLessons_deduplicatesWithReinforcementAndSelectsTop3ByRelevance() = runTest {
        val baseTime = 1_700_000_000_000L
        val exactMatch = AiLessonEntity(
            patchVersion = "14.23",
            rankTier = RankTier.MASTER,
            triggerContext = "stage_3_contested",
            lessonRule = "Pivot som khi 2 nha cung tranh carry 4 vang.",
            createdAt = baseTime,
            weight = 1.0
        )
        val id1 = db.aiLessonDao().upsertLessonWithReinforcement(exactMatch, reinforcementDelta = 0.75)
        val id2 = db.aiLessonDao().upsertLessonWithReinforcement(
            exactMatch.copy(createdAt = baseTime + 5_000L),
            reinforcementDelta = 0.75
        )
        assertEquals(id1, id2)
        assertEquals(1.75, db.aiLessonDao().getLessonById(id1)!!.weight, 0.0001)

        // Insert 3 more lessons with varying match specificity
        db.aiLessonDao().upsertLessonWithReinforcement(
            exactMatch.copy(
                rankTier = RankTier.GOLD,
                triggerContext = "stage_3_contested",
                lessonRule = "Giu mau bang cach ghep do tank som o 3-1.",
                weight = 3.0
            )
        )
        db.aiLessonDao().upsertLessonWithReinforcement(
            exactMatch.copy(
                rankTier = RankTier.MASTER,
                triggerContext = "stage_4_rolldown",
                lessonRule = "Roll xuong 20 vang o 4-2 de on dinh khung 4 vang 2 sao.",
                weight = 4.0
            )
        )
        db.aiLessonDao().upsertLessonWithReinforcement(
            exactMatch.copy(
                rankTier = RankTier.BRONZE,
                triggerContext = "stage_2_econ",
                lessonRule = "Khong mua XP som khi dang chuoi thua.",
                weight = 5.0
            )
        )

        val top3 = db.aiLessonDao().getTopRelevantLessons(
            patchVersion = "14.23",
            rankTier = RankTier.MASTER,
            triggerContext = "stage_3_contested",
            limit = 3
        )
        assertEquals(3, top3.size)
        // Rank 1: exact rank + context
        assertEquals("Pivot som khi 2 nha cung tranh carry 4 vang.", top3[0].lessonRule)
        // Rank 2: exact context (different rank)
        assertEquals("Giu mau bang cach ghep do tank som o 3-1.", top3[1].lessonRule)
        // Rank 3: exact rank (different context)
        assertEquals("Roll xuong 20 vang o 4-2 de on dinh khung 4 vang 2 sao.", top3[2].lessonRule)
    }

    @Test
    fun typeConverters_handleMalformedJsonAndUnknownEnumsSafely() {
        val converters = TftTypeConverters()
        assertTrue(converters.toStringList("{not-a-json-array").isEmpty())
        assertTrue(converters.toStringListMap("corrupted").isEmpty())
        assertTrue(converters.toBoardUnitList("invalid").isEmpty())
        assertTrue(converters.toBenchUnitList(null).isEmpty())
        assertEquals(CompTier.B, converters.toCompTier("UNKNOWN"))
        assertEquals(RankTier.GOLD, converters.toRankTier("UNKNOWN"))
        assertFalse(RankTier.PLATINUM.isHighElo)
        assertTrue(RankTier.DIAMOND.isHighElo)
    }

    private fun sampleMatch(matchId: String, finalPlacement: Int): MatchHistoryEntity =
        MatchHistoryEntity(
            matchId = matchId,
            timestamp = 1_700_000_000_000L,
            patchVersion = "14.23",
            userRank = RankTier.DIAMOND,
            finalPlacement = finalPlacement,
            compPlayed = "Ahri Arcana Flex",
            isAnalyzed = false
        )

    private fun sampleSnapshot(matchId: String, stage: String): RoundSnapshotEntity =
        RoundSnapshotEntity(
            matchId = matchId,
            stage = stage,
            gold = 42,
            level = 7,
            hp = 68,
            board = listOf(
                BoardUnitSnapshot(
                    championId = "TFT_Ahri",
                    name = "Ahri",
                    starLevel = 2,
                    items = listOf("Blue Buff"),
                    hexRow = 3,
                    hexCol = 0
                )
            ),
            bench = listOf(
                BenchUnitSnapshot(
                    championId = "TFT_TahmKench",
                    name = "Tahm Kench",
                    starLevel = 1,
                    slotIndex = 0
                )
            ),
            items = listOf("B.F. Sword", "Tear of the Goddess"),
            contestedCount = 2
        )
}
