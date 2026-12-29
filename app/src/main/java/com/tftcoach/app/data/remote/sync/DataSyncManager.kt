package com.tftcoach.app.data.remote.sync

import android.content.Context
import com.tftcoach.app.data.local.AppDatabase
import com.tftcoach.app.data.local.converter.TftTypeConverters
import com.tftcoach.app.data.remote.client.NetworkClientFactory
import com.tftcoach.app.data.security.SecurePreferencesManager
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

sealed interface SyncResult {
    data class Success(
        val patchVersion: String,
        val championsCount: Int,
        val itemsCount: Int,
        val compsCount: Int,
        val syncedAtMillis: Long
    ) : SyncResult

    data class LoadedFromCache(
        val patchVersion: String,
        val championsCount: Int,
        val itemsCount: Int,
        val compsCount: Int,
        val networkErrorMessage: String
    ) : SyncResult

    data class Failure(
        val message: String,
        val cause: Throwable? = null
    ) : SyncResult
}

/**
 * Downloads `tft_patch_data.json` from a configurable URL, caches raw JSON on disk for offline
 * resilience, and atomically persists champions, items, and meta comps into Room DB via
 * [com.tftcoach.app.data.local.dao.TftMetaTransactionDao].
 */
class DataSyncManager(
    context: Context,
    private val database: AppDatabase,
    private val securePrefs: SecurePreferencesManager,
    private val apiService: TftMetaApiService = NetworkClientFactory.createRetrofit()
        .create(TftMetaApiService::class.java),
    private val json: Json = TftTypeConverters.SharedJson,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val allowCleartextForTesting: Boolean = false
) {
    private val cacheFile: File = File(context.applicationContext.cacheDir, CACHE_FILE_NAME)

    suspend fun syncMetaData(customUrl: String? = null): SyncResult = withContext(ioDispatcher) {
        val targetUrl = (customUrl ?: securePrefs.currentSettings.metaDataUrl).trim()
        if (!isAllowedSyncUrl(targetUrl)) {
            return@withContext SyncResult.Failure(
                message = "URL đồng bộ Meta không hợp lệ (chỉ chấp nhận HTTPS)."
            )
        }

        val networkAttempt = runCatching {
            val response = apiService.downloadPatchJson(targetUrl)
            if (!response.isSuccessful) {
                throw IOException("Tải tft_patch_data.json thất bại (HTTP ${response.code()}).")
            }
            val rawJson = response.body()?.use { it.string() }.orEmpty()
            if (rawJson.isBlank()) {
                throw IOException("Nội dung tft_patch_data.json rỗng.")
            }
            val payload = parseAndPersistPayload(rawJson)
            writeCacheAtomically(rawJson)
            val now = clockMillis()
            securePrefs.recordMetaSync(payload.patchVersion, now)
            SyncResult.Success(
                patchVersion = payload.patchVersion,
                championsCount = payload.champions.size,
                itemsCount = payload.items.size,
                compsCount = payload.metaComps.size,
                syncedAtMillis = now
            )
        }

        networkAttempt.getOrElse { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            // Offline resilience: fall back to cached JSON if available and valid
            val fallback = restoreFromCacheInternal(error.localizedMessage ?: "Không thể kết nối máy chủ.")
            fallback ?: SyncResult.Failure(
                message = error.localizedMessage ?: "Đồng bộ dữ liệu Meta thất bại.",
                cause = error
            )
        }
    }

    /**
     * Hydrates Room DB from local JSON cache if the database currently has no champions loaded.
     */
    suspend fun restoreFromCacheIfDatabaseEmpty(): SyncResult? = withContext(ioDispatcher) {
        if (database.championDao().count() > 0 && database.metaCompDao().count() > 0) {
            return@withContext null
        }
        restoreFromCacheInternal("Khôi phục từ bộ nhớ đệm cục bộ.")
    }

    fun hasLocalCache(): Boolean = cacheFile.exists() && cacheFile.length() > 0L

    private suspend fun restoreFromCacheInternal(reason: String): SyncResult.LoadedFromCache? {
        if (!hasLocalCache()) return null
        return try {
            val rawJson = cacheFile.readText(Charsets.UTF_8)
            val payload = parseAndPersistPayload(rawJson)
            SyncResult.LoadedFromCache(
                patchVersion = payload.patchVersion,
                championsCount = payload.champions.size,
                itemsCount = payload.items.size,
                compsCount = payload.metaComps.size,
                networkErrorMessage = reason
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun parseAndPersistPayload(rawJson: String): TftPatchPayload {
        val payload = json.decodeFromString<TftPatchPayload>(rawJson)
        val patchVersion = payload.patchVersion.trim()
        require(patchVersion.isNotBlank()) { "Thiếu trường patch_version trong tft_patch_data.json" }

        val championEntities = payload.champions.map { it.toEntity() }
        val itemEntities = payload.items.map { it.toEntity() }
        val compEntities = payload.metaComps.map { it.toEntity(patchVersion) }

        database.tftMetaTransactionDao().replacePatchMetaData(
            patchVersion = patchVersion,
            champions = championEntities,
            items = itemEntities,
            metaComps = compEntities
        )
        return payload.copy(patchVersion = patchVersion)
    }

    private fun writeCacheAtomically(rawJson: String) {
        val parentDir = cacheFile.parentFile ?: return
        if (!parentDir.exists()) {
            parentDir.mkdirs()
        }
        val tempFile = File(parentDir, "$CACHE_FILE_NAME.tmp")
        tempFile.writeText(rawJson, Charsets.UTF_8)
        if (!tempFile.renameTo(cacheFile)) {
            cacheFile.writeText(rawJson, Charsets.UTF_8)
            tempFile.delete()
        }
    }

    private fun isAllowedSyncUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.startsWith("https://")) return true
        return allowCleartextForTesting && lower.startsWith("http://")
    }

    companion object {
        const val CACHE_FILE_NAME: String = "tft_patch_data_cache.json"
    }
}
