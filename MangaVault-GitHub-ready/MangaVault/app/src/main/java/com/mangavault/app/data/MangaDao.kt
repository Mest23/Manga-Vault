package com.mangavault.app.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface MangaDao {
    @Query("SELECT * FROM titles ORDER BY name COLLATE NOCASE") fun observeTitles(): Flow<List<MangaTitle>>
    @Query("SELECT * FROM titles WHERE id = :id LIMIT 1") suspend fun getTitle(id: Long): MangaTitle?
    @Query("SELECT * FROM titles ORDER BY name COLLATE NOCASE") suspend fun getAllTitles(): List<MangaTitle>
    @Insert suspend fun insertTitle(title: MangaTitle): Long
    @Delete suspend fun deleteTitle(title: MangaTitle)
    @Query("DELETE FROM chapters WHERE titleId=:id") suspend fun deleteChaptersForTitle(id: Long)
    @Query("UPDATE titles SET name=:name, lastCheckedAt=:time, lastError=:error WHERE id=:id") suspend fun updateCheck(id: Long, name: String, time: Long, error: String?)
    @Query("UPDATE titles SET chapterSelector=:chapterSelector, chapterNameSelector=:nameSelector, imageSelector=:imageSelector WHERE id=:id") suspend fun updateSiteRules(id: Long, chapterSelector: String?, nameSelector: String?, imageSelector: String?)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertChapters(chapters: List<MangaChapter>)
    @Query("SELECT * FROM chapters WHERE titleId=:id ORDER BY orderIndex DESC, discoveredAt DESC") fun observeChapters(id: Long): Flow<List<MangaChapter>>
    @Query("SELECT * FROM chapters WHERE titleId=:id ORDER BY orderIndex DESC, discoveredAt DESC") suspend fun getChapters(id: Long): List<MangaChapter>
    @Query("UPDATE chapters SET downloaded=1, localFolder=:folder, autoDownloadPending=0 WHERE titleId=:titleId AND url=:url") suspend fun markDownloaded(titleId: Long, url: String, folder: String)
}
