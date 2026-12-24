package ru.ivanivorontsov.tropa.files

import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ru.ivanivorontsov.tropa.player.LibraryChanges
import ru.ivanivorontsov.tropa.player.PlayerRuntime
import ru.ivanivorontsov.tropa.ui.Kind
import ru.ivanivorontsov.tropa.ui.UiBus
import ru.ivanivorontsov.tropa.ui.kindOf
import java.io.File
import java.nio.file.Files

enum class Sort { NAME, SIZE, DATE, TYPE }

data class Place(val title: String, val file: File, val free: Long, val total: Long)

sealed interface Browse {
    data object Home : Browse
    data class Folder(val root: File, val rootTitle: String, val current: File) : Browse
}

data class Entry(
    val file: File,
    val directory: Boolean,
    val size: Long,
    val modified: Long,
    val kind: Kind,
)

data class Listing(
    val entries: List<Entry>,
    val unreadable: Boolean,
    val truncated: Boolean,
    val searching: Boolean,
)

class FilesViewModel(app: Application) : AndroidViewModel(app) {
    val browse = MutableStateFlow<Browse>(Browse.Home)
    val sort = MutableStateFlow(readSort())
    val showHidden = MutableStateFlow(prefs().getBoolean("hidden", false))
    val query = MutableStateFlow("")
    val deep = MutableStateFlow(false)
    val selection = MutableStateFlow<Set<String>>(emptySet())
    val transfer = MutableStateFlow<Transfer?>(null)
    val access = MutableStateFlow(false)
    val places = MutableStateFlow<List<Place>>(emptyList())
    val busy = MutableStateFlow<String?>(null)
    private val generation = MutableStateFlow(0)

    val listing: StateFlow<Listing> = combine(
        combine(browse, sort, showHidden) { browse, sort, hidden -> Triple(browse, sort, hidden) },
        combine(query, deep, generation) { text, deep, generation -> Triple(text, deep, generation) },
    ) { left, right ->
        FolderQuery(left.first, left.second, left.third, right.first, right.second, right.third)
    }.flatMapLatest { query ->
        flow {
            val folder = query.browse as? Browse.Folder
            if (folder == null) {
                emit(Listing(emptyList(), false, false, false))
                return@flow
            }
            val searching = query.deep && query.text.trim().length >= 2
            if (searching) emit(Listing(emptyList(), false, false, true))
            emit(load(folder.current, query.sort, query.hidden, query.text, query.deep))
        }.flowOn(Dispatchers.IO)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Listing(emptyList(), false, false, false))

    init {
        refreshAccess()
    }

    fun refreshAccess() {
        access.value = hasAllFiles()
        places.value = if (access.value) loadPlaces() else emptyList()
    }

    fun openPlace(place: Place) {
        selection.value = emptySet()
        query.value = ""
        browse.value = Browse.Folder(place.file, place.title, place.file)
    }

    fun openDirectory(file: File) {
        val folder = browse.value as? Browse.Folder ?: return
        selection.value = emptySet()
        browse.value = folder.copy(current = file)
    }

    fun openCrumb(file: File) {
        val folder = browse.value as? Browse.Folder ?: return
        selection.value = emptySet()
        browse.value = folder.copy(current = file)
    }

    fun back() {
        if (selection.value.isNotEmpty()) {
            selection.value = emptySet()
            return
        }
        val folder = browse.value as? Browse.Folder ?: return
        if (folder.current.path == folder.root.path) {
            browse.value = Browse.Home
            query.value = ""
        } else {
            browse.value = folder.copy(current = folder.current.parentFile ?: folder.root)
        }
    }

    fun canBack(): Boolean = selection.value.isNotEmpty() || browse.value is Browse.Folder

    fun setQuery(value: String) {
        query.value = value
    }

    fun toggleDeep() {
        deep.value = !deep.value
    }

    fun setSort(value: Sort) {
        sort.value = value
        prefs().edit().putString("sort", value.name).apply()
    }

    fun toggleHidden() {
        showHidden.value = !showHidden.value
        prefs().edit().putBoolean("hidden", showHidden.value).apply()
    }

    fun toggleSelected(file: File) {
        val path = file.absolutePath
        val current = selection.value
        selection.value = if (path in current) current - path else current + path
    }

    fun selectAll(entries: List<Entry>) {
        selection.value = entries.map { it.file.absolutePath }.toSet()
    }

    fun selectedFiles(): List<File> = selection.value.map { File(it) }.filter { it.exists() }

    fun startTransfer(mode: TransferMode) {
        val files = selectedFiles()
        if (files.isEmpty()) return
        transfer.value = Transfer(files, mode)
        selection.value = emptySet()
        UiBus.messages.tryEmit(if (mode == TransferMode.COPY) "Откройте папку и нажмите «Вставить»" else "Откройте папку и нажмите «Перенести»")
    }

    fun paste() {
        val pending = transfer.value ?: return
        val folder = browse.value as? Browse.Folder ?: return
        viewModelScope.launch {
            busy.value = if (pending.mode == TransferMode.COPY) "Копирую" else "Переношу"
            try {
                kotlinx.coroutines.withContext(Dispatchers.IO) { transferFiles(pending, folder.current) }
                transfer.value = null
                refresh()
                LibraryChanges.bump()
                UiBus.messages.tryEmit("Готово")
            } catch (error: Exception) {
                UiBus.messages.tryEmit(error.message ?: "Не получилось")
            } finally {
                busy.value = null
            }
        }
    }

    fun delete(files: List<File>) {
        viewModelScope.launch {
            busy.value = "Удаляю"
            try {
                kotlinx.coroutines.withContext(Dispatchers.IO) { files.forEach { deleteTree(it) } }
                selection.value = emptySet()
                refresh()
                LibraryChanges.bump()
            } catch (error: Exception) {
                UiBus.messages.tryEmit(error.message ?: "Не удалось удалить")
            } finally {
                busy.value = null
            }
        }
    }

    fun createFolder(name: String) {
        val folder = browse.value as? Browse.Folder ?: return
        val target = File(folder.current, name.trim())
        if (target.exists() || !target.mkdir()) {
            UiBus.messages.tryEmit("Не удалось создать папку")
        } else {
            refresh()
        }
    }

    fun rename(file: File, name: String) {
        val target = File(file.parentFile, name.trim())
        if (target.exists() || !file.renameTo(target)) {
            UiBus.messages.tryEmit("Не удалось переименовать")
        } else {
            selection.value = emptySet()
            refresh()
            LibraryChanges.bump()
        }
    }

    fun play(file: File) {
        val hidden = showHidden.value
        viewModelScope.launch {
            // Listing a big folder on the main thread froze the UI (ANR) before playback started.
            val group = kotlinx.coroutines.withContext(Dispatchers.IO) {
                // The queue follows the order chosen in the player (date, name or size).
                PlayerRuntime.sortFiles(ru.ivanivorontsov.tropa.ui.playableSiblings(file, hidden))
            }
            file.parentFile?.let { PlayerRuntime.rememberFolder(it) }
            val index = group.indexOfFirst { it.absolutePath == file.absolutePath }.coerceAtLeast(0)
            PlayerRuntime.play(getApplication(), group, index)
        }
    }

    fun enqueue(files: List<File>) {
        PlayerRuntime.enqueue(getApplication(), files)
        selection.value = emptySet()
        UiBus.messages.tryEmit("Добавлено в очередь")
    }

    fun currentDirectory(): File? = (browse.value as? Browse.Folder)?.current
        ?: places.value.firstOrNull { it.title == "Загрузки" }?.file
        ?: Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    fun refresh() {
        generation.value += 1
    }

    private fun load(dir: File, sort: Sort, hidden: Boolean, text: String, deep: Boolean): Listing {
        if (!dir.isDirectory) return Listing(emptyList(), true, false, false)
        val needle = text.trim()
        val deepSearch = deep && needle.length >= 2
        val found = if (deepSearch) {
            search(dir, needle, hidden)
        } else {
            val children = dir.listFiles() ?: return Listing(emptyList(), true, false, false)
            children.filter { child ->
                (hidden || !child.name.startsWith(".")) &&
                    (needle.isEmpty() || child.name.contains(needle, ignoreCase = true))
            }.toList() to false
        }
        val entries = found.first.map { file ->
            Entry(
                file = file,
                directory = file.isDirectory,
                size = if (file.isDirectory) 0L else file.length(),
                modified = file.lastModified(),
                kind = kindOf(file),
            )
        }.sortedWith(comparator(sort))
        return Listing(entries, false, found.second, false)
    }

    private fun search(root: File, needle: String, hidden: Boolean): Pair<List<File>, Boolean> {
        val query = needle.lowercase()
        val out = mutableListOf<File>()
        val stack = ArrayDeque<File>()
        stack.add(root)
        var walked = 0
        var truncated = false
        while (stack.isNotEmpty() && out.size < 400 && walked < 20_000) {
            val dir = stack.removeFirst()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                walked++
                if (!hidden && child.name.startsWith(".")) continue
                if (child.name.lowercase().contains(query)) out += child
                if (child.isDirectory && !isLink(child)) stack.add(child)
                if (out.size >= 400 || walked >= 20_000) {
                    truncated = true
                    break
                }
            }
        }
        return out to truncated
    }

    private fun comparator(sort: Sort): Comparator<Entry> {
        val key = when (sort) {
            Sort.NAME -> compareBy { it.file.name.lowercase() }
            Sort.SIZE -> compareByDescending { it.size }
            Sort.DATE -> compareByDescending { it.modified }
            Sort.TYPE -> compareBy<Entry> { if (it.directory) "" else it.file.extension.lowercase() }
                .thenBy { it.file.name.lowercase() }
        }
        return compareBy<Entry> { !it.directory }.then(key)
    }

    @Suppress("DEPRECATION")
    private fun loadPlaces(): List<Place> {
        val list = mutableListOf<Place>()
        fun add(title: String, file: File?) {
            if (file == null) return
            if (list.any { it.file.absolutePath == file.absolutePath }) return
            val (free, total) = usage(file)
            list += Place(title, file, free, total)
        }
        val primary = Environment.getExternalStorageDirectory()
        add("Память телефона", primary)
        add("Загрузки", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS))
        add("Музыка", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC))
        add("Видео", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES))
        add("Изображения", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES))
        if (Build.VERSION.SDK_INT >= 30) {
            val manager = getApplication<Application>().getSystemService(StorageManager::class.java)
            for (volume in manager.storageVolumes) {
                val dir = volume.directory ?: continue
                if (dir.absolutePath == primary?.absolutePath) continue
                add(volume.getDescription(getApplication()) ?: "Диск", dir)
            }
        }
        return list
    }

    private fun usage(file: File): Pair<Long, Long> {
        return try {
            val stat = StatFs(file.absolutePath)
            stat.availableBytes to stat.totalBytes
        } catch (_: Exception) {
            0L to 0L
        }
    }

    private fun hasAllFiles(): Boolean {
        val context = getApplication<Application>()
        return if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            val read = ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.READ_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
            val write = Build.VERSION.SDK_INT > 28 || ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
            read && write
        }
    }

    private fun isLink(file: File): Boolean = try {
        Files.isSymbolicLink(file.toPath())
    } catch (_: Exception) {
        false
    }

    private fun readSort(): Sort {
        return runCatching { Sort.valueOf(prefs().getString("sort", Sort.NAME.name) ?: Sort.NAME.name) }
            .getOrDefault(Sort.NAME)
    }

    private fun prefs() = getApplication<Application>().getSharedPreferences(PlayerRuntime.PREFS, Application.MODE_PRIVATE)

    private data class FolderQuery(
        val browse: Browse,
        val sort: Sort,
        val hidden: Boolean,
        val text: String,
        val deep: Boolean,
        val generation: Int,
    )
}
