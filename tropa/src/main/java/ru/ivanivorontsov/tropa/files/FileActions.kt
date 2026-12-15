package ru.ivanivorontsov.tropa.files

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import ru.ivanivorontsov.tropa.extract.uniqueFile
import ru.ivanivorontsov.tropa.ui.mimeOf
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

enum class TransferMode { COPY, MOVE }

data class Transfer(val files: List<File>, val mode: TransferMode)

fun transferFiles(transfer: Transfer, destDir: File) {
    val dest = destDir.canonicalFile
    if (!dest.isDirectory) error("Папка недоступна")
    for (source in transfer.files) {
        if (!source.exists()) continue
        val src = source.canonicalFile
        if (src.isDirectory && (dest.path == src.path || dest.path.startsWith(src.path + File.separator))) {
            error("Нельзя перенести папку внутрь себя")
        }
        if (transfer.mode == TransferMode.MOVE && src.parentFile?.path == dest.path) continue
        val target = uniqueFile(dest, src.name)
        if (transfer.mode == TransferMode.MOVE && src.renameTo(target)) continue
        copyTree(src, target)
        if (transfer.mode == TransferMode.MOVE) deleteTree(src)
    }
}

fun copyTree(src: File, dest: File) {
    if (src.isDirectory) {
        if (!dest.exists() && !dest.mkdirs()) error("Не удалось создать ${dest.name}")
        src.listFiles()?.forEach { child -> copyTree(child, File(dest, child.name)) }
    } else {
        dest.parentFile?.mkdirs()
        FileInputStream(src).use { input ->
            FileOutputStream(dest).use { output ->
                input.copyTo(output)
                output.fd.sync()
            }
        }
        if (dest.length() != src.length()) error("Копия ${src.name} оборвалась")
    }
}

fun deleteTree(file: File) {
    if (file.isDirectory) file.listFiles()?.forEach { deleteTree(it) }
    if (file.exists() && !file.delete()) error("Не удалось удалить ${file.name}")
}

fun shareFiles(context: Context, files: List<File>) {
    if (files.isEmpty()) return
    val uris = files.map { file ->
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).apply {
            type = mimeOf(files.first())
            putExtra(Intent.EXTRA_STREAM, uris.first())
            clipData = ClipData.newRawUri("", uris.first())
        }
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
    }
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, "Поделиться").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

fun openWith(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeOf(file))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = ClipData.newRawUri("", uri)
    }
    context.startActivity(Intent.createChooser(intent, "Открыть"))
}
