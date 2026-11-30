package com.lynchscreener.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lynchscreener.data.local.entity.SyncHttpCacheEntity

@Dao
interface SyncHttpCacheDao {

    @Upsert
    suspend fun upsert(entry: SyncHttpCacheEntity)

    @Query("SELECT * FROM sync_http_cache WHERE url = :url")
    suspend fun get(url: String): SyncHttpCacheEntity?

    @Query("DELETE FROM sync_http_cache")
    suspend fun clearAll()
}
