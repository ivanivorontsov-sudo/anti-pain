package ru.ivanivorontsov.tropa.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Counter of changes to files on the phone: raised by the file manager after it
 * copies, moves, renames or deletes something, and by the folder watchers of the
 * player. Screens that list files re-read their folder when it changes.
 */
object LibraryChanges {
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision

    fun bump() {
        _revision.value = _revision.value + 1
    }
}
