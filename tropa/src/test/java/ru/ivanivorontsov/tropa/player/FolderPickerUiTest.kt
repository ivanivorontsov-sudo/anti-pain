package ru.ivanivorontsov.tropa.player

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.ivanivorontsov.tropa.ui.TropaTheme
import java.io.File

/**
 * Runs the real folder picker (Compose dialog + LazyColumn) under Robolectric:
 * open it, walk into folders, go up, use a quick place and play a folder.
 * In 1.1.4 tapping any folder crashed the app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FolderPickerUiTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var root: File

    @Before
    fun setUp() {
        root = kotlin.io.path.createTempDirectory("tropa-ui").toFile()
        File(root, "Alpha/Deep").mkdirs()
        File(root, "Beta").mkdirs()
        File(root, "Alpha/song one.mp3").writeBytes(ByteArray(10))
        File(root, "Alpha/clip.mp4").writeBytes(ByteArray(20))
        File(root, "Alpha/notes.txt").writeText("x")
        File(root, "Beta/b.mp3").writeBytes(ByteArray(5))
        PlayerRuntime.rememberFolder(root)
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun waitText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun walkFoldersUpAndBackWithoutCrash() {
        var closed = 0
        compose.setContent { TropaTheme { FolderPickerDialog { closed++ } } }
        waitText("📁 Alpha")
        compose.onNodeWithText("📁 Alpha").performClick()
        waitText("📁 Deep")
        compose.onNodeWithText("♪ song one.mp3").assertExists()
        compose.onNodeWithText("♪ notes.txt").assertDoesNotExist()
        compose.onNodeWithText("📁 Deep").performClick()
        waitText("Здесь нет папок и медиафайлов")
        compose.onNodeWithText("↑ Наверх").performClick()
        waitText("📁 Deep")
        compose.onNodeWithText("↑ Наверх").performClick()
        waitText("📁 Beta")
        // Rapid taps: the list must survive the folder changing under it.
        compose.onNodeWithText("📁 Beta").performClick()
        waitText("♪ b.mp3")
        compose.onNodeWithText("↑ Наверх").performClick()
        compose.onNodeWithText("📁 Alpha").performClick()
        waitText("Играть эту папку (2)")
        assertEquals(0, closed)
    }

    @Test
    fun playFolderClosesDialogAndRemembersFolder() {
        var closed = 0
        compose.setContent { TropaTheme { FolderPickerDialog { closed++ } } }
        waitText("📁 Beta")
        compose.onNodeWithText("📁 Beta").performClick()
        waitText("Играть эту папку (1)")
        compose.onNodeWithText("Играть эту папку (1)").performClick()
        compose.waitForIdle()
        assertEquals(1, closed)
        assertEquals(File(root, "Beta").absolutePath, PlayerRuntime.folder.value)
    }

    @Test
    fun quickPlacesDoNotCrash() {
        compose.setContent { TropaTheme { FolderPickerDialog { } } }
        waitText("Папка для плеера")
        listOf("Память", "Музыка", "Видео", "Загрузки").forEach { title ->
            compose.onNodeWithText(title).performClick()
            compose.waitForIdle()
        }
    }

    @Test
    fun libraryControlsOpenPicker() {
        compose.setContent { TropaTheme { LibraryControls(light = false) } }
        compose.onNodeWithText("Выбрать папку").performClick()
        waitText("Папка для плеера")
        compose.onNodeWithText("По дате").performClick()
        compose.waitForIdle()
    }
}
