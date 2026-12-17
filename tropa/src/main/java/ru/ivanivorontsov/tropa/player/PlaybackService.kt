package ru.ivanivorontsov.tropa.player

import android.app.PendingIntent
import android.content.Intent
import android.os.IBinder
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ru.ivanivorontsov.tropa.MainActivity
import ru.ivanivorontsov.tropa.R

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ticker: Job? = null

    override fun onCreate() {
        super.onCreate()
        val provider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelName(R.string.player_channel)
            .build()
        provider.setSmallIcon(R.drawable.ic_stat_tropa)
        setMediaNotificationProvider(provider)
        // Android 12+ may refuse to promote the service to the foreground (battery
        // saver, vendor limits). Media3 reports it here instead of crashing.
        setListener(object : Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                PlayerRuntime.persistNow()
            }
        })

        // Decoder fallback: if the preferred hardware decoder fails to start
        // (busy, released after a screen lock, unsupported profile), ExoPlayer
        // tries the next one instead of failing playback.
        val renderers = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
        val player = ExoPlayer.Builder(this, renderers)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        val speed = getSharedPreferences(PlayerRuntime.PREFS, MODE_PRIVATE).getFloat("speed", 1f)
        player.setPlaybackSpeed(speed)
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = PlayerRuntime.persistNow()
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) =
                PlayerRuntime.persistNow()
            override fun onPlaybackStateChanged(playbackState: Int) = PlayerRuntime.persistNow()
        })

        val open = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN, "player")
        }
        val pending = PendingIntent.getActivity(
            this,
            1,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(pending)
            .build()

        val resumed = PlayerRuntime.attach(this, player, scope)
        if (!resumed) restore(player)
        ticker = scope.launch {
            while (isActive) {
                delay(5_000)
                PlayerRuntime.persistNow()
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        val playing = player != null && player.playWhenReady && player.mediaItemCount > 0
        if (!playing) {
            PlayerRuntime.persistNow()
            pauseAllPlayersAndStopSelf()
        } else {
            // The screen is gone with the task: keep only the sound.
            PlayerRuntime.setVideoEnabled(false)
        }
    }

    override fun onDestroy() {
        ticker?.cancel()
        PlayerRuntime.persistNow()
        PlayerRuntime.detach()
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent)

    private fun restore(player: ExoPlayer) {
        val saved = PlayerRuntime.savedQueue(this)
        if (saved == null) {
            restoreFolder(player)
            return
        }
        val items = saved.files.map { PlayerRuntime.mediaItem(it) }
        if (items.isEmpty()) return
        val index = saved.index.coerceIn(0, items.lastIndex)
        player.setMediaItems(items, index, saved.position.coerceAtLeast(0L))
        player.setPlaybackSpeed(saved.speed)
        player.repeatMode = saved.repeat
        player.shuffleModeEnabled = saved.shuffle
        player.prepare()
        player.playWhenReady = false
        // Apply the remembered order; the current track and position stay.
        PlayerRuntime.resort()
    }

    /** No saved queue: load the folder remembered in the player, paused, in the remembered order. */
    private fun restoreFolder(player: ExoPlayer) {
        if (PlayerRuntime.folder.value == null) return
        val files = try {
            PlayerRuntime.mediaIn(java.io.File(PlayerRuntime.startFolder()))
        } catch (_: Exception) {
            emptyList()
        }
        if (files.isEmpty()) return
        player.setMediaItems(files.map { PlayerRuntime.mediaItem(it) }, 0, 0L)
        player.prepare()
        player.playWhenReady = false
    }
}
