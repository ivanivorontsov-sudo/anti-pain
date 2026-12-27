package ru.ivanivorontsov.tropa.files

import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ivanivorontsov.tropa.extract.ApkPart
import ru.ivanivorontsov.tropa.extract.AppSet
import ru.ivanivorontsov.tropa.extract.SplitCatalog
import ru.ivanivorontsov.tropa.extract.catalog
import ru.ivanivorontsov.tropa.extract.collectParts
import ru.ivanivorontsov.tropa.extract.readApkPart
import ru.ivanivorontsov.tropa.install.Installer
import ru.ivanivorontsov.tropa.ui.LocalTropaColors
import ru.ivanivorontsov.tropa.ui.formatSize
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun AssemblerScreen(sources: List<File>, title: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val colors = LocalTropaColors.current
    val scratch = remember(sources) { File(context.cacheDir, "assemble-${System.nanoTime()}") }
    val handedOff = remember { AtomicBoolean(false) }
    var catalog by remember { mutableStateOf<SplitCatalog?>(null) }
    var truncated by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<String?>(null) }
    val checked = remember { mutableStateMapOf<String, Boolean>() }
    DisposableEffect(scratch) {
        onDispose { if (!handedOff.get()) scratch.deleteRecursively() }
    }
    BackHandler(onBack = onClose)
    LaunchedEffect(sources) {
        catalog = null
        failed = null
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val collected = collectParts(sources, scratch)
                collected to catalog(collected.files.map { readApkPart(it) })
            }
        }
        loaded.onSuccess { (collected, found) ->
            truncated = collected.truncated
            catalog = found
            checked.clear()
            found.apps.forEach { app -> app.parts.forEach { checked[it.file.absolutePath] = true } }
            found.loose.forEach { checked[it.file.absolutePath] = false }
        }.onFailure { error ->
            failed = error.message ?: "Не удалось прочитать файлы"
        }
    }
    Column(Modifier.fillMaxSize().background(colors.canvas)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад", tint = colors.text)
            }
            Column(Modifier.weight(1f)) {
                Text("Сборщик", style = MaterialTheme.typography.titleLarge, color = colors.text)
                Text(title, color = colors.secondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(
            "Части с одним пакетом, версией и подписью — это одно приложение. Остальные остаются отдельными карточками. Подпись файлов не меняется.",
            color = colors.secondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        val found = catalog
        when {
            failed != null -> Text(failed ?: "", color = colors.warning, modifier = Modifier.padding(16.dp))
            found == null -> CircularProgressIndicator(
                Modifier.padding(24.dp).align(Alignment.CenterHorizontally),
                color = colors.text,
                strokeWidth = 2.dp,
            )
            found.apps.isEmpty() && found.loose.isEmpty() -> Text(
                "APK не найдены",
                color = colors.secondary,
                modifier = Modifier.padding(16.dp),
            )
            else -> LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                if (truncated) {
                    item { Text("Показаны первые 200 APK", color = colors.muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp)) }
                }
                items(found.apps, key = { it.packageName + ":" + it.versionCode + ":" + it.certs.firstOrNull() }) { app ->
                    AppCard(app, checked) { chosen ->
                        handedOff.set(true)
                        val started = Installer.installAll(context, chosen) { scratch.deleteRecursively() }
                        if (started) onClose() else handedOff.set(false)
                    }
                }
                if (found.loose.isNotEmpty()) {
                    item {
                        LooseCard(found.loose, checked) { chosen ->
                            val certs = chosen.map { it.certs }.distinct()
                            when {
                                chosen.any { !it.verified } -> ru.ivanivorontsov.tropa.ui.UiBus.messages.tryEmit("Подпись не читается, эти файлы не ставятся")
                                certs.size != 1 -> ru.ivanivorontsov.tropa.ui.UiBus.messages.tryEmit("Разные подписи. Это не одно приложение")
                                else -> {
                                    handedOff.set(true)
                                    val started = Installer.installAll(context, chosen.map { it.file }) { scratch.deleteRecursively() }
                                    if (started) onClose() else handedOff.set(false)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppCard(app: AppSet, checked: MutableMap<String, Boolean>, onInstall: (List<File>) -> Unit) {
    val colors = LocalTropaColors.current
    val allOn = app.parts.all { checked[it.file.absolutePath] != false }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surface)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = allOn,
                onCheckedChange = { on -> app.parts.forEach { checked[it.file.absolutePath] = on } },
                colors = CheckboxDefaults.colors(checkedColor = colors.text, uncheckedColor = colors.muted, checkmarkColor = colors.canvas),
            )
            Column(Modifier.weight(1f)) {
                Text(app.label ?: app.packageName, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val version = buildString {
                    if (app.versionName.isNotBlank()) append(app.versionName)
                    if (app.versionCode >= 0) {
                        if (isNotEmpty()) append(" · ")
                        append(app.versionCode)
                    }
                }
                Text(
                    listOf(app.packageName, version, "${app.parts.size} ${partsWord(app.parts.size)}").filter { it.isNotBlank() }.joinToString(" · "),
                    color = colors.secondary,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val cert = app.certs.firstOrNull()?.take(8)
        if (cert != null) {
            Text("Подпись $cert", color = colors.muted, fontSize = 12.sp, modifier = Modifier.padding(start = 12.dp, bottom = 4.dp))
        }
        if (!app.requiredSplitTypes.isNullOrBlank()) {
            Text(
                "Нужны части: ${app.requiredSplitTypes}",
                color = colors.warning,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            )
        }
        if (app.duplicateSplitNames()) {
            Text(
                "Две части с одним именем. Снимите лишнюю галочку.",
                color = colors.warning,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            )
        }
        app.parts.forEach { part ->
            PartRow(part, checked[part.file.absolutePath] != false) { on -> checked[part.file.absolutePath] = on }
        }
        TextButton(
            onClick = {
                val chosen = app.parts.filter { checked[it.file.absolutePath] != false }.map { it.file }
                if (chosen.isEmpty()) {
                    ru.ivanivorontsov.tropa.ui.UiBus.messages.tryEmit("Отметьте хотя бы одну часть")
                } else {
                    onInstall(chosen)
                }
            },
            modifier = Modifier.align(Alignment.End),
        ) { Text("Установить") }
    }
}

@Composable
private fun LooseCard(parts: List<ApkPart>, checked: MutableMap<String, Boolean>, onInstall: (List<ApkPart>) -> Unit) {
    val colors = LocalTropaColors.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surface)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text("Не распознаны", color = colors.text, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        Text(
            "Пакет или подпись не прочитались. Отметьте только то, что точно одно приложение.",
            color = colors.secondary,
            fontSize = 12.sp,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
        )
        parts.forEach { part ->
            PartRow(part, checked[part.file.absolutePath] == true) { on -> checked[part.file.absolutePath] = on }
        }
        TextButton(
            onClick = {
                val chosen = parts.filter { checked[it.file.absolutePath] == true }
                if (chosen.isEmpty()) {
                    ru.ivanivorontsov.tropa.ui.UiBus.messages.tryEmit("Отметьте файлы")
                } else {
                    onInstall(chosen)
                }
            },
            modifier = Modifier.align(Alignment.End),
        ) { Text("Установить отмеченные") }
    }
}

@Composable
private fun PartRow(part: ApkPart, checked: Boolean, onChecked: (Boolean) -> Unit) {
    val colors = LocalTropaColors.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onChecked(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onChecked,
            colors = CheckboxDefaults.colors(checkedColor = colors.text, uncheckedColor = colors.muted, checkmarkColor = colors.canvas),
        )
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(part.file.name, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val role = part.splitName ?: "основа"
            Text("$role · ${formatSize(part.file.length())}", color = colors.secondary, fontSize = 12.sp, maxLines = 1)
        }
    }
}

private fun partsWord(count: Int): String {
    val mod = count % 100
    val last = count % 10
    return when {
        mod in 11..14 -> "частей"
        last == 1 -> "часть"
        last in 2..4 -> "части"
        else -> "частей"
    }
}
