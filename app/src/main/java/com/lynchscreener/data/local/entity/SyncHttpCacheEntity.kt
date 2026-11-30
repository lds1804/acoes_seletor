package com.lynchscreener.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Conditional HTTP cache validators (`ETag` / `Last-Modified`) for CVM ZIP archives
 * and SEC EDGAR companyfacts JSON endpoints so unchanged resources return HTTP 304.
 */
@Entity(tableName = "sync_http_cache")
data class SyncHttpCacheEntity(
    @PrimaryKey val url: String,
    val etag: String? = null,
    val lastModified: String? = null,
    val checkedAt: Long,
)
