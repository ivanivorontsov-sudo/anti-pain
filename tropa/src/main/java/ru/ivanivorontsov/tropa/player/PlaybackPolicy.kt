package ru.ivanivorontsov.tropa.player

/**
 * What the video player does when the user leaves Тропа (Home, app switch,
 * screen lock). Stored in preferences under [PlaybackPolicy.PREF_LEAVE_MODE].
 */
enum class LeaveMode(val id: String, val title: String) {
    /** Picture-in-picture when leaving with Home; sound keeps playing when the screen locks. */
    PIP("pip", "Миниатюра"),

    /** No window: only the sound keeps playing in the background and on the lock screen. */
    BACKGROUND("background", "Звук в фоне"),

    /** Video stops when the user leaves Тропа or locks the screen. Music is never paused. */
    PAUSE("pause", "Пауза");

    companion object {
        val DEFAULT = PIP

        fun from(id: String?): LeaveMode = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** What the activity must do with the running player. */
enum class LeaveAction {
    /** Nothing changes: music, or a picture-in-picture window that is still on screen. */
    KEEP,

    /** Open the picture-in-picture window. */
    ENTER_PIP,

    /** Keep playing, but release the video decoder: only the sound is needed now. */
    AUDIO_ONLY,

    /** Pause the player and release the video decoder. */
    PAUSE,
}

/**
 * Pure decisions about leaving and returning to the player. Kept free of Android
 * classes so every branch is covered by JVM unit tests.
 */
object PlaybackPolicy {
    const val PREF_LEAVE_MODE = "leave_mode"

    /** PiP aspect ratio limits enforced by Android (about 1:2.39 .. 2.39:1). */
    private const val MAX_RATIO = 2.39f
    private const val MIN_RATIO = 1f / 2.39f

    /** Whether Android 12+ may enter PiP on its own when the user swipes home. */
    fun shouldAutoEnterPip(mode: LeaveMode, video: Boolean, playing: Boolean, pipSupported: Boolean): Boolean =
        mode == LeaveMode.PIP && video && playing && pipSupported

    /** Called from onUserLeaveHint (Home / Recents), only before Android 12. */
    fun onUserLeave(mode: LeaveMode, video: Boolean, playing: Boolean, pipSupported: Boolean, inPip: Boolean): LeaveAction =
        if (!inPip && shouldAutoEnterPip(mode, video, playing, pipSupported)) LeaveAction.ENTER_PIP else LeaveAction.KEEP

    /**
     * Called from onStop: the activity is no longer visible, or the screen locked.
     *
     * - Music always keeps playing.
     * - If a PiP window is open and the screen is on, the window is still visible:
     *   nothing changes (closing the window is reported by [onPipClosed]).
     * - Otherwise the video surface is gone. In [LeaveMode.PAUSE] the video stops,
     *   in any other mode the sound continues without the video decoder.
     */
    fun onStop(mode: LeaveMode, video: Boolean, inPip: Boolean, screenOn: Boolean): LeaveAction {
        if (!video) return LeaveAction.KEEP
        if (inPip && screenOn) return LeaveAction.KEEP
        return if (mode == LeaveMode.PAUSE) LeaveAction.PAUSE else LeaveAction.AUDIO_ONLY
    }

    /** The user closed the PiP window with its cross: the video stops, as in every Android player. */
    fun onPipClosed(video: Boolean): LeaveAction = if (video) LeaveAction.PAUSE else LeaveAction.KEEP

    /**
     * PiP aspect ratio as an integer pair accepted by android.util.Rational.
     * Unknown size gives 16:9. Extreme ratios are clamped to Android's limits,
     * otherwise setPictureInPictureParams throws IllegalArgumentException.
     */
    fun pipAspect(width: Int, height: Int, pixelRatio: Float = 1f): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 16 to 9
        val par = if (pixelRatio.isFinite() && pixelRatio > 0f) pixelRatio else 1f
        val ratio = (width * par) / height
        return when {
            ratio > MAX_RATIO -> 239 to 100
            ratio < MIN_RATIO -> 100 to 239
            else -> (width * par * 1000).toInt().coerceAtLeast(1) to (height * 1000)
        }
    }

    /**
     * Where to go after a playback error so a broken or unsupported file does not
     * leave the player stuck. Returns the next playable index, or null to stop.
     * [failedInRow] counts errors since the last successful playback; once every
     * item failed, playback stops instead of looping forever.
     */
    fun nextAfterError(index: Int, count: Int, failedInRow: Int, repeatAll: Boolean): Int? {
        if (count <= 1 || failedInRow >= count) return null
        val next = index + 1
        return when {
            next < count -> next
            repeatAll -> 0
            else -> null
        }
    }

    /**
     * BitmapFactory inSampleSize for embedded cover art, so a huge picture in a
     * file tag cannot exhaust memory. Power of two, at least 1.
     */
    fun sampleSize(width: Int, height: Int, target: Int = 1024): Int {
        if (width <= 0 || height <= 0 || target <= 0) return 1
        var sample = 1
        while (width / (sample * 2) >= target || height / (sample * 2) >= target) sample *= 2
        return sample
    }
}
