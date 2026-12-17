@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package ru.ivanivorontsov.tropa.files

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ivanivorontsov.tropa.BuildConfig
import ru.ivanivorontsov.tropa.R
import ru.ivanivorontsov.tropa.extract.ApkHealth
import ru.ivanivorontsov.tropa.extract.BundleHealth
import ru.ivanivorontsov.tropa.extract.Verdict
import ru.ivanivorontsov.tropa.extract.inspectApk
import ru.ivanivorontsov.tropa.extract.inspectBundle
import ru.ivanivorontsov.tropa.extract.isSplitArchive
import ru.ivanivorontsov.tropa.install.Installer
import ru.ivanivorontsov.tropa.ui.Kind
import ru.ivanivorontsov.tropa.ui.LocalTropaColors
import ru.ivanivorontsov.tropa.ui.formatSize
import ru.ivanivorontsov.tropa.ui.formatWhen
import ru.ivanivorontsov.tropa.ui.kindOf
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

@Composable
fun FilesScreen(vm: FilesViewModel, onPlaying: () -> Unit) {
    val context = LocalContext.current
    val colors = LocalTropaColors.current
    val access by vm.access.collectAsState()
    val places by vm.places.collectAsState()
    val browse by vm.browse.collectAsState()
    val listing by vm.listing.collectAsState()
    val selection by vm.selection.collectAsState()
    val transfer by vm.transfer.collectAsState()
    val query by vm.query.collectAsState()
    val deep by vm.deep.collectAsState()
    val hidden by vm.showHidden.collectAsState()
    val busy by vm.busy.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    var newFolder by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<File?>(null) }
    var pendingDelete by remember { mutableStateOf<List<File>?>(null) }
    var viewer by remember { mutableStateOf<File?>(null) }
    var apk by remember { mutableStateOf<File?>(null) }
    var assembler by remember { mutableStateOf<List<File>?>(null) }
    var assemblerTitle by remember { mutableStateOf("") }
    val legacy = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.refreshAccess()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.refreshAccess()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    fun requestAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            )
            try {
                context.startActivity(intent)
            } catch (_: Exception) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            legacy.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (browse is Browse.Folder || selection.isNotEmpty()) {
                IconButton(onClick = vm::back) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад", tint = colors.text)
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(
                    when (val place = browse) {
                        Browse.Home -> if (selection.isEmpty()) "Тропа" else "Выбрано ${selection.size}"
                        is Browse.Folder -> if (selection.isEmpty()) place.current.name.ifBlank { place.rootTitle } else "Выбрано ${selection.size}"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val folder = browse as? Browse.Folder
                if (folder != null && selection.isEmpty()) {
                    Text(folder.current.absolutePath, color = colors.secondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Меню", tint = colors.text)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(if (hidden) "Скрыть служебные" else "Показать скрытые") }, onClick = { vm.toggleHidden(); menu = false })
                    DropdownMenuItem(text = { Text("По имени") }, onClick = { vm.setSort(Sort.NAME); menu = false })
                    DropdownMenuItem(text = { Text("По дате") }, onClick = { vm.setSort(Sort.DATE); menu = false })
                    DropdownMenuItem(text = { Text("По размеру") }, onClick = { vm.setSort(Sort.SIZE); menu = false })
                    DropdownMenuItem(text = { Text("По типу") }, onClick = { vm.setSort(Sort.TYPE); menu = false })
                    if (browse is Browse.Folder) {
                        val current = (browse as Browse.Folder).current
                        DropdownMenuItem(text = { Text("Сборщик") }, onClick = {
                            assemblerTitle = current.name.ifBlank { "Папка" }
                            assembler = listOf(current)
                            menu = false
                        })
                        DropdownMenuItem(text = { Text("Новая папка") }, onClick = { newFolder = true; menu = false })
                        DropdownMenuItem(text = { Text("Выбрать всё") }, onClick = { vm.selectAll(listing.entries); menu = false })
                    }
                    DropdownMenuItem(text = { Text("О приложении") }, onClick = { about = true; menu = false })
                }
            }
        }
        if (!access) {
            PermissionGate(onRequest = ::requestAccess)
            } else if (browse is Browse.Home) {
            Home(places, Modifier.weight(1f)) { vm.openPlace(it) }
        } else {
            val folder = browse as Browse.Folder
            OutlinedTextField(
                value = query,
                onValueChange = vm::setQuery,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                singleLine = true,
                placeholder = { Text("Поиск") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = if (query.isNotEmpty()) {
                    { IconButton(onClick = { vm.setQuery("") }) { Icon(Icons.Filled.Close, contentDescription = "Очистить") } }
                } else {
                    null
                },
            )
            if (query.isNotBlank()) {
                TextButton(onClick = vm::toggleDeep) {
                    Text(if (deep) "Искать только здесь" else "Искать и во вложенных папках")
                }
            }
            Crumbs(folder) { vm.openCrumb(it) }
            if (listing.searching) {
                CircularProgressIndicator(Modifier.padding(24.dp).align(Alignment.CenterHorizontally), color = colors.text, strokeWidth = 2.dp)
            }
            if (listing.unreadable) {
                Text("Папка не читается", color = colors.secondary, modifier = Modifier.padding(20.dp))
            }
            LazyColumn(Modifier.weight(1f)) {
                items(listing.entries, key = { it.file.absolutePath }) { entry ->
                    val selected = entry.file.absolutePath in selection
                    FileRow(entry, selected, onClick = {
                        if (selection.isNotEmpty()) vm.toggleSelected(entry.file)
                        else if (entry.file.extension.equals("zip", ignoreCase = true)) {
                            assemblerTitle = entry.file.name
                            assembler = listOf(entry.file)
                        } else if (entry.kind == Kind.OTHER) openWith(context, entry.file)
                        else openEntry(entry.file, vm, onPlaying, { viewer = it }, { apk = it })
                    }, onLongClick = { vm.toggleSelected(entry.file) })
                }
            }
            if (listing.truncated) {
                Text("Показаны первые 400 совпадений", color = colors.muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
            if (selection.isNotEmpty()) {
                SelectionBar(
                    onCopy = { vm.startTransfer(TransferMode.COPY) },
                    onMove = { vm.startTransfer(TransferMode.MOVE) },
                    onDelete = { pendingDelete = vm.selectedFiles() },
                    onQueue = { vm.enqueue(vm.selectedFiles()) },
                    onRename = { rename = vm.selectedFiles().singleOrNull() },
                    onShare = { shareFiles(context, vm.selectedFiles()) },
                    onAssemble = vm.selectedFiles().filter { canAssemble(it) }.let { chosen ->
                        if (chosen.isEmpty()) {
                            null
                        } else {
                            {
                                assemblerTitle = "Выбранное"
                                assembler = chosen
                            }
                        }
                    },
                )
            } else if (transfer != null) {
                TextButton(onClick = vm::paste, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text(if (transfer?.mode == TransferMode.COPY) "Вставить ${transfer?.files?.size ?: 0}" else "Перенести сюда")
                }
            }
        }
    }
    if (busy != null) {
        AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text(busy ?: "") }, text = { Text("Подождите") })
    }
    if (about) AboutDialog { about = false }
    if (newFolder) NameDialog("Новая папка", "") { name ->
        newFolder = false
        if (name != null && acceptable(name)) vm.createFolder(name)
    }
    rename?.let { file ->
        NameDialog("Переименовать", file.name) { name ->
            rename = null
            if (name != null && acceptable(name)) vm.rename(file, name)
        }
    }
    pendingDelete?.let { files ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Удалить ${files.size}?") },
            text = { Text("Это нельзя отменить.") },
            confirmButton = { TextButton(onClick = { vm.delete(files); pendingDelete = null }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Отмена") } },
        )
    }
    viewer?.let { file ->
        if (kindOf(file) == Kind.IMAGE) ImageViewer(file) { viewer = null }
        else TextViewer(file) { viewer = null }
    }
    apk?.let { file ->
        ApkSheet(file, onDismiss = { apk = null }, onAssemble = { chosen, name ->
            apk = null
            assemblerTitle = name
            assembler = chosen
        })
    }
    assembler?.let { sources ->
        AssemblerScreen(sources, assemblerTitle) { assembler = null }
    }
}

private fun openEntry(
    file: File,
    vm: FilesViewModel,
    onPlaying: () -> Unit,
    onView: (File) -> Unit,
    onApk: (File) -> Unit,
) {
    when (kindOf(file)) {
        Kind.DIR -> vm.openDirectory(file)
        Kind.AUDIO, Kind.VIDEO -> {
            vm.play(file)
            onPlaying()
        }
        Kind.IMAGE, Kind.TEXT -> onView(file)
        Kind.APK -> onApk(file)
        Kind.OTHER -> Unit
    }
}

@Composable
private fun PermissionGate(onRequest: () -> Unit) {
    val colors = LocalTropaColors.current
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Нужен доступ к файлам", style = MaterialTheme.typography.headlineLarge, color = colors.text)
        Text(
            "Тропа — проводник. Чтобы открывать папки и сохранять APK туда, куда вы укажете, нужен доступ ко всем файлам. Список приложений и сами файлы никуда не отправляются.",
            color = colors.secondary,
        )
        TextButton(onClick = onRequest) { Text("Разрешить") }
    }
}

@Composable
private fun Home(places: List<Place>, modifier: Modifier, onOpen: (Place) -> Unit) {
    val colors = LocalTropaColors.current
    LazyColumn(modifier.padding(horizontal = 16.dp)) {
        item {
            Text("Папки", color = colors.secondary, modifier = Modifier.padding(bottom = 12.dp))
        }
        items(places, key = { it.file.absolutePath + it.title }) { place ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.surface)
                    .clickable { onOpen(place) }
                    .padding(16.dp),
            ) {
                Text(place.title, color = colors.text)
                if (place.total > 0) {
                    Text("${formatSize(place.free)} свободно", color = colors.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                    LinearProgressIndicator(
                        progress = { ((place.total - place.free).toFloat() / place.total.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        color = colors.text,
                        trackColor = colors.border,
                    )
                }
            }
        }
    }
}

@Composable
private fun Crumbs(folder: Browse.Folder, onOpen: (File) -> Unit) {
    val colors = LocalTropaColors.current
    val crumbs = remember(folder.current, folder.root) { crumbFiles(folder) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        crumbs.forEach { file ->
            val title = if (file.path == folder.root.path) folder.rootTitle else file.name
            Text(
                title,
                color = if (file.path == folder.current.path) colors.text else colors.secondary,
                modifier = Modifier.clickable { onOpen(file) }.padding(horizontal = 6.dp, vertical = 8.dp),
                fontSize = 13.sp,
            )
            if (file.path != folder.current.path) Text("/", color = colors.muted, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun FileRow(entry: Entry, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val colors = LocalTropaColors.current
    val context = LocalContext.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .background(if (selected) colors.elevated else colors.canvas)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(colors.elevated),
            contentAlignment = Alignment.Center,
        ) {
            if (entry.kind == Kind.IMAGE) {
                AsyncImage(
                    model = ImageRequest.Builder(context).data(entry.file).size(128).build(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else if (entry.directory) {
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_folder), contentDescription = null, tint = colors.text)
            } else {
                Text(entry.file.extension.take(4).uppercase().ifBlank { "•" }, color = colors.secondary, fontSize = 10.sp)
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(entry.file.name, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val meta = if (entry.directory) "папка" else "${formatSize(entry.size)} · ${formatWhen(entry.modified)}"
            Text(meta, color = colors.secondary, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
private fun SelectionBar(
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    onQueue: () -> Unit,
    onRename: () -> Unit,
    onShare: () -> Unit,
    onAssemble: (() -> Unit)?,
) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        if (onAssemble != null) TextButton(onClick = onAssemble) { Text("Собрать") }
        TextButton(onClick = onCopy) { Text("Копировать") }
        TextButton(onClick = onMove) { Text("Перенести") }
        TextButton(onClick = onQueue) { Text("В очередь") }
        TextButton(onClick = onRename) { Text("Имя") }
        TextButton(onClick = onShare) { Text("Поделиться") }
        TextButton(onClick = onDelete) { Text("Удалить") }
    }
}

@Composable
private fun ApkSheet(file: File, onDismiss: () -> Unit, onAssemble: (List<File>, String) -> Unit) {
    val colors = LocalTropaColors.current
    val context = LocalContext.current
    var apkHealth by remember(file) { mutableStateOf<ApkHealth?>(null) }
    var bundleHealth by remember(file) { mutableStateOf<BundleHealth?>(null) }
    LaunchedEffect(file) {
        withContext(Dispatchers.IO) {
            val ext = file.extension.lowercase()
            if (ext == "apks" || ext == "xapk") bundleHealth = inspectBundle(file) else apkHealth = inspectApk(file)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = colors.surface) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(file.name, color = colors.text, style = MaterialTheme.typography.titleLarge)
            Text(formatSize(file.length()), color = colors.secondary, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
            val health = apkHealth
            val bundle = bundleHealth
            val detail = health?.detail ?: bundle?.message ?: "Проверяю подпись…"
            val bad = health?.verdict == Verdict.SIGNATURE_BROKEN || health?.verdict == Verdict.NEEDS_SPLITS ||
                health?.verdict == Verdict.SPLIT_PIECE || health?.verdict == Verdict.UNREADABLE || bundle?.ok == false
            Text(detail, color = if (bad) colors.warning else colors.text)
            if (health?.verdict == Verdict.WHOLE || bundle?.ok == true) {
                TextButton(onClick = { Installer.install(context, file); onDismiss() }) { Text("Установить") }
            } else if (health != null || bundle != null) {
                TextButton(onClick = { Installer.install(context, file, force = true); onDismiss() }) { Text("Всё равно попробовать") }
            }
            TextButton(onClick = {
                val folder = file.parentFile
                if (isSplitArchive(file) || folder == null) onAssemble(listOf(file), file.name)
                else onAssemble(listOf(folder), folder.name.ifBlank { "Папка" })
            }) { Text("Сборщик") }
            TextButton(onClick = { shareFiles(context, listOf(file)) }) { Text("Поделиться") }
            TextButton(onClick = onDismiss) { Text("Закрыть") }
        }
    }
}

@Composable
private fun AboutDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Тропа ${BuildConfig.VERSION_NAME}") },
        text = {
            Text("Проводник, сохранение целых APK и плеер. Сети нет. Код: github.com/ivanivorontsov-sudo/anti-pain. Media3, apksig и Coil — Apache-2.0. Само приложение — AGPL-3.0.")
        },
        confirmButton = {
            TextButton(onClick = {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/ivanivorontsov-sudo/anti-pain"))
                runCatching { context.startActivity(intent) }
                onDismiss()
            }) { Text("Исходники") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

@Composable
private fun NameDialog(title: String, initial: String, onDone: (String?) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text(title) },
        text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onDone(text.trim()) }) { Text("Готово") } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Отмена") } },
    )
}

@Composable
private fun ImageViewer(file: File, onDismiss: () -> Unit) {
    val colors = LocalTropaColors.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(colors.canvas)) {
            AsyncImage(model = file, contentDescription = file.name, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd)) { Text("Закрыть") }
        }
    }
}

@Composable
private fun TextViewer(file: File, onDismiss: () -> Unit) {
    val colors = LocalTropaColors.current
    var text by remember(file) { mutableStateOf("Читаю…") }
    LaunchedEffect(file) {
        // An unreadable file (no access, deleted, a FIFO) threw IOException here and crashed Тропа.
        text = withContext(Dispatchers.IO) {
            try {
                readSmart(file)
            } catch (error: Exception) {
                "Файл не читается: ${error.message ?: error.javaClass.simpleName}"
            }
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(colors.canvas)) {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
            Text(text, color = colors.text, modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp), fontSize = 13.sp)
        }
    }
}

private fun crumbFiles(folder: Browse.Folder): List<File> {
    val list = mutableListOf<File>()
    var file: File? = folder.current
    while (file != null) {
        list += file
        if (file.path == folder.root.path) break
        file = file.parentFile
    }
    return list.asReversed()
}

private fun canAssemble(file: File): Boolean {
    if (file.isDirectory) return true
    val ext = file.extension.lowercase()
    return ext == "apk" || ext == "apks" || ext == "xapk" || ext == "zip"
}

private fun acceptable(name: String): Boolean {
    return name.isNotBlank() && !name.contains('/') && !name.contains('\\') && name != "." && name != ".."
}

private fun readSmart(file: File): String {
    val limit = 256 * 1024
    val bytes = ByteArrayOutputStream()
    FileInputStream(file).use { input ->
        val buffer = ByteArray(8192)
        var left = limit
        while (left > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, left))
            if (read < 0) break
            bytes.write(buffer, 0, read)
            left -= read
        }
    }
    val data = bytes.toByteArray()
    val decoder = Charset.forName("UTF-8").newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    val text = try {
        decoder.decode(ByteBuffer.wrap(data)).toString()
    } catch (_: CharacterCodingException) {
        String(data, Charset.forName("windows-1251"))
    }
    return if (file.length() > limit) text + "\n\n… показаны первые 256 КБ" else text
}
