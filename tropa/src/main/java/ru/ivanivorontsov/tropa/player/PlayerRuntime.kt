package ru.ivanivorontsov.tropa.player

import android.content.Context
import android.content.Intent
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

data class EqPreset(val id: String, val title: String, val bands: List<Float>)

data class PlayerFace(
    val active: Boolean = false,
    val showPause: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val speed: Float = 1f,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val shuffle: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val video: Boolean = false,
    val sleepMinutes: Int = 0,
    val presetId: String = "flat",
    val equalizer: Boolean = true,
    val trackIndex: Int = 0,
    val queue: List<String> = emptyList(),
)

private data class PlayRequest(val files: List<File>, val index: Int)

@OptIn(UnstableApi::class)
object PlayerRuntime {
    private val _player = MutableStateFlow<ExoPlayer?>(null)
    val player: StateFlow<ExoPlayer?> = _player
    private val _face = MutableStateFlow(PlayerFace())
    val face: StateFlow<PlayerFace> = _face
    val sleepUntil = MutableStateFlow(0L)
    val presetId = MutableStateFlow("flat")
    val eqSupported = MutableStateFlow(true)
    private var sleepMinutes = 0
    private val ticker: Runnable = Runnable {
        publish()
        if (_player.value?.isPlaying == true) mainHandler().postDelayed(ticker, 250)
    }

    private var pending: PlayRequest? = null
    private var scope: CoroutineScope? = null
    private var sleepJob: Job? = null
    private var equalizer: Equalizer? = null
    private var eqSession = C.AUDIO_SESSION_ID_UNSET
    private var appContext: Context? = null
    private var listener: Player.Listener? = null
    private var failedInRow = 0
    private var binder: ListenableFuture<MediaController>? = null
    private val _leaveMode = MutableStateFlow(LeaveMode.DEFAULT)
    val leaveMode: StateFlow<LeaveMode> = _leaveMode
    private var leaveModeLoaded = false
    private val _folder = MutableStateFlow<String?>(null)
    /** Folder chosen in the player; remembered between launches. */
    val folder: StateFlow<String?> = _folder
    private val _sort = MutableStateFlow(QueueSort.DEFAULT)
    /** Queue order chosen in the player; remembered between launches. */
    val sort: StateFlow<QueueSort> = _sort
    private var resortJob: Job? = null
    private var librarySyncJob: Job? = null
    /** Paths the user removed from the queue with «Убрать»; a refresh does not bring them back. */
    private val dismissed = mutableSetOf<String>()

    val presets = listOf(
        EqPreset("flat", "Ровно", listOf(0f, 0f, 0f, 0f, 0f)),
        EqPreset("voice", "Голос", listOf(-0.3f, 0.1f, 0.55f, 0.35f, -0.1f)),
        EqPreset("bass", "Бас", listOf(0.75f, 0.45f, 0.05f, -0.05f, 0.1f)),
        EqPreset("bright", "Ярко", listOf(-0.2f, 0f, 0.15f, 0.45f, 0.65f)),
        EqPreset("cinema", "Кино", listOf(0.45f, 0.2f, 0f, 0.25f, 0.5f)),
    )

    /** Loads saved preferences once; safe to call from any screen. */
    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
        if (!leaveModeLoaded) {
            leaveModeLoaded = true
            _leaveMode.value = LeaveMode.from(
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PlaybackPolicy.PREF_LEAVE_MODE, null),
            )
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            _folder.value = prefs.getString(PlayerLibrary.PREF_FOLDER, null)
            _sort.value = QueueSort.decode(prefs.getString(PlayerLibrary.PREF_SORT, null))
        }
    }

    // --- folder and order chosen in the player ---

    private fun entryOf(file: File) = MediaEntry(file.absolutePath, file.name, file.length(), file.lastModified())

    /** Sorts files by the saved player order. Touches the disk: call off the main thread. */
    fun sortFiles(files: List<File>): List<File> =
        PlayerLibrary.sort(files.map { entryOf(it) }, _sort.value).map { File(it.path) }

    fun defaultFolder(): String = android.os.Environment.getExternalStorageDirectory().absolutePath

    /** Saved folder if it still exists, else its nearest existing parent, else internal storage. */
    fun startFolder(): String = PlayerLibrary.resolveFolder(_folder.value, defaultFolder()) { File(it).isDirectory }

    /** Music and video files directly in [dir], in the saved order. Disk access: call off the main thread. */
    fun mediaIn(dir: File): List<File> {
        val children = try {
            dir.listFiles()
        } catch (_: SecurityException) {
            null
        } ?: return emptyList()
        val media = children.filter { child ->
            child.isFile && !child.name.startsWith(".") &&
                ru.ivanivorontsov.tropa.ui.kindOf(child).let {
                    it == ru.ivanivorontsov.tropa.ui.Kind.AUDIO || it == ru.ivanivorontsov.tropa.ui.Kind.VIDEO
                }
        }
        return sortFiles(media)
    }

    fun rememberFolder(dir: File) {
        if (_folder.value != dir.absolutePath) dismissed.clear()
        _folder.value = dir.absolutePath
        prefs()?.edit()?.putString(PlayerLibrary.PREF_FOLDER, dir.absolutePath)?.apply()
    }

    /** Changes the order, remembers it and rebuilds the queue without stopping the current track. */
    fun setSort(sort: QueueSort) {
        // Finish a pending folder refresh first, so its ordering does not undo this one.
        librarySyncJob?.cancel()
        _sort.value = sort
        prefs()?.edit()?.putString(PlayerLibrary.PREF_SORT, sort.encode())?.apply()
        resort()
    }

    /** Plays the media of a folder picked in the player and remembers that folder. */
    fun playFolder(context: Context, dir: File, files: List<File>) {
        rememberFolder(dir)
        play(context, files, 0)
    }

    // --- new files of the player folder ---

    /**
     * Re-reads the player folder straight from the file system (no waiting for the
     * slow MediaStore index) and puts new audio/video files into the queue at their
     * place in the saved order. Existing items are only added, removed or moved,
     * never replaced, so the current track, its position and play/pause state stay.
     * Safe to call often: it does nothing when the folder did not change.
     */
    fun syncLibrary() {
        librarySyncJob?.cancel()
        librarySyncJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            val folder = _folder.value?.let { File(it) }?.takeIf { it.isDirectory }
            // The player screen starts the service itself; until it is ready there
            // is no queue to update, and the next check will do it.
            val current = _player.value ?: return@launch
            if (folder == null) return@launch
            fun ids() = buildList { for (i in 0 until current.mediaItemCount) add(current.getMediaItemAt(i).mediaId) }
            val queue = ids()
            val playingId = current.currentMediaItem?.mediaId
            // Read the folder and compute the saved order off the main thread.
            val (media, target) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val media = mediaIn(folder).map { it.absolutePath }
                val present = media.toHashSet()
                val prefix = folder.absolutePath.trimEnd('/') + "/"
                val kept = queue.filter { id ->
                    id in present || !(id.startsWith(prefix) && !id.substring(prefix.length).contains('/')) ||
                        id == playingId
                }
                val fresh = PlayerLibrary.newFiles(queue, media, dismissed)
                media to sortFiles((kept + fresh).distinct().map { File(it) }).map { it.absolutePath }
            }
            if (_player.value !== current || ids() != queue) return@launch
            applyLibrary(current, folder, media, target)
        }
    }

    private fun applyLibrary(current: ExoPlayer, folder: File, media: List<String>, target: List<String>) {
        fun ids() = buildList { for (i in 0 until current.mediaItemCount) add(current.getMediaItemAt(i).mediaId) }
        var changed = false
        if (current.mediaItemCount == 0 && dismissed.isEmpty()) {
            // Nothing in the queue yet: show the folder, paused, like a fresh start.
            val files = media.filter { it !in dismissed }
            if (files.isEmpty()) return
            current.setMediaItems(files.map { mediaItem(File(it)) }, 0, 0L)
            current.prepare()
            current.playWhenReady = false
            changed = true
        } else {
            val queue = ids()
            val currentId = current.currentMediaItem?.mediaId
            // Gone files first (from the end, so the indexes stay valid).
            val gone = PlayerLibrary.goneFiles(queue, folder.absolutePath, media, currentId).toHashSet()
            if (gone.isNotEmpty()) {
                for (i in queue.indices.reversed()) if (queue[i] in gone) current.removeMediaItem(i)
                changed = true
            }
            val fresh = PlayerLibrary.newFiles(ids(), media, dismissed)
            fresh.forEach { current.addMediaItem(mediaItem(File(it))) }
            if (fresh.isNotEmpty()) changed = true
            if (changed) {
                // Put everything in the saved order by moving items; moving never
                // interrupts the playing item.
                val now = ids()
                // Reorder only when the queue holds exactly the planned items.
                if (now.size == target.size && now.toHashSet() == target.toHashSet()) {
                    PlayerLibrary.planMoves(now, target).forEach { (from, to) -> current.moveMediaItem(from, to) }
                }(now, target).forEach { (from, to) -> current.moveMediaItem(from, to) }
            }
        }
        if (!changed) return
        appContext?.let { persist(it, current) }
        publish()
    }

    /** «Убрать» in the queue: removes the item and remembers that the user did it. */
    fun removeFromQueue(index: Int) {
        val current = _player.value ?: return
        if (index < 0 || index >= current.mediaItemCount) return
        dismissed += current.getMediaItemAt(index).mediaId
        current.removeMediaItem(index)
        appContext?.let { persist(it, current) }
        publish()
    }

    fun resort() {
        val current = _player.value ?: return
        val runScope = scope ?: return
        val ids = buildList { for (i in 0 until current.mediaItemCount) add(current.getMediaItemAt(i).mediaId) }
        if (ids.size < 2) return
        val order = _sort.value
        resortJob?.cancel()
        resortJob = runScope.launch {
            val target = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                PlayerLibrary.sort(ids.map { entryOf(File(it)) }, order).map { it.path }
            }
            // The queue changed while the disk was read: a later call will redo it.
            if (_player.value !== current || current.mediaItemCount != ids.size) return@launch
            val now = buildList { for (i in 0 until current.mediaItemCount) add(current.getMediaItemAt(i).mediaId) }
            if (now != ids) return@launch
            // moveMediaItem keeps the playing item playing: no pause, no seek.
            PlayerLibrary.planMoves(ids, target).forEach { (from, to) -> current.moveMediaItem(from, to) }
            appContext?.let { persist(it, current) }
            publish()
        }
    }

    fun setLeaveMode(mode: LeaveMode) {
        _leaveMode.value = mode
        prefs()?.edit()?.putString(PlaybackPolicy.PREF_LEAVE_MODE, mode.id)?.apply()
    }

    fun attach(context: Context, player: ExoPlayer, scope: CoroutineScope): Boolean {
        init(context)
        appContext = context.applicationContext
        this.scope = scope
        listener?.let { old -> _player.value?.removeListener(old) }
        _player.value = player
        failedInRow = 0
        val events = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                mainHandler().post { publish() }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) failedInRow = 0
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                // The old Equalizer is bound to a dead audio session: using it throws.
                if (eqSession != audioSessionId) releaseEq()
            }

            override fun onPlayerError(error: PlaybackException) {
                recoverFromError(player, error)
            }
        }
        listener = events
        player.addListener(events)
        publish()
        val request = pending ?: return false
        pending = null
        apply(player, request)
        return true
    }

    fun detach() {
        sleepJob?.cancel()
        releaseEq()
        listener?.let { old -> _player.value?.removeListener(old) }
        listener = null
        binder?.let { MediaController.releaseFuture(it) }
        binder = null
        _player.value = null
        scope = null
        sleepMinutes = 0
        if (::main.isInitialized) main.removeCallbacks(ticker)
        _face.value = PlayerFace()
    }

    fun play(context: Context, files: List<File>, index: Int) {
        val existing = files.filter { it.isFile }
        if (existing.isEmpty()) return
        val request = PlayRequest(existing, index.coerceIn(0, existing.lastIndex))
        val current = _player.value
        if (current != null) {
            apply(current, request)
            return
        }
        pending = request
        ensureService(context)
        val created = _player.value
        if (created != null && pending == request) {
            pending = null
            apply(created, request)
        }
    }

    fun enqueue(context: Context, files: List<File>) {
        val existing = files.filter { it.isFile }
        if (existing.isEmpty()) return
        val current = _player.value
        if (current == null || current.mediaItemCount == 0) {
            play(context, existing, 0)
            return
        }
        existing.forEach { current.addMediaItem(mediaItem(it)) }
        appContext?.let { persist(it, current) }
    }

    /**
     * Starts the playback service. A plain startService is refused while the app is
     * in the background (IllegalStateException on Android 8+), which used to crash
     * Тропа. Binding through a MediaController is always allowed and creates the
     * service as well; Media3 then promotes it to a foreground service itself.
     */
    fun ensureService(context: Context) {
        if (_player.value != null) return
        val app = context.applicationContext
        try {
            app.startService(Intent(app, PlaybackService::class.java))
        } catch (_: IllegalStateException) {
            bindService(app)
        } catch (_: SecurityException) {
            bindService(app)
        }
    }

    private fun bindService(context: Context) {
        if (binder != null) return
        try {
            binder = MediaController.Builder(
                context,
                SessionToken(context, android.content.ComponentName(context, PlaybackService::class.java)),
            ).buildAsync()
        } catch (_: Exception) {
            binder = null
        }
    }

    fun pause() {
        _player.value?.pause()
        publish()
    }

    /**
     * Turns the video track off while nobody can see it (screen locked, app in the
     * background) and back on when the picture returns. Audio keeps playing; the
     * hardware decoder is released, so the system cannot reclaim it under us.
     */
    fun setVideoEnabled(enabled: Boolean) {
        val current = _player.value ?: return
        val params = current.trackSelectionParameters
        if (params.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO) == !enabled) return
        current.trackSelectionParameters = params.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled)
            .build()
    }

    private fun recoverFromError(player: ExoPlayer, error: PlaybackException) {
        failedInRow++
        val title = player.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty()
        val next = PlaybackPolicy.nextAfterError(
            index = player.currentMediaItemIndex,
            count = player.mediaItemCount,
            failedInRow = failedInRow,
            repeatAll = player.repeatMode == Player.REPEAT_MODE_ALL,
        )
        val reason = if (error.errorCode in 4000..4999) "формат не поддерживается" else "файл не читается"
        ru.ivanivorontsov.tropa.ui.UiBus.messages.tryEmit(
            if (title.isBlank()) "Не воспроизводится: $reason" else "«$title» не воспроизводится: $reason",
        )
        mainHandler().post {
            if (_player.value !== player) return@post
            if (next != null) {
                player.seekTo(next, 0L)
                player.prepare()
                player.play()
            } else {
                player.pause()
            }
            publish()
        }
    }

    fun setSpeed(speed: Float) {
        _player.value?.setPlaybackSpeed(speed)
        prefs()?.edit()?.putFloat("speed", speed)?.apply()
        publish()
    }

    fun cycleRepeat() {
        val current = _player.value ?: return
        current.repeatMode = when (current.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun toggleShuffle() {
        val current = _player.value ?: return
        current.shuffleModeEnabled = !current.shuffleModeEnabled
        publish()
    }

    fun setRepeat(mode: Int) {
        _player.value?.repeatMode = mode
        publish()
    }

    fun armSleep(minutes: Int) {
        sleepJob?.cancel()
        sleepMinutes = minutes.coerceAtLeast(0)
        if (minutes <= 0) {
            sleepUntil.value = 0L
            publish()
            return
        }
        val deadline = System.currentTimeMillis() + minutes * 60_000L
        sleepUntil.value = deadline
        publish()
        val current = _player.value ?: return
        sleepJob = scope?.launch {
            delay(minutes * 60_000L)
            current.pause()
            sleepMinutes = 0
            sleepUntil.value = 0L
            publish()
        }
    }

    fun applyPreset(preset: EqPreset) {
        val current = _player.value
        if (current == null || preset.id == "flat") {
            // AudioEffect throws IllegalStateException once its session is gone.
            try {
                equalizer?.enabled = false
            } catch (_: RuntimeException) {
                releaseEq()
            }
            presetId.value = preset.id
            publish()
            return
        }
        val session = current.audioSessionId
        if (session == C.AUDIO_SESSION_ID_UNSET) return
        try {
            if (equalizer == null || eqSession != session) {
                releaseEq()
                equalizer = Equalizer(0, session)
                eqSession = session
            }
            val eq = equalizer ?: return
            eq.enabled = true
            val range = eq.bandLevelRange
            val min = range[0].toInt()
            val max = range[1].toInt()
            val count = eq.numberOfBands.toInt().coerceAtLeast(1)
            for (index in 0 until count) {
                val source = preset.bands[(index * preset.bands.size) / count]
                val level = (min + ((source + 1f) / 2f) * (max - min)).toInt().coerceIn(min, max)
                eq.setBandLevel(index.toShort(), level.toShort())
            }
            presetId.value = preset.id
            eqSupported.value = true
        } catch (_: Exception) {
            releaseEq()
            eqSupported.value = false
        }
        publish()
    }

    fun toggle() {
        val current = _player.value ?: return
        if (current.playbackState == Player.STATE_ENDED) {
            current.seekTo(0)
            current.play()
        } else if (current.playWhenReady && current.playbackState != Player.STATE_IDLE) {
            current.pause()
        } else {
            // After an error or a stop the player is IDLE: play() alone does nothing
            // there, so the button never switched to ❚❚. Prepare it again first.
            if (current.playbackState == Player.STATE_IDLE && current.mediaItemCount > 0) current.prepare()
            current.play()
        }
        publish()
    }

    fun persistNow() {
        val context = appContext ?: return
        val current = _player.value ?: return
        persist(context, current)
    }

    fun savedQueue(context: Context): Restored? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val paths = prefs.getString("queue", "").orEmpty().lines().filter { it.isNotBlank() && File(it).isFile }
        if (paths.isEmpty()) return null
        return Restored(
            files = paths.map { File(it) },
            index = prefs.getInt("index", 0),
            position = prefs.getLong("position", 0L),
            speed = prefs.getFloat("speed", 1f),
            repeat = prefs.getInt("repeat", Player.REPEAT_MODE_OFF),
            shuffle = prefs.getBoolean("shuffle", false),
        )
    }

    private fun apply(player: ExoPlayer, request: PlayRequest) {
        // A new queue: tracks removed from the previous one may be listed again.
        dismissed.clear()
        failedInRow = 0
        setVideoEnabled(true)
        val items = request.files.map { mediaItem(it) }
        player.setMediaItems(items, request.index.coerceIn(0, items.lastIndex), 0L)
        player.prepare()
        player.play()
        appContext?.let { persist(it, player) }
        publish()
    }

    fun publish() {
        val next = _player.value?.let { readFace(it) } ?: PlayerFace(presetId = presetId.value, sleepMinutes = sleepMinutes)
        if (next != _face.value) _face.value = next
        val handler = mainHandler()
        handler.removeCallbacks(ticker)
        if (_player.value?.isPlaying == true) handler.postDelayed(ticker, 250)
    }

    private fun readFace(player: Player): PlayerFace {
        val duration = player.duration.coerceAtLeast(0L)
        val position = player.currentPosition.coerceIn(0L, if (duration > 0L) duration else Long.MAX_VALUE)
        val id = player.currentMediaItem?.mediaId
        val file = id?.let { File(it) }
        val metaTitle = player.mediaMetadata.title?.toString().orEmpty()
        val title = metaTitle.ifBlank { file?.nameWithoutExtension?.ifBlank { file.name } ?: "" }
        val artist = player.mediaMetadata.artist?.toString().orEmpty().ifBlank { file?.parentFile?.name.orEmpty() }
        val queue = buildList {
            for (index in 0 until player.mediaItemCount) {
                val item = player.getMediaItemAt(index)
                val itemTitle = item.mediaMetadata.title?.toString().orEmpty()
                add(itemTitle.ifBlank { File(item.mediaId).name })
            }
        }
        val video = player.videoSize.width > 0 || (file != null && ru.ivanivorontsov.tropa.ui.kindOf(file) == ru.ivanivorontsov.tropa.ui.Kind.VIDEO)
        return PlayerFace(
            active = player.mediaItemCount > 0,
            showPause = PlayButtonStyle.showsPause(
                playWhenReady = player.playWhenReady,
                ended = player.playbackState == Player.STATE_ENDED,
                idle = player.playbackState == Player.STATE_IDLE,
            ),
            buffering = player.playbackState == Player.STATE_BUFFERING,
            positionMs = position,
            durationMs = duration,
            speed = player.playbackParameters.speed,
            repeatMode = player.repeatMode,
            shuffle = player.shuffleModeEnabled,
            title = title,
            artist = artist,
            video = video,
            sleepMinutes = sleepMinutes,
            presetId = presetId.value,
            equalizer = eqSupported.value,
            trackIndex = player.currentMediaItemIndex.coerceAtLeast(0),
            queue = queue,
        )
    }

    private lateinit var main: Handler

    private fun mainHandler(): Handler {
        if (!::main.isInitialized) main = Handler(Looper.getMainLooper())
        return main
    }

    private fun persist(context: Context, player: Player) {
        val paths = buildList {
            for (index in 0 until player.mediaItemCount) add(player.getMediaItemAt(index).mediaId)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("queue", paths.joinToString("\n"))
            .putInt("index", player.currentMediaItemIndex.coerceAtLeast(0))
            .putLong("position", player.currentPosition.coerceAtLeast(0L))
            .putFloat("speed", player.playbackParameters.speed)
            .putInt("repeat", player.repeatMode)
            .putBoolean("shuffle", player.shuffleModeEnabled)
            .apply()
    }

    private fun releaseEq() {
        try {
            equalizer?.release()
        } catch (_: RuntimeException) {
        }
        equalizer = null
        eqSession = C.AUDIO_SESSION_ID_UNSET
    }

    private fun prefs() = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mediaItem(file: File): MediaItem {
        val builder = MediaItem.Builder()
            .setUri(Uri.fromFile(file))
            .setMediaId(file.absolutePath)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(file.nameWithoutExtension)
                    .setArtist(file.parentFile?.name)
                    .build(),
            )
        subtitleFor(file)?.let { subtitle ->
            val mime = if (subtitle.extension.equals("vtt", ignoreCase = true)) {
                MimeTypes.TEXT_VTT
            } else {
                MimeTypes.APPLICATION_SUBRIP
            }
            builder.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(subtitle))
                        .setMimeType(mime)
                        .setLanguage("und")
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build(),
                ),
            )
        }
        return builder.build()
    }

    private fun subtitleFor(file: File): File? {
        val parent = file.parentFile ?: return null
        val stem = file.nameWithoutExtension
        return listOf("srt", "vtt").firstNotNullOfOrNull { ext ->
            File(parent, "$stem.$ext").takeIf { it.isFile }
        }
    }

    const val PREFS = "tropa"
}

data class Restored(
    val files: List<File>,
    val index: Int,
    val position: Long,
    val speed: Float,
    val repeat: Int,
    val shuffle: Boolean,
)
