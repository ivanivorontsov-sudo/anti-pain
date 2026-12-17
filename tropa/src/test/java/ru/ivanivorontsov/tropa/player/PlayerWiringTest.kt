package ru.ivanivorontsov.tropa.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards against the crash causes found in the player: they live in the manifest
 * and in Android wiring that a JVM test cannot run, so the source is checked.
 */
class PlayerWiringTest {
    private fun read(path: String): String {
        val candidates = listOf(File(path), File("tropa", path))
        return candidates.first { it.isFile }.readText()
    }

    private val manifest by lazy { read("src/main/AndroidManifest.xml") }
    private val screen by lazy { read("src/main/java/ru/ivanivorontsov/tropa/player/PlayerScreen.kt") }
    private val runtime by lazy { read("src/main/java/ru/ivanivorontsov/tropa/player/PlayerRuntime.kt") }
    private val service by lazy { read("src/main/java/ru/ivanivorontsov/tropa/player/PlaybackService.kt") }
    private val activity by lazy { read("src/main/java/ru/ivanivorontsov/tropa/MainActivity.kt") }
    private val layout by lazy { read("src/main/res/layout/view_player.xml") }

    @Test
    fun activitySupportsMiniatureWithoutRecreation() {
        assertTrue(manifest.contains("android:supportsPictureInPicture=\"true\""))
        // Rotation and PiP resize must not recreate the activity (lost state, leaked views).
        listOf("orientation", "screenSize", "smallestScreenSize", "screenLayout").forEach {
            assertTrue("configChanges lacks $it", Regex("android:configChanges=\"[^\"]*\\b$it\\b").containsMatchIn(manifest))
        }
    }

    @Test
    fun backgroundServiceIsAMediaPlaybackForegroundService() {
        assertTrue(manifest.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"))
        assertTrue(manifest.contains("android:foregroundServiceType=\"mediaPlayback\""))
        assertTrue(manifest.contains("androidx.media3.session.MediaSessionService"))
    }

    @Test
    fun playerViewIsReleasedWithItsComposable() {
        assertTrue(screen.contains("onRelease = { view -> view.player = null }"))
    }

    @Test
    fun videoUsesSurfaceView() {
        assertTrue(layout.contains("app:surface_type=\"surface_view\""))
    }

    @Test
    fun serviceIsNeverStartedDirectlyFromScreens() {
        assertFalse(screen.contains("startService("))
        assertTrue(runtime.contains("catch (_: IllegalStateException)"))
    }

    @Test
    fun decoderFallbackAndForegroundRefusalAreHandled() {
        assertTrue(service.contains("setEnableDecoderFallback(true)"))
        assertTrue(service.contains("onForegroundServiceStartNotAllowedException"))
    }

    @Test
    fun playbackErrorsAreRecovered() {
        assertTrue(runtime.contains("override fun onPlayerError"))
        assertTrue(runtime.contains("PlaybackPolicy.nextAfterError"))
    }

    @Test
    fun folderIsListedOffTheMainThreadAndTextViewerSurvivesUnreadableFiles() {
        val vm = read("src/main/java/ru/ivanivorontsov/tropa/files/FilesViewModel.kt")
        val play = vm.substringAfter("fun play(file: File)").substringBefore("fun enqueue(")
        assertTrue(play.contains("Dispatchers.IO"))
        val files = read("src/main/java/ru/ivanivorontsov/tropa/files/FilesScreen.kt")
        val viewer = files.substringAfter("private fun TextViewer(").substringBefore("private fun crumbFiles(")
        assertTrue(viewer.contains("catch (error: Exception)"))
    }

    @Test
    fun folderAndSortAreRememberedAndRestored() {
        val init = runtime.substringAfter("fun init(context: Context)").substringBefore("// --- folder and order")
        assertTrue(init.contains("PlayerLibrary.PREF_FOLDER"))
        assertTrue(init.contains("QueueSort.decode"))
        assertTrue(runtime.contains("putString(PlayerLibrary.PREF_FOLDER"))
        assertTrue(runtime.contains("putString(PlayerLibrary.PREF_SORT, sort.encode())"))
        assertTrue(service.contains("restoreFolder(player)"))
        assertTrue(service.contains("PlayerRuntime.resort()"))
        // Re-sorting moves items instead of replacing the queue, so the track keeps playing.
        assertTrue(runtime.contains("current.moveMediaItem(from, to)"))
    }

    @Test
    fun playButtonUsesContrastColoursAndRecoversFromIdle() {
        assertTrue(screen.contains("PlayButtonStyle.colors("))
        assertFalse(screen.contains("tint = colors.onAccent"))
        assertTrue(runtime.contains("current.playbackState == Player.STATE_IDLE && current.mediaItemCount > 0) current.prepare()"))
    }

    @Test
    fun folderListNeverRereadsNullableStateInsideLazyItems() {
        // 1.1.4 crash: items(view!!.dirs) inside LazyColumn -> NullPointerException on folder tap.
        val ui = read("src/main/java/ru/ivanivorontsov/tropa/player/PlayerLibraryUi.kt")
        assertFalse(Regex("items\\([^)]*!!").containsMatchIn(ui))
        assertFalse(ui.contains("view!!.dirs"))
        assertTrue(ui.contains("val shown = view"))
    }

    @Test
    fun videoDecoderFollowsVisibility() {
        assertTrue(activity.contains("override fun onStop()"))
        assertTrue(activity.contains("override fun onStart()"))
        assertTrue(activity.contains("PlayerRuntime.setVideoEnabled(true)"))
        assertTrue(activity.contains("isChangingConfigurations"))
        assertTrue(activity.contains("setAutoEnterEnabled"))
    }
}
