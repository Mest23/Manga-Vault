package com.mangavault.app

import android.net.Uri
import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.work.*
import coil.compose.AsyncImage
import com.mangavault.app.data.AppDatabase
import com.mangavault.app.data.MangaChapter
import com.mangavault.app.data.MangaTitle
import com.mangavault.app.worker.CheckUpdatesWorker
import kotlinx.coroutines.launch
import java.net.URI
import java.util.concurrent.TimeUnit

private val Background = Color(0xFF100D18)
private val SurfaceDark = Color(0xFF1D1728)
private val Accent = Color(0xFF9B6BFF)

class MainActivity : ComponentActivity() {
    private fun safeName(value: String) = value.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").take(45)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dao = AppDatabase.get(this).mangaDao()
        val prefs = getSharedPreferences(CheckUpdatesWorker.PREFS, MODE_PRIVATE)
        val work = WorkManager.getInstance(this)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { }.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val periodic = PeriodicWorkRequestBuilder<CheckUpdatesWorker>(6, TimeUnit.HOURS).build()
        work.enqueueUniquePeriodicWork("mangavault_periodic_check", ExistingPeriodicWorkPolicy.KEEP, periodic)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Background, surface = SurfaceDark)) {
                var titles by remember { mutableStateOf(emptyList<MangaTitle>()) }
                var chapters by remember { mutableStateOf(emptyList<MangaChapter>()) }
                var url by remember { mutableStateOf("") }
                var status by remember { mutableStateOf("") }
                var showAdd by remember { mutableStateOf(false) }
                var showRules by remember { mutableStateOf(false) }
                var ruleChapters by remember { mutableStateOf("") }
                var ruleNames by remember { mutableStateOf("") }
                var ruleImages by remember { mutableStateOf("") }
                var selected by remember { mutableStateOf<MangaTitle?>(null) }
                var readerChapter by remember { mutableStateOf<MangaChapter?>(null) }
                var folderUri by remember { mutableStateOf(prefs.getString(CheckUpdatesWorker.KEY_TREE_URI, null)) }
                val downloadWorks by work.getWorkInfosByTagLiveData(CheckUpdatesWorker.TAG_DOWNLOAD).observeAsState(initial = emptyList())
                val activeDownloads = downloadWorks.filter { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
                val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                    if (uri != null) {
                        runCatching { contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
                        prefs.edit().putString(CheckUpdatesWorker.KEY_TREE_URI, uri.toString()).apply()
                        folderUri = uri.toString()
                        status = "Папка хранения выбрана. Новые главы будут загружаться автоматически."
                    }
                }
                LaunchedEffect(Unit) { dao.observeTitles().collect { titles = it } }
                LaunchedEffect(titles) { selected = selected?.let { old -> titles.firstOrNull { it.id == old.id } ?: old } }
                LaunchedEffect(selected?.id) {
                    val id = selected?.id
                    if (id == null) chapters = emptyList() else dao.observeChapters(id).collect { chapters = it }
                }
                Surface(Modifier.fillMaxSize(), color = Background) {
                    Column(Modifier.fillMaxSize().padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.MenuBook, null, tint = Accent, modifier = Modifier.size(32.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text("MangaVault", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                Text("Личная офлайн-библиотека", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                            }
                            if (readerChapter == null && selected == null) IconButton(onClick = { showAdd = true }) { Icon(Icons.Default.Add, "Добавить тайтл", tint = Accent) }
                        }
                        Spacer(Modifier.height(16.dp))
                        activeDownloads.forEach { info ->
                            val chapterName = info.progress.getString("chapter") ?: "Подготовка главы"
                            val current = info.progress.getInt("current", 0)
                            val total = info.progress.getInt("total", 0)
                            val phase = info.progress.getString("phase") ?: "В очереди"
                            Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Download, null, tint = Accent)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Загрузка: $chapterName", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                    }
                                    Text(if (total > 0) "$phase · $current / $total страниц" else phase, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                    if (total > 0) LinearProgressIndicator(progress = current.toFloat() / total.toFloat(), modifier = Modifier.fillMaxWidth())
                                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                        when {
                            readerChapter != null -> {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { readerChapter = null }) { Icon(Icons.Default.ArrowBack, "Назад") }
                                    Text(readerChapter!!.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                }
                                val files = remember(readerChapter?.localFolder, folderUri, selected?.name, readerChapter?.name) {
                                    val chapter = readerChapter
                                    val rootRaw = folderUri
                                    if (chapter == null || rootRaw.isNullOrBlank()) emptyList()
                                    else runCatching {
                                        val root = DocumentFile.fromTreeUri(this@MainActivity, Uri.parse(rootRaw))
                                            ?: error("Папка хранения недоступна")
                                        val savedUri = chapter.localFolder
                                        val folder = savedUri?.let { value ->
                                            root.listFiles().firstOrNull { it.uri.toString() == value }
                                                ?: runCatching { DocumentFile.fromSingleUri(this@MainActivity, Uri.parse(value)) }.getOrNull()
                                        }?.takeIf { it.isDirectory }
                                            ?: root.listFiles().firstOrNull { item ->
                                                item.isDirectory && (item.name == "${safeName(selected?.name.orEmpty())} - ${safeName(chapter.name)}" ||
                                                    item.name?.contains(safeName(chapter.name)) == true)
                                            }
                                        folder?.listFiles()
                                            ?.filter { file ->
                                                file.isFile && (
                                                    file.type?.startsWith("image/") == true ||
                                                    file.name?.substringAfterLast('.', "")?.lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")
                                                )
                                            }
                                            ?.sortedBy { it.name?.lowercase().orEmpty() }
                                            .orEmpty()
                                    }.getOrDefault(emptyList())
                                }
                                if (files.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Не удалось открыть локальные страницы главы.", color = Color.LightGray) }
                                else LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    items(files, key = { it.uri.toString() }) { file ->
                                        AsyncImage(model = file.uri, contentDescription = file.name, modifier = Modifier.fillMaxWidth().wrapContentHeight())
                                    }
                                }
                            }
                            selected != null -> {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { selected = null }) { Icon(Icons.Default.ArrowBack, "Назад") }
                                    Column(Modifier.weight(1f)) {
                                        Text(selected!!.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                        Text(selected!!.siteHost, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                    }
                                    IconButton(onClick = {
                                        lifecycleScope.launch {
                                            val target = selected ?: return@launch
                                            dao.deleteChaptersForTitle(target.id)
                                            dao.deleteTitle(target)
                                            selected = null
                                            status = "Тайтл удалён из библиотеки. Файлы в выбранной папке не удалены."
                                        }
                                    }) { Icon(Icons.Default.Delete, "Удалить тайтл", tint = Color(0xFFFF8B8B)) }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Button(onClick = {
                                        val req = OneTimeWorkRequestBuilder<CheckUpdatesWorker>().setInputData(workDataOf(CheckUpdatesWorker.KEY_TITLE_ID to selected!!.id)).addTag(CheckUpdatesWorker.TAG_DOWNLOAD).build()
                                        work.enqueue(req); status = "Проверка поставлена в очередь"
                                    }) { Text("Проверить") }
                                    OutlinedButton(onClick = { folderPicker.launch(null) }) { Icon(Icons.Default.Folder, null); Spacer(Modifier.width(6.dp)); Text("Папка") }
                                    OutlinedButton(onClick = {
                                        ruleChapters = selected?.chapterSelector.orEmpty()
                                        ruleNames = selected?.chapterNameSelector.orEmpty()
                                        ruleImages = selected?.imageSelector.orEmpty()
                                        showRules = true
                                    }) { Text("Правила сайта") }
                                }
                                Text(if (folderUri == null) "Папка хранения не выбрана: главы будут обнаруживаться, но не скачиваться автоматически." else "Автозагрузка включена", color = if (folderUri == null) Color(0xFFFFC078) else Color(0xFF9BE7B0), style = MaterialTheme.typography.bodySmall)
                                Spacer(Modifier.height(10.dp))
                                if (chapters.isEmpty()) Text("Главы пока не обнаружены. Запустите проверку сайта.", color = Color.LightGray)
                                else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(chapters, key = { it.url }) { chapter ->
                                        Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), modifier = Modifier.fillMaxWidth()) {
                                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(chapter.name, fontWeight = FontWeight.Medium)
                                                    Text(if (chapter.downloaded) "Скачана · офлайн" else "Обнаружена · не скачана", color = if (chapter.downloaded) Color(0xFF9BE7B0) else Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                                }
                                                if (chapter.downloaded) IconButton(onClick = { readerChapter = chapter }) { Icon(Icons.Default.Book, "Читать", tint = Accent) }
                                                else IconButton(onClick = {
                                                    if (folderUri == null) {
                                                        status = "Сначала выберите папку хранения."
                                                    } else {
                                                        val req = OneTimeWorkRequestBuilder<CheckUpdatesWorker>()
                                                            .setInputData(workDataOf(
                                                                CheckUpdatesWorker.KEY_TITLE_ID to selected!!.id,
                                                                CheckUpdatesWorker.KEY_CHAPTER_URL to chapter.url
                                                            )).addTag(CheckUpdatesWorker.TAG_DOWNLOAD).build()
                                                        work.enqueue(req)
                                                        status = "Загрузка главы поставлена в очередь."
                                                    }
                                                }) { Icon(Icons.Default.Download, "Скачать главу", tint = Accent) }
                                            }
                                        }
                                    }
                                }
                            }
                            else -> {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Моя библиотека", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                                    TextButton(onClick = { folderPicker.launch(null) }) { Icon(Icons.Default.Folder, null); Text("Хранилище") }
                                }
                                Text(if (folderUri == null) "Выберите папку, чтобы включить автоматическое скачивание." else "Папка загрузок подключена", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                Spacer(Modifier.height(12.dp))
                                if (titles.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(Icons.Default.MenuBook, null, tint = Accent, modifier = Modifier.size(56.dp))
                                        Text("Библиотека пока пуста", color = Color.LightGray)
                                        Text("Добавьте ссылку на страницу тайтла", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                                        Button(onClick = { showAdd = true }) { Text("Добавить мангу") }
                                    }
                                } else LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    items(titles, key = { it.id }) { title ->
                                        Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().clickable { selected = title }) {
                                            Column(Modifier.padding(15.dp)) {
                                                Text(title.name, fontWeight = FontWeight.SemiBold)
                                                Text(title.siteHost, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                                title.lastError?.let { Text("Ошибка проверки: $it", color = Color(0xFFFF9B9B), style = MaterialTheme.typography.bodySmall) }
                                                if (title.lastCheckedAt > 0) Text("Проверено: " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(title.lastCheckedAt)), color = Color.Gray, style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (status.isNotBlank()) Text(status, color = Accent, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (showRules && selected != null) AlertDialog(
                    onDismissRequest = { showRules = false },
                    title = { Text("Правила сайта") },
                    text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Необязательно. CSS-селекторы помогают сайтам с нестандартной разметкой. Пустое поле использует автоматическое распознавание.", style = MaterialTheme.typography.bodySmall, color = Color.LightGray)
                        OutlinedTextField(value = ruleChapters, onValueChange = { ruleChapters = it }, label = { Text("Селектор элементов глав") }, placeholder = { Text("a.chapter-link") }, singleLine = true)
                        OutlinedTextField(value = ruleNames, onValueChange = { ruleNames = it }, label = { Text("Селектор названия внутри главы") }, placeholder = { Text(".chapter-title") }, singleLine = true)
                        OutlinedTextField(value = ruleImages, onValueChange = { ruleImages = it }, label = { Text("Селектор изображений") }, placeholder = { Text(".reader img") }, singleLine = true)
                    } },
                    confirmButton = { TextButton(onClick = {
                        val target = selected
                        if (target != null) lifecycleScope.launch {
                            dao.updateSiteRules(target.id, ruleChapters.trim().ifBlank { null }, ruleNames.trim().ifBlank { null }, ruleImages.trim().ifBlank { null })
                            status = "Правила сайта сохранены. Запустите проверку для применения."
                            showRules = false
                        }
                    }) { Text("Сохранить") } },
                    dismissButton = { TextButton(onClick = { showRules = false }) { Text("Отмена") } }
                )
                if (showAdd) AlertDialog(
                    onDismissRequest = { showAdd = false }, title = { Text("Добавить мангу") },
                    text = { Column {
                        Text("Вставьте ссылку на страницу тайтла")
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(value = url, onValueChange = { url = it }, singleLine = true, placeholder = { Text("https://example.com/title") })
                        Text("Сайт должен разрешать доступ к странице без обхода ограничений.", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
                    } },
                    confirmButton = { TextButton(onClick = {
                        try {
                            val parsed = URI(url.trim())
                            require(parsed.scheme == "https" || parsed.scheme == "http") { "Нужна ссылка http или https" }
                            val host = parsed.host ?: error("Некорректная ссылка")
                            lifecycleScope.launch {
                                val id = dao.insertTitle(MangaTitle(url = url.trim(), name = host, siteHost = host))
                                val req = OneTimeWorkRequestBuilder<CheckUpdatesWorker>().setInputData(workDataOf(CheckUpdatesWorker.KEY_TITLE_ID to id)).build()
                                work.enqueue(req); status = "Тайтл добавлен. Первая проверка запущена."; url = ""; showAdd = false
                            }
                        } catch (e: Exception) { status = e.message ?: "Некорректная ссылка" }
                    }) { Text("Добавить") } },
                    dismissButton = { TextButton(onClick = { showAdd = false }) { Text("Отмена") } }
                )
            }
        }
    }
}
