package ru.ivanivorontsov.tropa.player

import android.os.Looper
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import ru.ivanivorontsov.tropa.ui.TropaTheme
import java.io.File
import java.time.Duration

/**
 * New media files of the player folder appear in the player queue by themselves:
 * after Тропа copied them, after another app wrote them, and in the folder picker.
 * The current track keeps playing at its position.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NewFilesInPlayerTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var root: File
    private lateinit var music: File
    private lateinit var player: ExoPlayer
    private lateinit var scope: CoroutineScope

    private fun song(name: String, size: Int = 64): File = File(music, name).apply { writeBytes(ByteArray(size)) }

    private fun queue(): List<String> = buildList {
        for (i in 0 until player.mediaItemCount) add(File(player.getMediaItemAt(i).mediaId).name)
    }

    private fun idle(ms: Long = 50) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("Timed out: $what; queue=" + queue())
    }

    @Before
    fun setUp() {
        root = kotlin.io.path.createTempDirectory("tropa-new").toFile()
        music = File(root, "Music").apply { mkdirs() }
        song("a.mp3")
        song("c.mp3")
        val app = RuntimeEnvironment.getApplication()
        PlayerRuntime.init(app)
        PlayerRuntime.setSort(QueueSort(SortField.NAME, ascending = true))
        player = ExoPlayer.Builder(app).build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        PlayerRuntime.attach(app, player, scope)
    }

    @After
    fun tearDown() {
        PlayerRuntime.detach()
        player.release()
        scope.cancel()
        root.deleteRecursively()
    }

    private fun playMusicFolder() {
        PlayerRuntime.playFolder(RuntimeEnvironment.getApplication(), music, PlayerRuntime.mediaIn(music))
        idle()
        assertEquals(listOf("a.mp3", "c.mp3"), queue())
    }

    @Test
    fun pureQueueRules() {
        val q = listOf("/m/a.mp3", "/m/c.mp3", "/other/x.mp3")
        assertEquals(listOf("/m/b.mp3"), PlayerLibrary.newFiles(q, listOf("/m/a.mp3", "/m/b.mp3", "/m/c.mp3"), emptySet()))
        assertEquals(emptyList<String>(), PlayerLibrary.newFiles(q, listOf("/m/a.mp3", "/m/b.mp3"), setOf("/m/b.mp3")))
        // Gone: deleted folder file; not the current one, not a file from another folder, not a subfolder.
        assertEquals(
            listOf("/m/c.mp3"),
            PlayerLibrary.goneFiles(q + "/m/sub/d.mp3", "/m", listOf("/m/a.mp3"), current = null),
        )
        assertEquals(emptyList<String>(), PlayerLibrary.goneFiles(q, "/m", listOf("/m/a.mp3"), current = "/m/c.mp3"))
    }

    @Test
    fun fileCopiedByTropaAppearsInQueueWithoutStoppingPlayback() {
        playMusicFolder()
        player.seekTo(1, 0L)
        idle()
        val playingBefore = player.currentMediaItem?.mediaId
        assertEquals("c.mp3", File(playingBefore!!).name)

        // Тропа copies a new song into the player folder.
        song("b.mp3")
        LibraryChanges.bump()
        PlayerRuntime.syncLibrary()
        waitUntil("b.mp3 in queue") { "b.mp3" in queue() }

        assertEquals(listOf("a.mp3", "b.mp3", "c.mp3"), queue())
        assertEquals(playingBefore, player.currentMediaItem?.mediaId)
        assertEquals(1, player.currentMediaItemIndex.let { if (queue()[it] == "c.mp3") 1 else -1 })
        assertTrue(player.playWhenReady)
        assertEquals(music.absolutePath, PlayerRuntime.folder.value)
        assertEquals(QueueSort(SortField.NAME, true), PlayerRuntime.sort.value)
    }

    @Test
    fun fileWrittenByAnotherAppIsNoticedByTheFolderWatcher() {
        playMusicFolder()
        val watcher = FolderWatcher(RuntimeEnvironment.getApplication())
        watcher.start()
        try {
            idle(600)
            // Another app saves a video into the folder; nothing in Тропа is told.
            File(music, "clip.mp4").writeBytes(ByteArray(128))
            waitUntil("clip.mp4 in queue") { "clip.mp4" in queue() }
            assertEquals(queue().toString(), 3, queue().size)

            // Deleted by another app: leaves the queue, the others stay.
            assertTrue(File(music, "a.mp3").delete())
            waitUntil("a.mp3 gone") { "a.mp3" !in queue() }
            assertTrue("c.mp3" in queue())
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun removedTrackDoesNotComeBackAndRenamedFileIsReplaced() {
        playMusicFolder()
        PlayerRuntime.removeFromQueue(0)
        idle()
        assertEquals(listOf("c.mp3"), queue())
        PlayerRuntime.syncLibrary()
        idle(300)
        assertEquals(listOf("c.mp3"), queue())

        assertTrue(File(music, "c.mp3").renameTo(File(music, "d.mp3")))
        PlayerRuntime.syncLibrary()
        waitUntil("d.mp3 in queue") { "d.mp3" in queue() }
        // The playing track (old name) is kept so playback is not cut.
        assertTrue("c.mp3" in queue())
    }

    @Test
    fun emptyPlayerShowsFolderFilesAddedLater() {
        PlayerRuntime.rememberFolder(music)
        idle()
        assertEquals(0, player.mediaItemCount)
        song("b.mp3")
        PlayerRuntime.syncLibrary()
        waitUntil("folder loaded") { player.mediaItemCount == 3 }
        assertEquals(listOf("a.mp3", "b.mp3", "c.mp3"), queue())
        assertFalse(player.playWhenReady)
    }

    @Test
    fun folderPickerShowsNewFileWhileOpen() {
        PlayerRuntime.rememberFolder(music)
        compose.setContent { TropaTheme { FolderPickerDialog { } } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("♪ a.mp3").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("♪ b.mp3").assertDoesNotExist()
        song("b.mp3")
        LibraryChanges.bump()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("♪ b.mp3").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Играть эту папку (3)").assertExists()
    }
}
