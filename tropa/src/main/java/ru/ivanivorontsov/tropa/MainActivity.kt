package ru.ivanivorontsov.tropa

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.graphics.Rect
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import ru.ivanivorontsov.tropa.player.LeaveAction
import ru.ivanivorontsov.tropa.player.PipState
import ru.ivanivorontsov.tropa.player.PlaybackPolicy
import ru.ivanivorontsov.tropa.player.PlayerRuntime
import ru.ivanivorontsov.tropa.ui.Root
import ru.ivanivorontsov.tropa.ui.TropaTheme
import ru.ivanivorontsov.tropa.ui.UiBus

class MainActivity : ComponentActivity() {
    private var lastAutoEnter: Boolean? = null
    private var lastAspect: Pair<Int, Int>? = null
    private var lastRect: Rect? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        PlayerRuntime.init(this)
        PipState.supported.value = pipSupported()
        PipState.inPip.value = isInPictureInPictureMode
        deliver(intent)
        setContent {
            TropaTheme {
                Root()
            }
        }
        // Keep the PiP window parameters (aspect ratio, auto-enter on Home) in
        // step with what is playing. Android 12+ then opens the miniature itself.
        lifecycleScope.launch {
            combine(PlayerRuntime.face, PlayerRuntime.leaveMode, PipState.sourceRect) { face, mode, _ ->
                val player = PlayerRuntime.player.value
                val size = player?.videoSize
                val aspect = PlaybackPolicy.pipAspect(size?.width ?: 0, size?.height ?: 0, size?.pixelWidthHeightRatio ?: 1f)
                val auto = PlaybackPolicy.shouldAutoEnterPip(mode, face.video, face.showPause, PipState.supported.value)
                auto to aspect
            }.collect { (auto, aspect) -> updatePipParams(auto, aspect) }
        }
    }

    // Watches the player folder while Тропа is on screen, so new media files show
    // up in the player right away, also when another app added them.
    private val folderWatcher by lazy { ru.ivanivorontsov.tropa.player.FolderWatcher(this) }

    override fun onResume() {
        super.onResume()
        folderWatcher.start()
    }

    override fun onPause() {
        folderWatcher.stop()
        super.onPause()
    }

    override fun onDestroy() {
        folderWatcher.stop()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        deliver(intent)
    }

    private fun deliver(intent: Intent?) {
        if (intent?.getStringExtra(EXTRA_OPEN) == "player") {
            UiBus.openPlayer.tryEmit(Unit)
        }
    }

    private fun pipSupported(): Boolean =
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun buildPipParams(auto: Boolean, aspect: Pair<Int, Int>): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(aspect.first, aspect.second))
        PipState.sourceRect.value?.takeIf { !it.isEmpty }?.let { builder.setSourceRectHint(it) }
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setAutoEnterEnabled(auto)
            builder.setSeamlessResizeEnabled(false)
        }
        return builder.build()
    }

    private fun currentAspect(): Pair<Int, Int> {
        val size = PlayerRuntime.player.value?.videoSize
        return PlaybackPolicy.pipAspect(size?.width ?: 0, size?.height ?: 0, size?.pixelWidthHeightRatio ?: 1f)
    }

    private fun updatePipParams(auto: Boolean, aspect: Pair<Int, Int>) {
        if (!PipState.supported.value) return
        val rect = PipState.sourceRect.value
        if (auto == lastAutoEnter && aspect == lastAspect && rect == lastRect) return
        val params = buildPipParams(auto, aspect)
        try {
            setPictureInPictureParams(params)
            lastAutoEnter = auto
            lastAspect = aspect
            lastRect = rect
        } catch (_: RuntimeException) {
            // IllegalArgumentException for an odd ratio or IllegalStateException
            // when the system has PiP disabled for Тропа: playback goes on.
        }
    }

    /** The miniature button in the player. Returns false when the system refuses. */
    fun enterPip(): Boolean {
        if (!PipState.supported.value) return false
        val params = buildPipParams(lastAutoEnter ?: false, currentAspect())
        return try {
            enterPictureInPictureMode(params)
        } catch (_: RuntimeException) {
            UiBus.messages.tryEmit("Миниатюра выключена в настройках Android для Тропы")
            false
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ enters PiP by itself (setAutoEnterEnabled); older versions need a call.
        if (Build.VERSION.SDK_INT >= 31) return
        val face = PlayerRuntime.face.value
        val action = PlaybackPolicy.onUserLeave(
            PlayerRuntime.leaveMode.value,
            face.video,
            face.showPause,
            PipState.supported.value,
            PipState.inPip.value,
        )
        if (action == LeaveAction.ENTER_PIP) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        PipState.inPip.value = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            UiBus.openPlayer.tryEmit(Unit)
        } else if (lifecycle.currentState == Lifecycle.State.CREATED) {
            // Left PiP while stopped: the user closed the window with its cross.
            if (PlaybackPolicy.onPipClosed(PlayerRuntime.face.value.video) == LeaveAction.PAUSE) {
                PlayerRuntime.pause()
                PlayerRuntime.setVideoEnabled(false)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // The picture is visible again: bring the video track back at the same position.
        PlayerRuntime.setVideoEnabled(true)
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        val power = getSystemService(POWER_SERVICE) as? PowerManager
        val action = PlaybackPolicy.onStop(
            mode = PlayerRuntime.leaveMode.value,
            video = PlayerRuntime.face.value.video,
            inPip = isInPictureInPictureMode,
            screenOn = power?.isInteractive ?: true,
        )
        when (action) {
            LeaveAction.PAUSE -> {
                PlayerRuntime.pause()
                PlayerRuntime.setVideoEnabled(false)
            }
            LeaveAction.AUDIO_ONLY -> PlayerRuntime.setVideoEnabled(false)
            LeaveAction.KEEP, LeaveAction.ENTER_PIP -> Unit
        }
    }

    companion object {
        const val EXTRA_OPEN = "open"
    }
}
