package ru.ivanivorontsov.tropa.player

import android.graphics.Rect
import kotlinx.coroutines.flow.MutableStateFlow

/** Picture-in-picture state shared between MainActivity and the Compose screens. */
object PipState {
    val inPip = MutableStateFlow(false)
    val supported = MutableStateFlow(false)

    /** Where the video is drawn in the window: the PiP animation starts from it. */
    val sourceRect = MutableStateFlow<Rect?>(null)
}
