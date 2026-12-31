package com.mangavault.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "titles")
data class MangaTitle(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val name: String,
    val siteHost: String,
    val chapterSelector: String? = null,
    val chapterNameSelector: String? = null,
    val imageSelector: String? = null,
    val lastCheckedAt: Long = 0,
    val lastError: String? = null
)

@Entity(tableName = "chapters", primaryKeys = ["titleId", "url"])
data class MangaChapter(
    val titleId: Long,
    val url: String,
    val name: String,
    val orderIndex: Int,
    val discoveredAt: Long = System.currentTimeMillis(),
    val downloaded: Boolean = false,
    val localFolder: String? = null,
    val autoDownloadPending: Boolean = false
)
