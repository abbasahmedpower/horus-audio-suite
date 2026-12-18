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
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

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

enum class IptvProfileSourceType { M3U_LOCAL, M3U_URL, XTREAM }

@Entity(
    tableName = "iptv_playlist_profiles",
    indices = [Index("isDefault"), Index("enabled")],
)
data class IptvPlaylistProfileEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val sourceType: String,
    val sourceUriOrUrl: String,
    val credentialRef: String?,
    val importedAtMs: Long,
    val lastRefreshedAtMs: Long,
    val lastSyncSuccessAtMs: Long,
    val channelCount: Int,
    val categoryCount: Int,
    val enabled: Boolean = true,
    val isDefault: Boolean = false,
    val lastError: String? = null,
)

@Entity(
    tableName = "iptv_profile_channels",
    indices = [Index("profileId"), Index("groupTitle"), Index("isFavorite")],
)
data class IptvProfileChannelEntity(
    @PrimaryKey val channelKey: String,
    val profileId: String,
    val channelId: String,
    val name: String,
    val groupTitle: String,
    val streamUrl: String,
    val logoUrl: String?,
    val tvgId: String?,
    val isFavorite: Boolean = false,
    val lastWatchedEpochMs: Long = 0L,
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

@Dao
interface IptvProfileDao {
    @Query("SELECT * FROM iptv_playlist_profiles ORDER BY isDefault DESC, importedAtMs ASC")
    suspend fun getAllProfiles(): List<IptvPlaylistProfileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProfile(profile: IptvPlaylistProfileEntity)

    @Query("UPDATE iptv_playlist_profiles SET displayName = :newName WHERE id = :profileId")
    suspend fun renameProfile(profileId: String, newName: String)

    @Query("UPDATE iptv_playlist_profiles SET enabled = :enabled WHERE id = :profileId")
    suspend fun setProfileEnabled(profileId: String, enabled: Boolean)

    @Query("UPDATE iptv_playlist_profiles SET isDefault = (id = :profileId)")
    suspend fun setDefaultProfile(profileId: String)

    @Query("DELETE FROM iptv_playlist_profiles WHERE id = :profileId")
    suspend fun deleteProfile(profileId: String)

    @Query("DELETE FROM iptv_profile_channels WHERE profileId = :profileId")
    suspend fun deleteChannelsForProfile(profileId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertProfileChannels(channels: List<IptvProfileChannelEntity>)

    @Transaction
    suspend fun replaceProfileChannels(profileId: String, channels: List<IptvProfileChannelEntity>) {
        deleteChannelsForProfile(profileId)
        if (channels.isNotEmpty()) {
            channels.chunked(500).forEach { batch -> insertProfileChannels(batch) }
        }
    }

    @Query("SELECT * FROM iptv_profile_channels WHERE profileId = :profileId ORDER BY name ASC")
    suspend fun getChannelsForProfile(profileId: String): List<IptvProfileChannelEntity>

    @Query(
        """
        SELECT c.* FROM iptv_profile_channels c
        INNER JOIN iptv_playlist_profiles p ON c.profileId = p.id
        WHERE p.enabled = 1 AND c.name LIKE '%' || :query || '%'
        ORDER BY c.name ASC
        LIMIT :limit
        """,
    )
    suspend fun searchAcrossEnabledProfiles(query: String, limit: Int = 100): List<IptvProfileChannelEntity>
}

@Database(
    entities = [
        IptvCategoryEntity::class,
        IptvStreamEntity::class,
        IptvShortEpgEntity::class,
        IptvPlaylistProfileEntity::class,
        IptvProfileChannelEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class HorusIptvDatabase : RoomDatabase() {
    abstract fun catalogDao(): IptvCatalogDao
    abstract fun profileDao(): IptvProfileDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `iptv_playlist_profiles` (
                        `id` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `sourceUriOrUrl` TEXT NOT NULL,
                        `credentialRef` TEXT,
                        `importedAtMs` INTEGER NOT NULL,
                        `lastRefreshedAtMs` INTEGER NOT NULL,
                        `lastSyncSuccessAtMs` INTEGER NOT NULL,
                        `channelCount` INTEGER NOT NULL,
                        `categoryCount` INTEGER NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        `isDefault` INTEGER NOT NULL,
                        `lastError` TEXT,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_iptv_playlist_profiles_isDefault` ON `iptv_playlist_profiles` (`isDefault`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_iptv_playlist_profiles_enabled` ON `iptv_playlist_profiles` (`enabled`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `iptv_profile_channels` (
                        `channelKey` TEXT NOT NULL,
                        `profileId` TEXT NOT NULL,
                        `channelId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `groupTitle` TEXT NOT NULL,
                        `streamUrl` TEXT NOT NULL,
                        `logoUrl` TEXT,
                        `tvgId` TEXT,
                        `isFavorite` INTEGER NOT NULL,
                        `lastWatchedEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`channelKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_iptv_profile_channels_profileId` ON `iptv_profile_channels` (`profileId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_iptv_profile_channels_groupTitle` ON `iptv_profile_channels` (`groupTitle`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_iptv_profile_channels_isFavorite` ON `iptv_profile_channels` (`isFavorite`)")
            }
        }

        @Volatile
        private var INSTANCE: HorusIptvDatabase? = null

        fun getInstance(context: Context): HorusIptvDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    HorusIptvDatabase::class.java,
                    "horus_iptv_catalog.db",
                ).addMigrations(MIGRATION_1_2).build().also { INSTANCE = it }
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

interface IptvProfileStore {
    suspend fun getAllProfiles(): List<IptvPlaylistProfileEntity>
    suspend fun upsertProfile(profile: IptvPlaylistProfileEntity)
    suspend fun renameProfile(profileId: String, newName: String)
    suspend fun setProfileEnabled(profileId: String, enabled: Boolean)
    suspend fun setDefaultProfile(profileId: String)
    suspend fun deleteProfile(profileId: String)
    suspend fun replaceProfileChannels(profileId: String, channels: List<HorusIptvChannel>)
    suspend fun getChannelsForProfile(profileId: String): List<HorusIptvChannel>
    suspend fun searchAcrossEnabledProfiles(query: String, limit: Int = 100): List<Pair<String, HorusIptvChannel>>
}

class RoomIptvProfileStore(private val dao: IptvProfileDao) : IptvProfileStore {
    override suspend fun getAllProfiles(): List<IptvPlaylistProfileEntity> = dao.getAllProfiles()

    override suspend fun upsertProfile(profile: IptvPlaylistProfileEntity) = dao.upsertProfile(profile)

    override suspend fun renameProfile(profileId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isNotEmpty()) dao.renameProfile(profileId, trimmed)
    }

    override suspend fun setProfileEnabled(profileId: String, enabled: Boolean) =
        dao.setProfileEnabled(profileId, enabled)

    override suspend fun setDefaultProfile(profileId: String) =
        dao.setDefaultProfile(profileId)

    override suspend fun deleteProfile(profileId: String) {
        dao.deleteChannelsForProfile(profileId)
        dao.deleteProfile(profileId)
    }

    override suspend fun replaceProfileChannels(profileId: String, channels: List<HorusIptvChannel>) {
        dao.replaceProfileChannels(
            profileId = profileId,
            channels = channels.map { ch ->
                IptvProfileChannelEntity(
                    channelKey = "$profileId:${ch.id}",
                    profileId = profileId,
                    channelId = ch.id,
                    name = ch.name,
                    groupTitle = ch.groupTitle,
                    streamUrl = ch.streamUrl,
                    logoUrl = ch.logoUrl,
                    tvgId = ch.tvgId,
                    isFavorite = ch.isFavorite,
                )
            },
        )
    }

    override suspend fun getChannelsForProfile(profileId: String): List<HorusIptvChannel> =
        dao.getChannelsForProfile(profileId).map { it.toModel() }

    override suspend fun searchAcrossEnabledProfiles(query: String, limit: Int): List<Pair<String, HorusIptvChannel>> =
        dao.searchAcrossEnabledProfiles(query.trim(), limit.coerceIn(1, 500)).map { it.profileId to it.toModel() }

    private fun IptvProfileChannelEntity.toModel() = HorusIptvChannel(
        id = channelId,
        name = name,
        groupTitle = groupTitle,
        streamUrl = streamUrl,
        logoUrl = logoUrl,
        tvgId = tvgId,
        isFavorite = isFavorite,
    )
}

class InMemoryIptvProfileStore : IptvProfileStore {
    private val profiles = linkedMapOf<String, IptvPlaylistProfileEntity>()
    private val channelsByProfile = linkedMapOf<String, List<HorusIptvChannel>>()

    override suspend fun getAllProfiles(): List<IptvPlaylistProfileEntity> =
        profiles.values.sortedWith(compareByDescending<IptvPlaylistProfileEntity> { it.isDefault }.thenBy { it.importedAtMs })

    override suspend fun upsertProfile(profile: IptvPlaylistProfileEntity) {
        profiles[profile.id] = profile
    }

    override suspend fun renameProfile(profileId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isNotEmpty()) {
            profiles[profileId]?.let { profiles[profileId] = it.copy(displayName = trimmed) }
        }
    }

    override suspend fun setProfileEnabled(profileId: String, enabled: Boolean) {
        profiles[profileId]?.let { profiles[profileId] = it.copy(enabled = enabled) }
    }

    override suspend fun setDefaultProfile(profileId: String) {
        profiles.keys.toList().forEach { id ->
            profiles[id]?.let { profiles[id] = it.copy(isDefault = id == profileId) }
        }
    }

    override suspend fun deleteProfile(profileId: String) {
        profiles.remove(profileId)
        channelsByProfile.remove(profileId)
    }

    override suspend fun replaceProfileChannels(profileId: String, channels: List<HorusIptvChannel>) {
        channelsByProfile[profileId] = channels.toList()
    }

    override suspend fun getChannelsForProfile(profileId: String): List<HorusIptvChannel> =
        channelsByProfile[profileId].orEmpty()

    override suspend fun searchAcrossEnabledProfiles(query: String, limit: Int): List<Pair<String, HorusIptvChannel>> {
        val q = HorusIptvParser.normalizeSearchText(query)
        val out = mutableListOf<Pair<String, HorusIptvChannel>>()
        for (p in getAllProfiles().filter { it.enabled }) {
            for (ch in channelsByProfile[p.id].orEmpty()) {
                if (q.isEmpty() || HorusIptvParser.normalizeSearchText(ch.name).contains(q)) {
                    out.add(p.id to ch)
                    if (out.size >= limit) return out
                }
            }
        }
        return out
    }
}
