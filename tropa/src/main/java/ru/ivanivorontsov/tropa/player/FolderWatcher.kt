package ru.ivanivorontsov.tropa.player

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File

/**
 * Notices new, renamed and deleted media while Тропа is on screen:
 * - a FileObserver on the player folder and a second one on its parent (a folder
 *   deleted and created again gets a new watch), which fire as soon as another
 *   app writes a file there;
 * - ContentObservers on MediaStore audio, video and files;
 * - [LibraryChanges], raised by Тропа's own copy, move, rename and delete.
 *
 * Bursts of events are merged. While a new file is still being copied (its size
 * keeps growing) the check repeats, so it appears as soon as the copy is done.
 * Every check reads the folder itself, so it never waits for the MediaStore index.
 */
@Suppress("DEPRECATION")
class FolderWatcher(context: Context) {
    init {
        active = this
    }

    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val signals = MutableStateFlow(0L)
    private var folderObserver: FileObserver? = null
    private var parentObserver: FileObserver? = null
    private var watchedFolder: String? = null
    private var mediaObserver: ContentObserver? = null
    private val jobs = mutableListOf<Job>()
    private var lastSizes: Map<String, Long>? = null
    private var settleChecks = 0

    private val mask = FileObserver.CREATE or FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or
        FileObserver.MOVED_FROM or FileObserver.DELETE or FileObserver.DELETE_SELF or FileObserver.MOVE_SELF

    fun signal() {
        signals.value = signals.value + 1
    }

    private fun observer(dir: File): FileObserver = object : FileObserver(dir.absolutePath, mask) {
        override fun onEvent(event: Int, path: String?) {
            // Called on the FileObserver thread.
            handler.post { signal() }
        }
    }

    fun start() {
        if (mediaObserver != null) return
        val media = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) = signal()
        }
        mediaObserver = media
        listOf(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Files.getContentUri("external"),
        ).forEach { uri ->
            try {
                app.contentResolver.registerContentObserver(uri, true, media)
            } catch (_: Exception) {
            }
        }
        jobs += scope.launch {
            PlayerRuntime.folder.collect { folder ->
                watch(folder)
                signal()
            }
        }
        jobs += scope.launch {
            LibraryChanges.revision.collect { if (it > 0) signal() }
        }
        jobs += scope.launch {
            signals.collectLatest { count ->
                if (count == 0L) return@collectLatest
                delay(DEBOUNCE_MS)
                refresh()
            }
        }
        // Safety net: some file systems and providers do not deliver every event,
        // so the folder is also compared every few seconds while Тропа is on screen.
        jobs += scope.launch {
            while (true) {
                delay(POLL_MS)
                poll()
            }
        }
        // Coming back to Тропа: check right away.
        signal()
    }

    private suspend fun poll() {
        val dir = PlayerRuntime.folder.value?.let { File(it) } ?: return
        val sizes = kotlinx.coroutines.withContext(Dispatchers.IO) {
            PlayerRuntime.mediaIn(dir).associate { it.absolutePath to it.length() }
        }
        val before = lastSizes
        if (before == null || before != sizes) signal()
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        folderObserver?.stopWatching()
        folderObserver = null
        parentObserver?.stopWatching()
        parentObserver = null
        watchedFolder = null
        mediaObserver?.let { runCatching { app.contentResolver.unregisterContentObserver(it) } }
        mediaObserver = null
        lastSizes = null
    }

    private fun watch(folder: String?) {
        val dir = folder?.let { File(it) }
        // Same folder and still watched (or still missing): nothing to re-arm.
        if (folder == watchedFolder && (folderObserver != null || dir?.isDirectory != true)) return
        folderObserver?.stopWatching()
        parentObserver?.stopWatching()
        folderObserver = null
        parentObserver = null
        watchedFolder = folder
        if (dir == null) return
        if (dir.isDirectory) folderObserver = observer(dir).also { it.startWatching() }
        dir.parentFile?.takeIf { it.isDirectory }?.let { parent ->
            parentObserver = observer(parent).also { it.startWatching() }
        }
    }

    private suspend fun refresh() {
        watch(PlayerRuntime.folder.value)
        val dir = PlayerRuntime.folder.value?.let { File(it) }
        val sizes = kotlinx.coroutines.withContext(Dispatchers.IO) {
            if (dir == null) emptyMap() else PlayerRuntime.mediaIn(dir).associate { it.absolutePath to it.length() }
        }
        PlayerRuntime.syncLibrary()
        val before = lastSizes
        // Tell open folder lists (the player's folder picker) to re-read.
        if (before != null && before != sizes) LibraryChanges.bump()
        lastSizes = sizes
        // A file appeared or grew since the last check: it may still be written.
        val growing = before != null && sizes.any { (path, size) -> (before[path] ?: -1L) != size }
        if (growing && settleChecks < MAX_SETTLE_CHECKS) {
            settleChecks++
            delay(SETTLE_MS)
            refresh()
        } else if (!growing) {
            settleChecks = 0
        }
    }

    companion object {
        private var active: FolderWatcher? = null

        /** Asks for a folder check soon, for example when the player tab opens. */
        fun recheck() {
            active?.signal()
        }

        const val DEBOUNCE_MS = 400L
        const val SETTLE_MS = 1_500L
        const val MAX_SETTLE_CHECKS = 40
        const val POLL_MS = 3_000L
    }
}
