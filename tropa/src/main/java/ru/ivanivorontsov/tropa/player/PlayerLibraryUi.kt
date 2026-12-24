package ru.ivanivorontsov.tropa.player

import android.os.Environment
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ivanivorontsov.tropa.ui.LocalTropaColors
import java.io.File

/**
 * Folder and order controls of the player: current folder with a "change" button,
 * the three sort fields and the direction switch. Both choices are remembered.
 */
@Composable
internal fun LibraryControls(light: Boolean) {
    val colors = LocalTropaColors.current
    val folder by PlayerRuntime.folder.collectAsState()
    val sort by PlayerRuntime.sort.collectAsState()
    var picking by remember { mutableStateOf(false) }
    val muted = if (light) Color(0xFFBDBDBD) else colors.secondary
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Папка: " + (folder?.let { File(it).name.ifBlank { it } } ?: "не выбрана"),
            color = muted,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        ScrollChips {
            Chip("Выбрать папку", false) { picking = true }
            SortField.entries.forEach { field ->
                Chip(field.title, sort.field == field) {
                    PlayerRuntime.setSort(if (sort.field == field) sort.toggled() else QueueSort.pick(field))
                }
            }
            Chip(sort.directionTitle + " ⇅", true) { PlayerRuntime.setSort(sort.toggled()) }
        }
    }
    if (picking) FolderPickerDialog { picking = false }
}

private data class FolderView(val dirs: List<File>, val media: List<File>, val readable: Boolean, val exists: Boolean = true)

/** Simple storage browser: open folders, go up, play the media of the shown folder. */
@Composable
internal fun FolderPickerDialog(onDismiss: () -> Unit) {
    val colors = LocalTropaColors.current
    val context = LocalContext.current
    var current by remember { mutableStateOf(File(PlayerRuntime.startFolder())) }
    var loadedFor by remember { mutableStateOf<String?>(null) }
    val sort by PlayerRuntime.sort.collectAsState()
    val changes by LibraryChanges.revision.collectAsState()
    val view by produceState<FolderView?>(null, current, sort, changes) {
        // Keep the previous list while re-reading the same folder, so a refresh
        // does not blink "Читаю…" or drop the scroll position.
        val key = current.absolutePath + "|" + sort.encode()
        if (loadedFor != key) value = null
        loadedFor = key
        value = withContext(Dispatchers.IO) {
            val children = try {
                current.listFiles()
            } catch (_: SecurityException) {
                null
            }
            if (children == null) {
                FolderView(emptyList(), emptyList(), readable = false, exists = current.isDirectory)
            } else {
                FolderView(
                    dirs = children.filter { it.isDirectory && !it.name.startsWith(".") }
                        .sortedBy { it.name.lowercase() },
                    media = PlayerRuntime.mediaIn(current),
                    readable = true,
                )
            }
        }
    }
    val places = remember {
        buildList {
            add("Память" to Environment.getExternalStorageDirectory())
            add("Музыка" to Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC))
            add("Видео" to Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES))
            add("Загрузки" to Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS))
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(colors.canvas).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Папка для плеера", color = colors.text, fontSize = 20.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Закрыть") }
            }
            Text(current.absolutePath, color = colors.secondary, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            ScrollChips {
                places.forEach { (title, dir) -> Chip(title, current == dir) { current = dir } }
            }
            val parent = current.parentFile
            // Read the state once. The LazyColumn below builds its items later, inside
            // a derived state that Compose re-runs as soon as the folder changes. In
            // 1.1.4 that block read the state again with view!!: tapping any folder
            // set it to null for loading and the app crashed with a
            // NullPointerException before the "Читаю…" branch could replace the list.
            val shown = view
            val media = shown?.media.orEmpty()
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (parent != null && parent.canRead()) Chip("↑ Наверх", false) { current = parent }
                if (media.isNotEmpty()) {
                    Chip("Играть эту папку (${media.size})", true) {
                        PlayerRuntime.playFolder(context, current, media)
                        onDismiss()
                    }
                }
            }
            when {
                shown == null -> Text("Читаю…", color = colors.secondary)
                !shown.exists -> Text("Такой папки на телефоне нет. Выберите другую.", color = colors.secondary)
                !shown.readable -> Text(
                    "Нет доступа к этой папке. Разрешите доступ ко всем файлам во вкладке «Файлы» или выберите другую папку.",
                    color = colors.secondary,
                )
                else -> FolderList(shown.dirs, media, onOpen = { current = it })
            }
        }
    }
}

/**
 * Folders and media of one folder. Gets plain immutable lists, so the lazy item
 * builder never touches Compose state that may change while it runs.
 */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.FolderList(
    dirs: List<File>,
    media: List<File>,
    onOpen: (File) -> Unit,
) {
    val colors = LocalTropaColors.current
    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
        items(dirs, key = { "d:" + it.absolutePath }) { dir ->
            Text(
                "📁 " + dir.name,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onOpen(dir) }
                    .padding(horizontal = 8.dp, vertical = 12.dp),
            )
        }
        items(media, key = { "m:" + it.absolutePath }) { file ->
            Text(
                "♪ " + file.name,
                color = colors.secondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
        if (dirs.isEmpty() && media.isEmpty()) {
            item(key = "empty") { Text("Здесь нет папок и медиафайлов", color = colors.secondary, modifier = Modifier.padding(8.dp)) }
        }
    }
}
