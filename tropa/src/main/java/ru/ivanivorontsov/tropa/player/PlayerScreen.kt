package ru.ivanivorontsov.tropa.player

import android.app.Activity
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.view.LayoutInflater
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.ivanivorontsov.tropa.MainActivity
import ru.ivanivorontsov.tropa.R
import ru.ivanivorontsov.tropa.ui.LocalTropaColors
import ru.ivanivorontsov.tropa.ui.formatTime
import kotlin.math.abs

@Composable
fun MiniPlayer(onOpen: () -> Unit) {
    val face by PlayerRuntime.face.collectAsState()
    if (!face.active) return
    val colors = LocalTropaColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .background(colors.surface)
            .clickable(onClick = onOpen)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(colors.elevated),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = colors.text)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(face.title, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(face.artist, color = colors.secondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        androidx.compose.material3.IconButton(onClick = { PlayerRuntime.toggle() }) {
            if (face.showPause) {
                Icon(
                    painter = androidx.compose.ui.res.painterResource(R.drawable.ic_pause),
                    contentDescription = "Пауза",
                    tint = colors.text,
                )
            } else {
                Icon(Icons.Filled.PlayArrow, contentDescription = "Слушать", tint = colors.text)
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(onFullscreen: (Boolean) -> Unit) {
    val context = LocalContext.current
    val colors = LocalTropaColors.current
    val player = PlayerRuntime.player.collectAsState().value
    val face by PlayerRuntime.face.collectAsState()
    val inPip by PipState.inPip.collectAsState()
    val pipSupported by PipState.supported.collectAsState()
    val leaveMode by PlayerRuntime.leaveMode.collectAsState()
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        if (player == null) PlayerRuntime.ensureService(context)
    }
    if (!face.active || player == null) {
        EmptyPlayer()
        return
    }
    val video = face.video
    val playing = face.showPause
    var showControls by remember(player) { mutableStateOf(true) }
    // Saveable so a rotation or a theme switch keeps the chosen layout.
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var zoom by rememberSaveable { mutableStateOf(false) }
    var showLibrary by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(fullscreen) { onFullscreen(fullscreen) }
    DisposableEffect(Unit) {
        onDispose { onFullscreen(false) }
    }
    DisposableEffect(fullscreen) {
        val activity = context as Activity
        activity.requestedOrientation = if (fullscreen) {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        val insets = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (fullscreen) {
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            insets.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(video, playing) {
        val window = (context as Activity).window
        if (video && playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(showControls, video, playing, showLibrary) {
        if (showControls && video && playing && !showLibrary) {
            delay(3200)
            showControls = false
        }
    }
    if (video) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            // The same VideoStage node stays in the tree when PiP opens, so the
            // surface is not recreated and the picture does not blink.
            VideoStage(player, zoom, interactive = !inPip) { showControls = !showControls }
            if (showControls && !inPip) {
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(face.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Transport(face, light = true)
                    ScrollChips {
                        Chip("Во весь экран", fullscreen) { fullscreen = !fullscreen }
                        Chip(if (zoom) "Заполнить" else "Вместить", zoom) { zoom = !zoom }
                        if (pipSupported) {
                            Chip("Миниатюра", false) { (context as? MainActivity)?.enterPip() }
                        }
                        Chip("Папка и порядок", showLibrary) { showLibrary = !showLibrary }
                    }
                    if (showLibrary) {
                        Spacer(Modifier.height(8.dp))
                        LibraryControls(light = true)
                    }
                    Spacer(Modifier.height(8.dp))
                    LeaveModeChips(leaveMode, pipSupported)
                }
            }
            if (face.buffering && !inPip) {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White, strokeWidth = 2.dp)
            }
        }
    } else {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Artwork(player, face.trackIndex)
            Spacer(Modifier.height(20.dp))
            Text(face.title, style = MaterialTheme.typography.headlineLarge, color = colors.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(face.artist, color = colors.secondary, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(8.dp))
            Transport(face, light = false)
            OptionRow(face)
            Queue(face)
        }
    }
}

/** "When leaving Тропа" choice: miniature, sound in the background, or pause. */
@Composable
private fun LeaveModeChips(mode: LeaveMode, pipSupported: Boolean) {
    Text("При выходе из Тропы", color = Color(0xFFBDBDBD), fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
    ScrollChips {
        LeaveMode.entries.forEach { item ->
            if (item != LeaveMode.PIP || pipSupported) {
                Chip(item.title, mode == item) { PlayerRuntime.setLeaveMode(item) }
            }
        }
    }
}

@Composable
private fun EmptyPlayer() {
    val colors = LocalTropaColors.current
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Плеер", style = MaterialTheme.typography.headlineLarge, color = colors.text)
        Text(
            "Откройте песню или видео в файлах или выберите папку здесь. Тропа возьмёт в очередь всю папку и запомнит место.",
            color = colors.secondary,
            modifier = Modifier.padding(top = 8.dp),
        )
        Spacer(Modifier.height(16.dp))
        LibraryControls(light = false)
    }
}

@Composable
private fun Artwork(player: Player, track: Int) {
    val colors = LocalTropaColors.current
    val bytes = player.mediaMetadata.artworkData
    val image = remember(bytes, track) { decodeArtwork(bytes) }
    Box(
        Modifier
            .fillMaxWidth()
            .height(280.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(colors.elevated),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            androidx.compose.foundation.Image(
                bitmap = image,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Text(
                player.mediaMetadata.title?.toString()?.firstOrNull()?.uppercase() ?: "Т",
                color = colors.secondary,
                fontSize = 72.sp,
            )
        }
    }
}

@Composable
private fun Transport(face: PlayerFace, light: Boolean) {
    val colors = LocalTropaColors.current
    val ink = if (light) Color.White else colors.text
    val muted = if (light) Color(0xFFBDBDBD) else colors.secondary
    var scrub by remember(face.trackIndex) { mutableStateOf<Float?>(null) }
    val duration = face.durationMs.coerceAtLeast(0L)
    val position = face.positionMs.coerceAtLeast(0L)
    val range = duration.coerceAtLeast(1L).toFloat()
    val shown = (scrub ?: position.toFloat()).coerceIn(0f, range)
    Slider(
        value = if (duration == 0L) 0f else shown,
        onValueChange = { scrub = it },
        onValueChangeFinished = {
            scrub?.let { PlayerRuntime.player.value?.seekTo(it.toLong()) }
            scrub = null
        },
        enabled = duration > 0L,
        valueRange = 0f..range,
        colors = SliderDefaults.colors(
            thumbColor = ink,
            activeTrackColor = ink,
            inactiveTrackColor = if (light) Color(0xFF3A3A3A) else colors.border,
        ),
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(formatTime(if (scrub != null) scrub!!.toLong() else position), color = muted, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        Text("−${formatTime((duration - (scrub?.toLong() ?: position)).coerceAtLeast(0L))}", color = muted, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.IconButton(onClick = { PlayerRuntime.player.value?.seekToPreviousMediaItem() }) {
            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_prev), contentDescription = "Предыдущее", tint = ink)
        }
        // Over video the button is white. Its icon used the theme's onAccent, which is
        // white in the light theme: ▶ and ❚❚ were invisible. Pick the icon colour
        // against the real button colour instead.
        val (buttonArgb, iconArgb) = PlayButtonStyle.colors(light, colors.accent.toArgb(), colors.onAccent.toArgb())
        val buttonColor = Color(buttonArgb)
        val iconColor = Color(iconArgb)
        Box(
            Modifier
                .padding(horizontal = 12.dp)
                .size(72.dp)
                .clip(CircleShape)
                .background(buttonColor)
                .clickable { PlayerRuntime.toggle() },
            contentAlignment = Alignment.Center,
        ) {
            if (face.showPause) {
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_pause), contentDescription = "Пауза", tint = iconColor, modifier = Modifier.size(32.dp))
            } else {
                Icon(Icons.Filled.PlayArrow, contentDescription = "Слушать", tint = iconColor, modifier = Modifier.size(36.dp))
            }
        }
        androidx.compose.material3.IconButton(onClick = { PlayerRuntime.player.value?.seekToNextMediaItem() }) {
            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_next), contentDescription = "Следующее", tint = ink)
        }
    }
}

@Composable
private fun OptionRow(face: PlayerFace) {
    val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LibraryControls(light = false)
        ScrollChips {
            speeds.forEach { speed ->
                val label = if (speed == 1f) "1×" else "${speed}×".replace(".0×", "×")
                Chip(label, abs(face.speed - speed) < 0.01f) { PlayerRuntime.setSpeed(speed) }
            }
        }
        ScrollChips {
            Chip("Повтор выкл", face.repeatMode == Player.REPEAT_MODE_OFF) { PlayerRuntime.setRepeat(Player.REPEAT_MODE_OFF) }
            Chip("Вся очередь", face.repeatMode == Player.REPEAT_MODE_ALL) { PlayerRuntime.setRepeat(Player.REPEAT_MODE_ALL) }
            Chip("Один трек", face.repeatMode == Player.REPEAT_MODE_ONE) { PlayerRuntime.setRepeat(Player.REPEAT_MODE_ONE) }
            Chip(if (face.shuffle) "Перемешано" else "По порядку", face.shuffle) {
                PlayerRuntime.toggleShuffle()
            }
        }
        ScrollChips {
            Chip("Без сна", face.sleepMinutes == 0) { PlayerRuntime.armSleep(0) }
            listOf(15, 30, 45, 60).forEach { minutes ->
                Chip("$minutes мин", face.sleepMinutes == minutes) { PlayerRuntime.armSleep(minutes) }
            }
        }
        if (face.equalizer) {
            ScrollChips {
                PlayerRuntime.presets.forEach { item ->
                    Chip(item.title, face.presetId == item.id) { PlayerRuntime.applyPreset(item) }
                }
            }
        }
    }
}

@Composable
private fun Queue(face: PlayerFace) {
    val colors = LocalTropaColors.current
    if (face.queue.size <= 1) return
    Text("Очередь", color = colors.secondary, modifier = Modifier.padding(top = 22.dp, bottom = 8.dp))
    face.queue.forEachIndexed { index, title ->
        val current = index == face.trackIndex
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (current) colors.elevated else Color.Transparent)
                .clickable {
                    PlayerRuntime.player.value?.let { player ->
                        player.seekTo(index, 0L)
                        player.play()
                        PlayerRuntime.publish()
                    }
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                color = if (current) colors.text else colors.secondary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            androidx.compose.material3.TextButton(onClick = {
                PlayerRuntime.player.value?.removeMediaItem(index)
                PlayerRuntime.publish()
            }) {
                Text("Убрать", color = colors.muted)
            }
        }
    }
}

@Composable
internal fun ScrollChips(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = { content() },
    )
}

@Composable
internal fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalTropaColors.current
    Text(
        label,
        color = if (selected) colors.onAccent else colors.secondary,
        fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Normal,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) colors.accent else colors.elevated)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        fontSize = 13.sp,
    )
}

/**
 * Cover art from file tags can be several thousand pixels wide. Decoding it at full
 * size on every track change exhausted memory on long playlists, so it is
 * downsampled to about 1024 px. A broken picture gives no artwork instead of a crash.
 */
private fun decodeArtwork(bytes: ByteArray?): androidx.compose.ui.graphics.ImageBitmap? {
    if (bytes == null || bytes.isEmpty()) return null
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val options = BitmapFactory.Options().apply {
            inSampleSize = PlaybackPolicy.sampleSize(bounds.outWidth, bounds.outHeight)
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
    } catch (_: OutOfMemoryError) {
        null
    } catch (_: RuntimeException) {
        null
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoStage(player: Player, zoom: Boolean, interactive: Boolean = true, onToggleControls: () -> Unit) {
    val context = LocalContext.current
    val activity = context as Activity
    val audio = remember { context.getSystemService(android.content.Context.AUDIO_SERVICE) as AudioManager }
    val scope = rememberCoroutineScope()
    val tap = remember { TapMemory() }
    var hint by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) {
        onDispose { PipState.sourceRect.value = null }
    }
    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                val b = coords.boundsInWindow()
                val rect = android.graphics.Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
                if (PipState.sourceRect.value != rect) PipState.sourceRect.value = rect
            },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { inflaterContext ->
                val view = LayoutInflater.from(inflaterContext).inflate(R.layout.view_player, FrameLayout(inflaterContext), false) as PlayerView
                view.layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
                view
            },
            update = { view ->
                if (view.player !== player) view.player = player
                view.resizeMode = if (zoom && interactive) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            },
            // Without this the PlayerView stayed registered on the long-lived player
            // after the screen was left or the activity was recreated: the player kept
            // a dead surface and leaked the whole Activity on every visit.
            onRelease = { view -> view.player = null },
        )
        if (!interactive) return@Box
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(player) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startX = down.position.x
                        val startPos = player.currentPosition
                        val duration = player.duration.coerceAtLeast(0L)
                        var totalX = 0f
                        var totalY = 0f
                        var mode = 0
                        var volumeCarry = 0f
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                val moved = abs(totalX) > 12f || abs(totalY) > 12f
                                if (!moved) {
                                    val now = android.os.SystemClock.uptimeMillis()
                                    if (now - tap.time < 280 && abs(startX - tap.x) < 80f) {
                                        tap.time = 0L
                                        val delta = if (startX < size.width / 2f) -10_000L else 10_000L
                                        player.seekTo((player.currentPosition + delta).coerceAtLeast(0L))
                                        hint = if (delta < 0) "−10 с" else "+10 с"
                                    } else {
                                        tap.time = now
                                        tap.x = startX
                                        val stamp = now
                                        scope.launch {
                                            delay(280)
                                            if (tap.time == stamp) onToggleControls()
                                        }
                                    }
                                } else if (mode == 1 && duration > 0L) {
                                    val delta = (totalX / size.width * duration).toLong()
                                    player.seekTo((startPos + delta).coerceIn(0L, duration))
                                }
                                break
                            }
                            val delta = change.positionChange()
                            totalX += delta.x
                            totalY += delta.y
                            if (mode == 0 && (abs(totalX) > 16f || abs(totalY) > 16f)) {
                                mode = if (abs(totalX) > abs(totalY)) 1 else if (startX < size.width / 2f) 2 else 3
                            }
                            if (mode == 1 && duration > 0L) {
                                val jump = (totalX / size.width * duration).toLong()
                                hint = formatTime((startPos + jump).coerceIn(0L, duration))
                            } else if (mode == 2) {
                                val attrs = activity.window.attributes
                                val current = if (attrs.screenBrightness < 0f) 0.5f else attrs.screenBrightness
                                val next = (current - delta.y / size.height).coerceIn(0.01f, 1f)
                                attrs.screenBrightness = next
                                activity.window.attributes = attrs
                                hint = "Яркость ${(next * 100).toInt()}%"
                            } else if (mode == 3) {
                                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                volumeCarry += -delta.y / size.height * max
                                val steps = volumeCarry.toInt()
                                if (steps != 0) {
                                    volumeCarry -= steps
                                    val next = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) + steps).coerceIn(0, max)
                                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                                    hint = "Громкость ${next * 100 / max}%"
                                }
                            }
                            change.consume()
                        }
                    }
                },
        )
        if (hint != null) {
            Text(
                hint!!,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xCC000000))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
            LaunchedEffect(hint) {
                delay(700)
                hint = null
            }
        }
    }
}

private class TapMemory {
    var time = 0L
    var x = 0f
}
