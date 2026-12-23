package com.nova.iptv.data.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.nova.iptv.domain.ContentKind
import kotlinx.coroutines.flow.Flow

@Dao
interface ProfileDao {
    @Query("SELECT * FROM profiles ORDER BY createdAt")
    fun observeAll(): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles ORDER BY createdAt")
    suspend fun all(): List<ProfileEntity>

    @Query("SELECT * FROM profiles WHERE id = :id")
    suspend fun get(id: Long): ProfileEntity?

    @Insert
    suspend fun insert(profile: ProfileEntity): Long

    @Update
    suspend fun update(profile: ProfileEntity)

    @Query("DELETE FROM profiles WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE profiles SET lastSyncAt = :at, lastSyncError = NULL, contentCount = :count WHERE id = :id")
    suspend fun markSynced(id: Long, at: Long, count: Int)

    @Query("UPDATE profiles SET lastSyncError = :error WHERE id = :id")
    suspend fun markSyncFailed(id: Long, error: String)

    @Query("UPDATE profiles SET epgUrl = :epgUrl WHERE id = :id")
    suspend fun setEpgUrl(id: Long, epgUrl: String?)

    @Query("UPDATE profiles SET epgSyncedAt = :at, epgError = NULL WHERE id = :id")
    suspend fun markEpgSynced(id: Long, at: Long)

    @Query("UPDATE profiles SET epgError = :error WHERE id = :id")
    suspend fun markEpgFailed(id: Long, error: String)
}

@Dao
interface EpgDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<EpgProgrammeEntity>)

    @Query("DELETE FROM epg_programmes WHERE profileId = :profileId")
    suspend fun deleteForProfile(profileId: Long)

    @Query(
        "SELECT * FROM epg_programmes WHERE profileId = :profileId AND endMs > :from AND startMs < :to " +
            "ORDER BY channelId, startMs"
    )
    fun window(profileId: Long, from: Long, to: Long): Flow<List<EpgProgrammeEntity>>

    @Query(
        "SELECT * FROM epg_programmes WHERE profileId = :profileId AND channelId = :channelId AND endMs > :from " +
            "ORDER BY startMs LIMIT :limit"
    )
    suspend fun upcoming(profileId: Long, channelId: String, from: Long, limit: Int): List<EpgProgrammeEntity>
}

@Dao
interface ContentDao {
    @Insert
    suspend fun insertAll(items: List<ContentEntity>)

    @Update
    suspend fun updateAll(items: List<ContentEntity>)

    @Query("UPDATE contents SET sortIndex = :sortIndex WHERE id = :id")
    suspend fun setSortIndex(id: Long, sortIndex: Int)

    @Query("DELETE FROM contents WHERE id IN (:ids)")
    suspend fun deleteIds(ids: List<Long>)

    /** Whole catalogue in steps, to compare it with the provider's. */
    @Query("SELECT * FROM contents WHERE profileId = :profileId AND id > :afterId ORDER BY id LIMIT :limit")
    suspend fun pageById(profileId: Long, afterId: Long, limit: Int): List<ContentEntity>

    @Query(
        "SELECT * FROM contents WHERE profileId = :profileId AND kind = :kind " +
            "AND (:group IS NULL OR groupTitle = :group) AND name LIKE '%' || :query || '%' " +
            "AND groupTitle NOT IN (:hidden) ORDER BY sortIndex"
    )
    fun page(profileId: Long, kind: ContentKind, group: String?, query: String, hidden: List<String>): PagingSource<Int, ContentEntity>

    @Query(
        "SELECT c.* FROM contents c INNER JOIN favorites f " +
            "ON f.profileId = c.profileId AND f.itemKey = c.streamRef " +
            "WHERE c.profileId = :profileId AND c.kind = :kind AND c.name LIKE '%' || :query || '%' " +
            "AND c.groupTitle NOT IN (:hidden) ORDER BY c.sortIndex"
    )
    fun pageFavorites(profileId: Long, kind: ContentKind, query: String, hidden: List<String>): PagingSource<Int, ContentEntity>

    @Query("SELECT groupTitle AS name, COUNT(*) AS count FROM contents WHERE profileId = :profileId GROUP BY groupTitle ORDER BY groupTitle")
    suspend fun allGroups(profileId: Long): List<GroupCount>

    @Query(
        "SELECT c.* FROM contents c INNER JOIN custom_group_items i ON i.itemKey = c.streamRef " +
            "WHERE i.groupId = :groupId AND c.profileId = :profileId AND c.kind = 'LIVE' " +
            "AND c.name LIKE '%' || :query || '%' AND c.groupTitle NOT IN (:hidden) ORDER BY i.addedAt"
    )
    fun pageCustom(profileId: Long, groupId: Long, query: String, hidden: List<String>): PagingSource<Int, ContentEntity>

    @Query(
        "SELECT c.* FROM contents c INNER JOIN custom_group_items i ON i.itemKey = c.streamRef " +
            "WHERE i.groupId = :groupId AND c.profileId = :profileId AND c.kind = 'LIVE' ORDER BY i.addedAt"
    )
    suspend fun listCustom(profileId: Long, groupId: Long): List<ContentEntity>

    @Query(
        "SELECT groupTitle AS name, COUNT(*) AS count FROM contents " +
            "WHERE profileId = :profileId AND kind = :kind GROUP BY groupTitle ORDER BY MIN(sortIndex)"
    )
    fun groups(profileId: Long, kind: ContentKind): Flow<List<GroupCount>>

    @Query(
        "SELECT * FROM contents WHERE profileId = :profileId AND kind = :kind AND groupTitle = :group " +
            "ORDER BY sortIndex LIMIT 5000"
    )
    suspend fun listGroup(profileId: Long, kind: ContentKind, group: String): List<ContentEntity>

    @Query("SELECT kind, COUNT(*) AS count FROM contents WHERE profileId = :profileId GROUP BY kind")
    fun kindCounts(profileId: Long): Flow<List<KindCount>>

    @Query("SELECT * FROM contents WHERE profileId = :profileId AND streamRef = :ref LIMIT 1")
    suspend fun getByRef(profileId: Long, ref: String): ContentEntity?

    @Query("SELECT DISTINCT tvgId FROM contents WHERE profileId = :profileId AND kind = 'LIVE' AND tvgId IS NOT NULL")
    suspend fun liveEpgIds(profileId: Long): List<String>

    @Query("SELECT id, name FROM contents WHERE profileId = :profileId AND kind = 'LIVE' AND tvgId IS NULL")
    suspend fun liveWithoutEpgId(profileId: Long): List<IdName>

    @Query("UPDATE contents SET tvgId = :tvgId WHERE id = :id")
    suspend fun setTvgId(id: Long, tvgId: String)

    @Query(
        "SELECT * FROM contents WHERE profileId = :profileId AND kind = 'LIVE' " +
            "AND tvgId IN (SELECT DISTINCT channelId FROM epg_programmes WHERE profileId = :profileId) " +
            "AND (:group IS NULL OR groupTitle = :group) ORDER BY sortIndex LIMIT 3000"
    )
    fun guideChannels(profileId: Long, group: String?): Flow<List<ContentEntity>>

    @Query(
        "SELECT * FROM contents WHERE profileId = :profileId AND kind = :kind AND addedAt IS NOT NULL " +
            "ORDER BY addedAt DESC LIMIT :limit"
    )
    fun latest(profileId: Long, kind: ContentKind, limit: Int): Flow<List<ContentEntity>>

    @Query(
        "SELECT * FROM contents WHERE id IN (SELECT id FROM contents WHERE profileId = :profileId AND logo IS NOT NULL " +
            "AND (kind = 'MOVIE' OR (kind = 'SERIES' AND streamRef LIKE 'xseries:%')) ORDER BY RANDOM() LIMIT 6)"
    )
    suspend fun randomFeatured(profileId: Long): List<ContentEntity>

    @Query("SELECT * FROM contents WHERE profileId = :profileId AND streamRef IN (:refs)")
    suspend fun byRefs(profileId: Long, refs: List<String>): List<ContentEntity>

    @Query(
        "SELECT * FROM contents WHERE profileId = :profileId AND kind IN ('MOVIE', 'SERIES') " +
            "AND groupTitle IN (:groups) ORDER BY addedAt DESC, sortIndex LIMIT 600"
    )
    suspend fun recommendationCandidates(profileId: Long, groups: List<String>): List<ContentEntity>

    @Query(
        "SELECT * FROM contents WHERE profileId = :profileId AND kind = :kind AND groupTitle = :group " +
            "AND streamRef != :excludeRef ORDER BY addedAt DESC, sortIndex LIMIT 20"
    )
    suspend fun similar(profileId: Long, kind: ContentKind, group: String, excludeRef: String): List<ContentEntity>

    @Query(
        "SELECT * FROM contents WHERE profileId = :profileId AND kind = :kind " +
            "AND name LIKE '%' || :query || '%' AND groupTitle NOT IN (:hidden) ORDER BY sortIndex LIMIT :limit"
    )
    suspend fun search(profileId: Long, kind: ContentKind, query: String, limit: Int, hidden: List<String>): List<ContentEntity>
}

@Dao
interface LibraryDao {
    @Query("SELECT itemKey FROM favorites WHERE profileId = :profileId")
    fun favoriteKeys(profileId: Long): Flow<List<String>>

    @Query("SELECT * FROM favorites WHERE profileId = :profileId ORDER BY createdAt DESC")
    fun favorites(profileId: Long): Flow<List<FavoriteEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addFavorite(favorite: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE profileId = :profileId AND itemKey = :key")
    suspend fun removeFavorite(profileId: Long, key: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveHistory(entry: HistoryEntity)

    @Query("SELECT * FROM history WHERE profileId = :profileId AND itemKey = :key")
    suspend fun history(profileId: Long, key: String): HistoryEntity?

    @Query("SELECT * FROM history WHERE profileId = :profileId AND kind = 'LIVE' ORDER BY updatedAt DESC LIMIT 20")
    fun recentLive(profileId: Long): Flow<List<HistoryEntity>>

    @Query(
        "SELECT * FROM history WHERE profileId = :profileId AND kind != 'LIVE' AND positionMs > 10000 " +
            "AND (durationMs <= 0 OR positionMs < durationMs * 0.95) ORDER BY updatedAt DESC LIMIT 20"
    )
    fun continueWatching(profileId: Long): Flow<List<HistoryEntity>>

    @Query("SELECT * FROM history WHERE profileId = :profileId AND kind = 'EPISODE'")
    fun episodeHistory(profileId: Long): Flow<List<HistoryEntity>>

    @Query("SELECT * FROM history WHERE profileId = :profileId AND itemKey = :key")
    fun observeHistory(profileId: Long, key: String): Flow<HistoryEntity?>

    @Query("SELECT * FROM history WHERE profileId = :profileId AND kind != 'LIVE' ORDER BY updatedAt DESC LIMIT 200")
    fun watched(profileId: Long): Flow<List<HistoryEntity>>

    @Query("SELECT * FROM history WHERE profileId = :profileId AND parentKey IS NOT NULL ORDER BY updatedAt DESC LIMIT 200")
    fun seriesHistory(profileId: Long): Flow<List<HistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun setRating(rating: RatingEntity)

    @Query("DELETE FROM ratings WHERE profileId = :profileId AND itemKey = :key")
    suspend fun clearRating(profileId: Long, key: String)

    @Query("SELECT value FROM ratings WHERE profileId = :profileId AND itemKey = :key")
    fun rating(profileId: Long, key: String): Flow<Int?>

    @Query("SELECT * FROM ratings WHERE profileId = :profileId")
    fun ratings(profileId: Long): Flow<List<RatingEntity>>

    @Query("SELECT * FROM favorites")
    suspend fun allFavorites(): List<FavoriteEntity>

    @Query("SELECT * FROM history")
    suspend fun allHistory(): List<HistoryEntity>

    @Query("SELECT * FROM ratings")
    suspend fun allRatings(): List<RatingEntity>
}

@Dao
interface CustomGroupDao {
    @Query(
        "SELECT g.id AS id, g.name AS name, COUNT(i.itemKey) AS count FROM custom_groups g " +
            "LEFT JOIN custom_group_items i ON i.groupId = g.id WHERE g.profileId = :profileId " +
            "GROUP BY g.id ORDER BY g.createdAt"
    )
    fun observe(profileId: Long): Flow<List<CustomGroupCount>>

    @Insert
    suspend fun insert(group: CustomGroupEntity): Long

    @Query("UPDATE custom_groups SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("DELETE FROM custom_groups WHERE id = :id")
    suspend fun delete(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addItem(item: CustomGroupItemEntity)

    @Query("DELETE FROM custom_group_items WHERE groupId = :groupId AND itemKey = :key")
    suspend fun removeItem(groupId: Long, key: String)

    @Query(
        "SELECT i.groupId FROM custom_group_items i INNER JOIN custom_groups g ON g.id = i.groupId " +
            "WHERE g.profileId = :profileId AND i.itemKey = :key"
    )
    fun groupIdsFor(profileId: Long, key: String): Flow<List<Long>>

    @Query("SELECT * FROM custom_groups WHERE profileId = :profileId AND name = :name LIMIT 1")
    suspend fun findByName(profileId: Long, name: String): CustomGroupEntity?

    @Query("SELECT * FROM custom_groups")
    suspend fun all(): List<CustomGroupEntity>

    @Query("SELECT * FROM custom_group_items")
    suspend fun allItems(): List<CustomGroupItemEntity>
}
