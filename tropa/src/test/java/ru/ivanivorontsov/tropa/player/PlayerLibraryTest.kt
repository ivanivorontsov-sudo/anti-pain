package ru.ivanivorontsov.tropa.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlayerLibraryTest {
    private val a = MediaEntry("/m/a.mp3", "a.mp3", size = 300, modified = 2_000)
    private val b = MediaEntry("/m/B.mp3", "B.mp3", size = 100, modified = 3_000)
    private val c = MediaEntry("/m/c.mp4", "c.mp4", size = 200, modified = 1_000)
    private val all = listOf(c, a, b)

    private fun names(list: List<MediaEntry>) = list.map { it.name }

    // --- sorting in both directions ---

    @Test
    fun sortByDateBothWays() {
        assertEquals(listOf("c.mp4", "a.mp3", "B.mp3"), names(PlayerLibrary.sort(all, QueueSort(SortField.DATE, true))))
        assertEquals(listOf("B.mp3", "a.mp3", "c.mp4"), names(PlayerLibrary.sort(all, QueueSort(SortField.DATE, false))))
    }

    @Test
    fun sortByNameBothWaysIgnoringCase() {
        assertEquals(listOf("a.mp3", "B.mp3", "c.mp4"), names(PlayerLibrary.sort(all, QueueSort(SortField.NAME, true))))
        assertEquals(listOf("c.mp4", "B.mp3", "a.mp3"), names(PlayerLibrary.sort(all, QueueSort(SortField.NAME, false))))
    }

    @Test
    fun sortBySizeBothWays() {
        assertEquals(listOf("B.mp3", "c.mp4", "a.mp3"), names(PlayerLibrary.sort(all, QueueSort(SortField.SIZE, true))))
        assertEquals(listOf("a.mp3", "c.mp4", "B.mp3"), names(PlayerLibrary.sort(all, QueueSort(SortField.SIZE, false))))
    }

    @Test
    fun tiesAreStableAndDirectionIsAnExactMirror() {
        val same = listOf(
            MediaEntry("/x/b", "b", 1, 5), MediaEntry("/x/a", "a", 1, 5), MediaEntry("/y/a", "a", 1, 5),
        )
        SortField.entries.forEach { field ->
            val up = PlayerLibrary.sort(same, QueueSort(field, true))
            val down = PlayerLibrary.sort(same, QueueSort(field, false))
            assertEquals(listOf("/x/a", "/y/a", "/x/b"), up.map { it.path })
            assertEquals(up.reversed(), down)
        }
    }

    @Test
    fun pickingAFieldStartsWithTheNaturalDirection() {
        assertEquals(QueueSort(SortField.DATE, false), QueueSort.pick(SortField.DATE))
        assertEquals(QueueSort(SortField.NAME, true), QueueSort.pick(SortField.NAME))
        assertEquals(QueueSort(SortField.SIZE, false), QueueSort.pick(SortField.SIZE))
        assertEquals(QueueSort(SortField.DATE, true), QueueSort.pick(SortField.DATE).toggled())
        assertEquals("Сначала новые", QueueSort(SortField.DATE, false).directionTitle)
        assertEquals("Я → А", QueueSort(SortField.NAME, false).directionTitle)
        assertEquals("Сначала маленькие", QueueSort(SortField.SIZE, true).directionTitle)
    }

    // --- remembering the order ---

    @Test
    fun sortSurvivesSaveAndRestore() {
        SortField.entries.forEach { field ->
            listOf(true, false).forEach { asc ->
                val sort = QueueSort(field, asc)
                assertEquals(sort, QueueSort.decode(sort.encode()))
            }
        }
        assertEquals("date:desc", QueueSort(SortField.DATE, false).encode())
    }

    @Test
    fun brokenSavedSortFallsBackToDefault() {
        listOf(null, "", "date", "date:up", "weight:asc", "a:b:c").forEach {
            assertEquals(QueueSort.DEFAULT, QueueSort.decode(it))
        }
    }

    // --- remembering the folder ---

    @Test
    fun savedFolderIsRestoredWhenItExists() {
        val dirs = setOf("/sd", "/sd/Music", "/sd/Music/Rock")
        assertEquals("/sd/Music/Rock", PlayerLibrary.resolveFolder("/sd/Music/Rock", "/sd") { it in dirs })
        assertEquals("/sd/Music/Rock", PlayerLibrary.resolveFolder("/sd/Music/Rock/", "/sd") { it in dirs })
    }

    @Test
    fun deletedFolderFallsBackToNearestParentOrDefault() {
        val dirs = setOf("/sd", "/sd/Music")
        assertEquals("/sd/Music", PlayerLibrary.resolveFolder("/sd/Music/Gone/Deeper", "/sd") { it in dirs })
        assertEquals("/sd", PlayerLibrary.resolveFolder("/removed-card/Music", "/sd") { it in dirs })
        assertEquals("/sd", PlayerLibrary.resolveFolder(null, "/sd") { it in dirs })
        assertEquals("/sd", PlayerLibrary.resolveFolder("", "/sd") { it in dirs })
    }

    @Test
    fun realFolderOnDisk() {
        val root = kotlin.io.path.createTempDirectory("tropa").toFile()
        try {
            val music = File(root, "Music").apply { mkdirs() }
            assertEquals(music.absolutePath, PlayerLibrary.resolveFolder(music.absolutePath, root.absolutePath) { File(it).isDirectory })
            music.deleteRecursively()
            assertEquals(root.absolutePath, PlayerLibrary.resolveFolder(music.absolutePath, "/fallback") { File(it).isDirectory })
        } finally {
            root.deleteRecursively()
        }
    }

    // --- rebuilding the queue without losing the current track ---

    @Test
    fun movesRebuildQueueAndKeepCurrentTrack() {
        val queue = listOf("c", "a", "b", "e", "d")
        val playing = "b"
        val target = queue.sorted()
        val moves = PlayerLibrary.planMoves(queue, target)
        val result = PlayerLibrary.applyMoves(queue, moves)
        assertEquals(target, result)
        // The item itself is moved, never removed: ExoPlayer keeps playing it.
        assertTrue(result.contains(playing))
        assertEquals(1, result.indexOf(playing))
    }

    @Test
    fun movesForEveryOrderOfASmallQueue() {
        val items = listOf("1", "2", "3", "4")
        fun perms(list: List<String>): List<List<String>> =
            if (list.size <= 1) listOf(list) else list.flatMap { x -> perms(list - x).map { listOf(x) + it } }
        perms(items).forEach { from ->
            perms(items).forEach { to ->
                assertEquals(to, PlayerLibrary.applyMoves(from, PlayerLibrary.planMoves(from, to)))
            }
        }
    }

    @Test
    fun alreadySortedQueueNeedsNoMoves() {
        assertTrue(PlayerLibrary.planMoves(listOf("a", "b"), listOf("a", "b")).isEmpty())
    }

    @Test
    fun duplicatesInQueueAreHandled() {
        val from = listOf("a", "b", "a", "c")
        val to = listOf("a", "a", "b", "c")
        assertEquals(to, PlayerLibrary.applyMoves(from, PlayerLibrary.planMoves(from, to)))
    }

    @Test
    fun indexOfCurrentAfterSort() {
        val sorted = PlayerLibrary.sort(all, QueueSort(SortField.SIZE, false))
        assertEquals(2, PlayerLibrary.indexOf(sorted, "/m/B.mp3"))
        assertEquals(0, PlayerLibrary.indexOf(sorted, "/m/missing.mp3"))
    }

    // --- play / pause button ---

    private val darkAccent = 0xFFFFFFFF.toInt()
    private val darkOnAccent = 0xFF0D0D0F.toInt()
    private val lightAccent = 0xFF0D0D0F.toInt()
    private val lightOnAccent = 0xFFFFFFFF.toInt()

    @Test
    fun oldLightThemeVideoButtonWasWhiteOnWhite() {
        // The bug: white button over video with the light theme's white onAccent icon.
        assertEquals(1.0, PlayButtonStyle.contrast(PlayButtonStyle.WHITE, lightOnAccent), 0.001)
    }

    @Test
    fun playButtonIconIsAlwaysReadable() {
        listOf(darkAccent to darkOnAccent, lightAccent to lightOnAccent).forEach { (accent, onAccent) ->
            listOf(true, false).forEach { overVideo ->
                val (bg, icon) = PlayButtonStyle.colors(overVideo, accent, onAccent)
                assertTrue("contrast for video=$overVideo", PlayButtonStyle.contrast(bg, icon) >= 4.5)
            }
        }
        val (bg, icon) = PlayButtonStyle.colors(true, lightAccent, lightOnAccent)
        assertEquals(PlayButtonStyle.WHITE, bg)
        assertEquals(PlayButtonStyle.INK, icon)
    }

    @Test
    fun audioButtonKeepsThemeColours() {
        assertEquals(lightAccent to lightOnAccent, PlayButtonStyle.colors(false, lightAccent, lightOnAccent))
        assertEquals(darkAccent to darkOnAccent, PlayButtonStyle.colors(false, darkAccent, darkOnAccent))
    }

    @Test
    fun buttonShowsPauseOnlyWhilePlaybackIsWanted() {
        assertTrue(PlayButtonStyle.showsPause(playWhenReady = true, ended = false, idle = false))
        assertFalse(PlayButtonStyle.showsPause(playWhenReady = false, ended = false, idle = false))
        assertFalse(PlayButtonStyle.showsPause(playWhenReady = true, ended = true, idle = false))
        assertFalse(PlayButtonStyle.showsPause(playWhenReady = true, ended = false, idle = true))
    }
}
