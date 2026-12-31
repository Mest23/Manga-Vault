package com.mangavault.app.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.Data
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.mangavault.app.data.AppDatabase
import com.mangavault.app.data.MangaChapter
import com.mangavault.app.network.ChapterDownloader
import com.mangavault.app.network.SiteScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class CheckUpdatesWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork() = withContext(Dispatchers.IO) {
        val dao = AppDatabase.get(applicationContext).mangaDao()
        val id = inputData.getLong(KEY_TITLE_ID, -1)
        val onlyChapterUrl = inputData.getString(KEY_CHAPTER_URL)
        val titles = if (id >= 0) listOfNotNull(dao.getTitle(id)) else dao.getAllTitles()
        var downloadedCount = 0
        var hadError = false
        setForeground(foregroundInfo("Подготовка загрузки", 0, 0))

        titles.forEach { title ->
            try {
                var displayTitle = title.name
                if (onlyChapterUrl == null) {
                    val result = SiteScanner().scan(title.url, title.chapterSelector, title.chapterNameSelector)
                    displayTitle = result.title
                    val existing = dao.getChapters(title.id).mapTo(mutableSetOf()) { it.url }
                    // First scan establishes a baseline; old chapters are not bulk-downloaded.
                    val isInitialScan = existing.isEmpty()
                    val discovered = result.chapters.map { found ->
                        val isNew = !isInitialScan && found.url !in existing
                        MangaChapter(title.id, found.url, found.title, found.order, autoDownloadPending = isNew)
                    }
                    dao.insertChapters(discovered)
                    if (!isInitialScan) {
                    }
                    dao.updateCheck(title.id, result.title, System.currentTimeMillis(), null)
                }
                val folder = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TREE_URI, null)
                if (folder != null) {
                    val rootUri = Uri.parse(folder)
                    val pending = dao.getChapters(title.id).filter { chapter ->
                        !chapter.downloaded && if (onlyChapterUrl != null) chapter.url == onlyChapterUrl else chapter.autoDownloadPending
                    }
                    pending.forEach { chapter ->
                        try {
                            setProgress(workDataOf("chapter" to chapter.name, "current" to 0, "total" to 0, "phase" to "Загрузка страницы главы"))
                            val savedFolder = ChapterDownloader(applicationContext).downloadImages(
                                chapter.url, rootUri,
                                "${safe(displayTitle)} - ${safe(chapter.name)}",
                                title.imageSelector
                            ) { current, total ->
                                val phase = if (current >= total && total > 0) "Сохранение главы" else "Загрузка страниц"
                                setProgressAsync(workDataOf("chapter" to chapter.name, "current" to current, "total" to total, "phase" to phase))
                                setForegroundAsync(foregroundInfo(chapter.name, current, total))
                            }
                            dao.markDownloaded(title.id, chapter.url, savedFolder.toString())
                            downloadedCount++
                            dao.updateCheck(title.id, displayTitle, System.currentTimeMillis(), null)
                        } catch (e: Exception) {
                            hadError = true
                            val reason = e.message?.take(220) ?: e.javaClass.simpleName
                            dao.updateCheck(
                                title.id,
                                displayTitle,
                                System.currentTimeMillis(),
                                "Не удалось скачать «${chapter.name}»: $reason"
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                hadError = true
                dao.updateCheck(title.id, title.name, System.currentTimeMillis(), e.message ?: "Ошибка проверки")
            }
        }
        if (downloadedCount > 0) notifyDownloaded(downloadedCount)
        if (hadError) Result.retry() else Result.success()
    }

    private fun notifyDownloaded(count: Int) {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "mangavault_updates"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(channelId, "Обновления манги", NotificationManager.IMPORTANCE_DEFAULT))
        }
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("MangaVault: новые главы загружены")
            .setContentText("Скачано глав: $count")
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun foregroundInfo(chapter: String, current: Int, total: Int): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = "mangavault_downloads"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(channelId, "Загрузка глав", NotificationManager.IMPORTANCE_LOW))
        }
        val builder = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("MangaVault · загрузка")
            .setContentText(if (total > 0) "$chapter · $current из $total страниц" else chapter)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (total > 0) builder.setProgress(total, current.coerceIn(0, total), false)
        else builder.setProgress(0, 0, true)
        return ForegroundInfo(NOTIFICATION_PROGRESS_ID, builder.build())
    }

    private fun safe(s: String) = s.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").take(45)

    companion object {
        const val KEY_TITLE_ID = "title_id"
        const val KEY_CHAPTER_URL = "chapter_url"
        const val PREFS = "mangavault_settings"
        const val KEY_TREE_URI = "download_tree_uri"
        const val TAG_DOWNLOAD = "mangavault_download"
        private const val NOTIFICATION_PROGRESS_ID = 4103
        private const val NOTIFICATION_ID = 4102
    }
}
