package ru.ivanivorontsov.tropa.player

/** Field the player queue is ordered by. */
enum class SortField(val id: String, val title: String) {
    DATE("date", "По дате"),
    NAME("name", "По имени"),
    SIZE("size", "По размеру"),
    ;

    companion object {
        fun from(id: String?): SortField? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Queue order chosen in the player. [ascending] means oldest / А→Я / smallest first.
 * Stored as "field:asc" or "field:desc" under [PlayerLibrary.PREF_SORT].
 */
data class QueueSort(val field: SortField, val ascending: Boolean) {
    fun encode(): String = "${field.id}:${if (ascending) "asc" else "desc"}"

    fun toggled(): QueueSort = copy(ascending = !ascending)

    /** Human direction label for the current field. */
    val directionTitle: String
        get() = when (this.field) {
            SortField.DATE -> if (ascending) "Сначала старые" else "Сначала новые"
            SortField.NAME -> if (ascending) "А → Я" else "Я → А"
            SortField.SIZE -> if (ascending) "Сначала маленькие" else "Сначала большие"
        }

    companion object {
        val DEFAULT = QueueSort(SortField.NAME, ascending = true)

        /** Natural first direction when the user picks a field: newest / А→Я / largest. */
        fun pick(field: SortField): QueueSort = QueueSort(field, ascending = field == SortField.NAME)

        fun decode(raw: String?): QueueSort {
            val parts = raw?.split(':') ?: return DEFAULT
            if (parts.size != 2) return DEFAULT
            val field = SortField.from(parts[0]) ?: return DEFAULT
            return when (parts[1]) {
                "asc" -> QueueSort(field, true)
                "desc" -> QueueSort(field, false)
                else -> DEFAULT
            }
        }
    }
}

/** What the sort needs to know about a media file; filled from java.io.File in the app. */
data class MediaEntry(val path: String, val name: String, val size: Long, val modified: Long)

/** Pure queue logic for the player: sorting, keeping the current track, folder fallback. */
object PlayerLibrary {
    const val PREF_FOLDER = "player_folder"
    const val PREF_SORT = "player_sort"

    /**
     * Stable ordering. Ties are broken by name and then path, so the same folder
     * always gives the same queue and the direction flip is an exact mirror.
     */
    fun sort(entries: List<MediaEntry>, sort: QueueSort): List<MediaEntry> {
        val byName = compareBy<MediaEntry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.path }
        val primary: Comparator<MediaEntry> = when (sort.field) {
            SortField.DATE -> compareBy<MediaEntry> { it.modified }.then(byName)
            SortField.NAME -> byName
            SortField.SIZE -> compareBy<MediaEntry> { it.size }.then(byName)
        }
        return entries.sortedWith(if (sort.ascending) primary else primary.reversed())
    }

    /** Index of [currentPath] in [ordered]; 0 when it is gone. */
    fun indexOf(ordered: List<MediaEntry>, currentPath: String?): Int =
        ordered.indexOfFirst { it.path == currentPath }.coerceAtLeast(0)

    /**
     * Moves that turn [current] into [target] with Player.moveMediaItem(from, to).
     * Moving items never stops the playing one, so the track keeps playing while
     * the queue is rebuilt. Both lists must contain the same ids.
     */
    fun planMoves(current: List<String>, target: List<String>): List<Pair<Int, Int>> {
        val work = current.toMutableList()
        val moves = mutableListOf<Pair<Int, Int>>()
        for (to in target.indices) {
            if (to >= work.size) break
            if (work[to] == target[to]) continue
            // Search only the unsorted tail, so duplicates already in place stay put.
            val from = (to until work.size).firstOrNull { work[it] == target[to] } ?: continue
            val item = work.removeAt(from)
            work.add(to, item)
            moves += from to to
        }
        return moves
    }

    /**
     * New files of the player folder that belong in the queue: in [folderMedia]
     * (already sorted), not yet in [queue], and not removed by the user with
     * «Убрать» ([dismissed]). Returned in the sorted order of [folderMedia].
     */
    fun newFiles(queue: List<String>, folderMedia: List<String>, dismissed: Set<String>): List<String> {
        val known = queue.toHashSet()
        return folderMedia.filter { it !in known && it !in dismissed }.distinct()
    }

    /**
     * Folder queue items whose file is gone (deleted, moved or renamed away) and
     * that are not playing now. Items from other folders («В очередь») and the
     * current track are kept, so playback never stops because of a refresh.
     */
    fun goneFiles(queue: List<String>, folder: String, folderMedia: List<String>, current: String?): List<String> {
        val present = folderMedia.toHashSet()
        val prefix = folder.trimEnd('/') + "/"
        return queue.filter { id ->
            id != current && id !in present && id.startsWith(prefix) && !id.substring(prefix.length).contains('/')
        }.distinct()
    }

    /** Applies [moves] to a list the same way ExoPlayer does; used by tests and as a check. */
    fun <T> applyMoves(list: List<T>, moves: List<Pair<Int, Int>>): List<T> {
        val work = list.toMutableList()
        moves.forEach { (from, to) -> work.add(to, work.removeAt(from)) }
        return work
    }

    /**
     * Folder to open in the player: the saved one if it still exists, otherwise its
     * nearest existing parent, otherwise [fallback]. A deleted folder or a removed
     * SD card therefore never crashes the player.
     */
    fun resolveFolder(saved: String?, fallback: String, isDirectory: (String) -> Boolean): String {
        var path = saved?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: return fallback
        while (path.isNotEmpty()) {
            if (isDirectory(path)) return path
            val cut = path.lastIndexOf('/')
            if (cut <= 0) break
            path = path.substring(0, cut)
        }
        return fallback
    }
}

/**
 * Colours of the round play/pause button. In the video overlay the button is
 * white; its icon used to take the theme's onAccent colour, which is white in the
 * light theme, so ▶ and ❚❚ vanished and the button was a plain white circle.
 * The icon colour is now chosen against the actual button colour.
 */
object PlayButtonStyle {
    const val WHITE = 0xFFFFFFFF.toInt()
    const val INK = 0xFF0D0D0F.toInt()

    /** Returns background to icon colour (ARGB ints). */
    fun colors(overVideo: Boolean, accent: Int, onAccent: Int): Pair<Int, Int> {
        val background = if (overVideo) WHITE else accent
        val icon = if (contrast(background, onAccent) >= 4.5) onAccent else bestInk(background)
        return background to icon
    }

    private fun bestInk(background: Int): Int =
        if (contrast(background, INK) >= contrast(background, WHITE)) INK else WHITE

    /** WCAG 2 contrast ratio between two opaque colours, 1..21. */
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun luminance(argb: Int): Double {
        fun channel(shift: Int): Double {
            val c = ((argb shr shift) and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    /** Which icon the button shows; mirrors PlayerFace.showPause. */
    fun showsPause(playWhenReady: Boolean, ended: Boolean, idle: Boolean): Boolean = playWhenReady && !ended && !idle
}
