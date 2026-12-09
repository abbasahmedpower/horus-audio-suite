package com.horus.audiocompanion.media.iptv

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase

@Entity(
    tableName = "iptv_categories",
    indices = [Index("mediaType")],
)
data class IptvCategoryEntity(
    @PrimaryKey val categoryKey: String,
    val mediaType: String,
    val categoryId: String,
    val categoryName: String,
)

@Entity(
    tableName = "iptv_streams",
    indices = [Index("mediaType"), Index("categoryId"), Index("isFavorite"), Index("lastWatchedEpochMs")],
)
data class IptvStreamEntity(
    @PrimaryKey val id: String,
    val streamId: String,
    val mediaType: String,
    val categoryId: String,
    val title: String,
    val streamUrl: String,
    val backupStreamUrl: String?,
    val logoUrl: String?,
    val tvgId: String?,
    val containerExtension: String?,
    val isFavorite: Boolean,
    val lastWatchedEpochMs: Long,
)

@Entity(
    tableName = "iptv_short_epg",
    indices = [Index("streamId"), Index("fetchedAtEpochMs")],
)
data class IptvShortEpgEntity(
    @PrimaryKey val cacheKey: String,
    val streamId: String,
    val title: String,
    val description: String,
    val startEpochSec: Long,
    val stopEpochSec: Long,
    val fetchedAtEpochMs: Long,
)

@Dao
interface IptvCatalogDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCategories(categories: List<IptvCategoryEntity>)

    @Query("SELECT * FROM iptv_categories WHERE mediaType = :mediaType ORDER BY categoryName ASC")
    suspend fun getCategories(mediaType: String): List<IptvCategoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStreams(streams: List<IptvStreamEntity>)

    @Query(
        """
        SELECT * FROM iptv_streams
        WHERE mediaType = :mediaType
          AND (:categoryId IS NULL OR categoryId = :categoryId)
        ORDER BY title ASC
        LIMIT :pageSize OFFSET :offset
        """,
    )
    suspend fun getStreamsPaged(
        mediaType: String,
        categoryId: String?,
        pageSize: Int,
        offset: Int,
    ): List<IptvStreamEntity>

    @Query("UPDATE iptv_streams SET isFavorite = :isFavorite WHERE id = :id")
    suspend fun setFavorite(id: String, isFavorite: Boolean)

    @Query("UPDATE iptv_streams SET lastWatchedEpochMs = :watchedAtMs WHERE id = :id")
    suspend fun markWatched(id: String, watchedAtMs: Long)

    @Query(
        """
        SELECT * FROM iptv_streams
        WHERE mediaType = :mediaType AND isFavorite = 1
        ORDER BY title ASC
        LIMIT :pageSize OFFSET :offset
        """,
    )
    suspend fun getFavoritesPaged(mediaType: String, pageSize: Int, offset: Int): List<IptvStreamEntity>

    @Query(
        """
        SELECT * FROM iptv_streams
        WHERE mediaType = :mediaType AND lastWatchedEpochMs > 0
        ORDER BY lastWatchedEpochMs DESC
        LIMIT :pageSize OFFSET :offset
        """,
    )
    suspend fun getRecentsPaged(mediaType: String, pageSize: Int, offset: Int): List<IptvStreamEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertShortEpg(entries: List<IptvShortEpgEntity>)

    @Query(
        """
        SELECT * FROM iptv_short_epg
        WHERE streamId = :streamId AND fetchedAtEpochMs >= :minFetchedAtMs
        ORDER BY startEpochSec ASC
        """,
    )
    suspend fun getFreshShortEpg(streamId: String, minFetchedAtMs: Long): List<IptvShortEpgEntity>

    @Query("DELETE FROM iptv_short_epg WHERE fetchedAtEpochMs < :cutoffMs")
    suspend fun pruneExpiredEpg(cutoffMs: Long)
}

@Database(
    entities = [IptvCategoryEntity::class, IptvStreamEntity::class, IptvShortEpgEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class HorusIptvDatabase : RoomDatabase() {
    abstract fun catalogDao(): IptvCatalogDao

    companion object {
        @Volatile
        private var INSTANCE: HorusIptvDatabase? = null

        fun getInstance(context: Context): HorusIptvDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    HorusIptvDatabase::class.java,
                    "horus_iptv_catalog.db",
                ).fallbackToDestructiveMigration().build().also { INSTANCE = it }
            }
    }
}

interface IptvCatalogStore {
    suspend fun saveCategories(categories: List<XtreamCategory>)
    suspend fun getCategories(mediaType: XtreamMediaType): List<XtreamCategory>
    suspend fun saveStreams(streams: List<XtreamStreamItem>)
    suspend fun getStreamsPaged(mediaType: XtreamMediaType, categoryId: String?, page: Int, pageSize: Int): List<XtreamStreamItem>
    suspend fun setFavorite(id: String, isFavorite: Boolean)
    suspend fun markWatched(id: String, watchedAtMs: Long)
    suspend fun getFavoritesPaged(mediaType: XtreamMediaType, page: Int, pageSize: Int): List<XtreamStreamItem>
    suspend fun getRecentsPaged(mediaType: XtreamMediaType, page: Int, pageSize: Int): List<XtreamStreamItem>
    suspend fun saveShortEpg(streamId: String, entries: List<XtreamShortEpgEntry>, fetchedAtMs: Long)
    suspend fun getFreshShortEpg(streamId: String, minFetchedAtMs: Long): List<XtreamShortEpgEntry>
}

class RoomIptvCatalogStore(private val dao: IptvCatalogDao) : IptvCatalogStore {
    override suspend fun saveCategories(categories: List<XtreamCategory>) {
        dao.upsertCategories(
            categories.map {
                IptvCategoryEntity(
                    categoryKey = "${it.mediaType.name}:${it.categoryId}",
                    mediaType = it.mediaType.name,
                    categoryId = it.categoryId,
                    categoryName = it.categoryName,
                )
            },
        )
    }

    override suspend fun getCategories(mediaType: XtreamMediaType): List<XtreamCategory> =
        dao.getCategories(mediaType.name).map {
            XtreamCategory(mediaType = mediaType, categoryId = it.categoryId, categoryName = it.categoryName)
        }

    override suspend fun saveStreams(streams: List<XtreamStreamItem>) {
        dao.upsertStreams(streams.map { it.toEntity() })
    }

    override suspend fun getStreamsPaged(
        mediaType: XtreamMediaType,
        categoryId: String?,
        page: Int,
        pageSize: Int,
    ): List<XtreamStreamItem> {
        val safePage = page.coerceAtLeast(0)
        val safeSize = pageSize.coerceIn(1, 200)
        return dao.getStreamsPaged(mediaType.name, categoryId, safeSize, safePage * safeSize)
            .map { it.toModel() }
    }

    override suspend fun setFavorite(id: String, isFavorite: Boolean) = dao.setFavorite(id, isFavorite)

    override suspend fun markWatched(id: String, watchedAtMs: Long) = dao.markWatched(id, watchedAtMs)

    override suspend fun getFavoritesPaged(mediaType: XtreamMediaType, page: Int, pageSize: Int): List<XtreamStreamItem> {
        val safePage = page.coerceAtLeast(0)
        val safeSize = pageSize.coerceIn(1, 200)
        return dao.getFavoritesPaged(mediaType.name, safeSize, safePage * safeSize).map { it.toModel() }
    }

    override suspend fun getRecentsPaged(mediaType: XtreamMediaType, page: Int, pageSize: Int): List<XtreamStreamItem> {
        val safePage = page.coerceAtLeast(0)
        val safeSize = pageSize.coerceIn(1, 200)
        return dao.getRecentsPaged(mediaType.name, safeSize, safePage * safeSize).map { it.toModel() }
    }

    override suspend fun saveShortEpg(streamId: String, entries: List<XtreamShortEpgEntry>, fetchedAtMs: Long) {
        dao.upsertShortEpg(
            entries.mapIndexed { idx, e ->
                IptvShortEpgEntity(
                    cacheKey = "$streamId:${e.startEpochSec}:$idx",
                    streamId = streamId,
                    title = e.title,
                    description = e.description,
                    startEpochSec = e.startEpochSec,
                    stopEpochSec = e.stopEpochSec,
                    fetchedAtEpochMs = fetchedAtMs,
                )
            },
        )
    }

    override suspend fun getFreshShortEpg(streamId: String, minFetchedAtMs: Long): List<XtreamShortEpgEntry> =
        dao.getFreshShortEpg(streamId, minFetchedAtMs).map {
            XtreamShortEpgEntry(
                streamId = it.streamId,
                title = it.title,
                description = it.description,
                startEpochSec = it.startEpochSec,
                stopEpochSec = it.stopEpochSec,
            )
        }

    private fun XtreamStreamItem.toEntity() = IptvStreamEntity(
        id = id,
        streamId = streamId,
        mediaType = mediaType.name,
        categoryId = categoryId,
        title = title,
        streamUrl = streamUrl,
        backupStreamUrl = backupStreamUrl,
        logoUrl = logoUrl,
        tvgId = tvgId,
        containerExtension = containerExtension,
        isFavorite = isFavorite,
        lastWatchedEpochMs = lastWatchedEpochMs,
    )

    private fun IptvStreamEntity.toModel() = XtreamStreamItem(
        id = id,
        streamId = streamId,
        mediaType = runCatching { XtreamMediaType.valueOf(mediaType) }.getOrDefault(XtreamMediaType.LIVE),
        categoryId = categoryId,
        title = title,
        streamUrl = streamUrl,
        backupStreamUrl = backupStreamUrl,
        logoUrl = logoUrl,
        tvgId = tvgId,
        containerExtension = containerExtension,
        isFavorite = isFavorite,
        lastWatchedEpochMs = lastWatchedEpochMs,
    )
}

/**
 * Pure JVM test implementation of [IptvCatalogStore] mirroring Room SQL paging, favorites, recents & EPG TTL.
 */
class InMemoryIptvCatalogStore : IptvCatalogStore {
    private val categories = linkedMapOf<String, XtreamCategory>()
    private val streams = linkedMapOf<String, XtreamStreamItem>()
    private val epg = mutableMapOf<String, Pair<Long, List<XtreamShortEpgEntry>>>()

    override suspend fun saveCategories(categories: List<XtreamCategory>) {
        categories.forEach { this.categories["${it.mediaType.name}:${it.categoryId}"] = it }
    }

    override suspend fun getCategories(mediaType: XtreamMediaType): List<XtreamCategory> =
        categories.values.filter { it.mediaType == mediaType }.sortedBy { it.categoryName }

    override suspend fun saveStreams(streams: List<XtreamStreamItem>) {
        streams.forEach { incoming ->
            val existing = this.streams[incoming.id]
            this.streams[incoming.id] = if (existing != null) {
                incoming.copy(isFavorite = existing.isFavorite, lastWatchedEpochMs = existing.lastWatchedEpochMs)
            } else {
                incoming
            }
        }
    }

    override suspend fun getStreamsPaged(
        mediaType: XtreamMediaType,
        categoryId: String?,
        page: Int,
        pageSize: Int,
    ): List<XtreamStreamItem> = streams.values
        .filter { it.mediaType == mediaType && (categoryId == null || it.categoryId == categoryId) }
        .sortedBy { it.title }
        .drop(page.coerceAtLeast(0) * pageSize.coerceAtLeast(1))
        .take(pageSize.coerceAtLeast(1))

    override suspend fun setFavorite(id: String, isFavorite: Boolean) {
        streams[id]?.let { streams[id] = it.copy(isFavorite = isFavorite) }
    }

    override suspend fun markWatched(id: String, watchedAtMs: Long) {
        streams[id]?.let { streams[id] = it.copy(lastWatchedEpochMs = watchedAtMs) }
    }

    override suspend fun getFavoritesPaged(mediaType: XtreamMediaType, page: Int, pageSize: Int): List<XtreamStreamItem> =
        streams.values
            .filter { it.mediaType == mediaType && it.isFavorite }
            .sortedBy { it.title }
            .drop(page.coerceAtLeast(0) * pageSize.coerceAtLeast(1))
            .take(pageSize.coerceAtLeast(1))

    override suspend fun getRecentsPaged(mediaType: XtreamMediaType, page: Int, pageSize: Int): List<XtreamStreamItem> =
        streams.values
            .filter { it.mediaType == mediaType && it.lastWatchedEpochMs > 0L }
            .sortedByDescending { it.lastWatchedEpochMs }
            .drop(page.coerceAtLeast(0) * pageSize.coerceAtLeast(1))
            .take(pageSize.coerceAtLeast(1))

    override suspend fun saveShortEpg(streamId: String, entries: List<XtreamShortEpgEntry>, fetchedAtMs: Long) {
        epg[streamId] = fetchedAtMs to entries
    }

    override suspend fun getFreshShortEpg(streamId: String, minFetchedAtMs: Long): List<XtreamShortEpgEntry> {
        val cached = epg[streamId] ?: return emptyList()
        return if (cached.first >= minFetchedAtMs) cached.second else emptyList()
    }
}
