@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package ru.ivanivorontsov.tropa.apps

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ivanivorontsov.tropa.files.FilesViewModel
import ru.ivanivorontsov.tropa.install.Installer
import ru.ivanivorontsov.tropa.ui.LocalTropaColors
import ru.ivanivorontsov.tropa.ui.formatSize
import java.io.File

@Composable
fun AppsScreen(vm: AppsViewModel, files: FilesViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val colors = LocalTropaColors.current
    val apps by vm.apps.collectAsState()
    val loading by vm.loading.collectAsState()
    val banner by vm.banner.collectAsState()
    val export by vm.export.collectAsState()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(AppFilter.USER) }
    var selected by remember { mutableStateOf<AppRow?>(null) }
    var pendingTree by remember { mutableStateOf<AppRow?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val row = pendingTree
        pendingTree = null
        if (uri != null && row != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
            vm.exportToTree(row, uri)
        }
    }
    val shown = apps.filter { row ->
        val matches = when (filter) {
            AppFilter.USER -> !row.system
            AppFilter.SYSTEM -> row.system
            AppFilter.ALL -> true
        }
        matches && (query.isBlank() || row.label.contains(query, true) || row.packageName.contains(query, true))
    }
    Column(modifier.fillMaxSize()) {
        Text("Приложения", style = MaterialTheme.typography.titleLarge, color = colors.text, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        if (banner) {
            Column(
                Modifier
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.surface)
                    .padding(16.dp),
            ) {
                Text(
                    "Чужой проводник часто отдаёт сломанный APK: только base.apk или перепакованный архив с сорванной подписью. Тропа копирует все части байт в байт и проверяет подпись. Несколько частей сохраняются комплектом .apks.",
                    color = colors.secondary,
                    fontSize = 13.sp,
                )
                TextButton(onClick = vm::dismissBanner) { Text("Понятно") }
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            singleLine = true,
            placeholder = { Text("Имя или пакет") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = if (query.isNotEmpty()) {
                { IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, contentDescription = "Очистить") } }
            } else {
                null
            },
        )
        Row(Modifier.padding(horizontal = 12.dp)) {
            FilterChip("Свои", filter == AppFilter.USER) { filter = AppFilter.USER }
            FilterChip("Системные", filter == AppFilter.SYSTEM) { filter = AppFilter.SYSTEM }
            FilterChip("Все", filter == AppFilter.ALL) { filter = AppFilter.ALL }
        }
        if (loading) {
            CircularProgressIndicator(Modifier.padding(24.dp).align(Alignment.CenterHorizontally), color = colors.text, strokeWidth = 2.dp)
        }
        LazyColumn(Modifier.weight(1f)) {
            items(shown, key = { it.packageName }) { row ->
                AppLine(row) { selected = row }
            }
        }
    }
    selected?.let { row ->
        ModalBottomSheet(onDismissRequest = { selected = null }, containerColor = colors.surface) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(row.label, color = colors.text, style = MaterialTheme.typography.titleLarge)
                Text(row.packageName, color = colors.secondary, fontSize = 13.sp)
                Text("${row.versionName} · ${formatSize(row.size)}", color = colors.secondary)
                Text(explain(row), color = if (row.split) colors.warning else colors.text)
                TextButton(onClick = {
                    val dir = files.currentDirectory()
                    if (dir != null && dir.isDirectory) vm.exportToDirectory(row, dir) else {
                        pendingTree = row
                        picker.launch(null)
                    }
                    selected = null
                }) { Text(saveLabel(files.currentDirectory())) }
                TextButton(onClick = {
                    pendingTree = row
                    picker.launch(null)
                    selected = null
                }) { Text("Другая папка") }
            }
        }
    }
    when (val state = export) {
        ExportState.Idle -> Unit
        is ExportState.Running -> AlertDialog(
            onDismissRequest = {},
            title = { Text(state.title) },
            text = {
                Column {
                    Text(state.detail, color = colors.secondary)
                    LinearProgressIndicator(
                        progress = { state.fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        color = colors.text,
                        trackColor = colors.border,
                    )
                }
            },
            confirmButton = { TextButton(onClick = vm::cancelExport) { Text("Отмена") } },
        )
        is ExportState.Failed -> AlertDialog(
            onDismissRequest = vm::closeExport,
            title = { Text("Не сохранено") },
            text = { Text(state.message) },
            confirmButton = { TextButton(onClick = vm::closeExport) { Text("Закрыть") } },
        )
        is ExportState.Done -> AlertDialog(
            onDismissRequest = vm::closeExport,
            title = { Text("Готово") },
            text = {
                Column {
                    Text(state.summary)
                    Text(state.path, color = colors.secondary, modifier = Modifier.padding(top = 8.dp))
                    if (state.hash.isNotBlank()) {
                        Text(state.hash, color = colors.muted, fontFamily = FontFamily.Monospace, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    Installer.install(context, state.file)
                }) { Text("Установить") }
            },
            dismissButton = { TextButton(onClick = vm::closeExport) { Text("Закрыть") } },
        )
    }
}

@Composable
private fun AppLine(row: AppRow, onClick: () -> Unit) {
    val colors = LocalTropaColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(row.packageName)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(row.label, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${row.versionName} · ${formatSize(row.size)} · ${badge(row)}",
                color = colors.secondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AppIcon(packageName: String) {
    val context = LocalContext.current
    val colors = LocalTropaColors.current
    var bitmap by remember(packageName) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(packageName) {
        bitmap = withContext(Dispatchers.IO) {
            val drawable = runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull() ?: return@withContext null
            val image = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            drawable.setBounds(0, 0, 96, 96)
            drawable.draw(canvas)
            image.asImageBitmap()
        }
    }
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(colors.elevated),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) Image(bitmap!!, contentDescription = null, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalTropaColors.current
    Text(
        label,
        color = if (selected) colors.onAccent else colors.secondary,
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) colors.accent else colors.elevated)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        fontSize = 13.sp,
    )
}

private fun badge(row: AppRow): String = when {
    row.split -> "несколько частей"
    row.obb -> "есть данные"
    else -> "цельный"
}

private fun explain(row: AppRow): String = when {
    row.split -> "Приложение из нескольких частей. Сохранится полный комплект с исходной подписью, а не один base.apk."
    row.obb -> "Кроме APK есть данные OBB. Они попадут в комплект, иначе игра после установки будет без файлов."
    else -> "Цельный APK. Тропа скопирует его байт в байт и проверит, что подпись на месте."
}

private fun saveLabel(directory: File?): String {
    val name = directory?.name?.ifBlank { null } ?: "Загрузки"
    return "Сохранить в «$name»"
}
