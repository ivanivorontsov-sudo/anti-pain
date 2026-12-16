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
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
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

    val presets = listOf(
        EqPreset("flat", "Ровно", listOf(0f, 0f, 0f, 0f, 0f)),
        EqPreset("voice", "Голос", listOf(-0.3f, 0.1f, 0.55f, 0.35f, -0.1f)),
        EqPreset("bass", "Бас", listOf(0.75f, 0.45f, 0.05f, -0.05f, 0.1f)),
        EqPreset("bright", "Ярко", listOf(-0.2f, 0f, 0.15f, 0.45f, 0.65f)),
        EqPreset("cinema", "Кино", listOf(0.45f, 0.2f, 0f, 0.25f, 0.5f)),
    )

    fun attach(context: Context, player: ExoPlayer, scope: CoroutineScope): Boolean {
        appContext = context.applicationContext
        this.scope = scope
        _player.value = player
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                mainHandler().post { publish() }
            }
        })
        publish()
        val request = pending ?: return false
        pending = null
        apply(player, request)
        return true
    }

    fun detach() {
        sleepJob?.cancel()
        releaseEq()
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
        context.startService(Intent(context, PlaybackService::class.java))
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
            equalizer?.enabled = false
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
            showPause = player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE,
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
        equalizer?.release()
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
