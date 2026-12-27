package ru.ivanivorontsov.tropa.ui

import kotlinx.coroutines.flow.MutableSharedFlow

object UiBus {
    val openPlayer = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
}
