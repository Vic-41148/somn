package dev.vic41148.somn.feature.analytics.ui

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import dev.vic41148.somn.core.ui.theme.SomnMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.core.domain.model.AudioEvent
import dev.vic41148.somn.core.domain.model.AudioEventType
import dev.vic41148.somn.core.ui.components.SleepCard
import dev.vic41148.somn.core.ui.components.localizedLabel
import dev.vic41148.somn.feature.analytics.R
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "AudioRecordingsCard"
private const val RECORDINGS_PAGE_SIZE = 50

/**
 * F-13: rows past the first page are reachable without a scroll trap. The list
 * lives in the parent screen's single vertical scroll (no nested same-axis
 * scrollable, so gestures always reach the parent), and selecting/playing a
 * clip beyond the composed page expands the page to include it.
 */
internal fun recordingsVisibleCountForSelection(
    currentCount: Int,
    events: List<AudioEvent>,
    selectedEventId: Long?
): Int {
    if (selectedEventId == null) return currentCount
    val index = events.indexOfFirst { it.id == selectedEventId }
    if (index < 0 || index < currentCount) return currentCount
    return (index + 1).coerceAtMost(events.size)
}

private val SPEEDS = listOf(1f, 1.25f, 1.5f, 2f)

/** What completion should do next: stop (default, F-10) or advance the queue. */
internal enum class ClipCompletionAction { STOP, ADVANCE }

internal fun clipCompletionAction(autoAdvance: Boolean, hasNext: Boolean): ClipCompletionAction =
    if (autoAdvance && hasNext) ClipCompletionAction.ADVANCE else ClipCompletionAction.STOP

/** Returns true when a downward drag on the docked now-playing deck should close it. */
internal fun shouldDismissNowPlayingDrag(
    offsetPx: Float,
    velocityPxPerSec: Float,
    thresholdPx: Float,
    velocityThresholdPxPerSec: Float = 800f
): Boolean = offsetPx >= thresholdPx || (offsetPx > 0f && velocityPxPerSec >= velocityThresholdPxPerSec)

/** Playback state for one clip at a time. Only one clip ever plays. */
sealed interface ClipPlayback {
    data object Idle : ClipPlayback
    data class Loading(val eventId: Long) : ClipPlayback
    data class Active(
        val eventId: Long,
        val paused: Boolean,
        val positionMs: Int,
        val durationMs: Int,
        val speed: Float = 1f
    ) : ClipPlayback
    data class Failed(val eventId: Long, val message: String) : ClipPlayback
}

/**
 * Single MediaPlayer for sleep-clip playback, routed as speech audio with visible
 * loading/playing/error state. [resolveFile] decrypts sealed clips to a temp copy.
 * Owns the queue so tracks advance, skip, and scrub like a music player.
 */
class AudioClipPlayer(
    private val scope: CoroutineScope,
    private val audioManager: AudioManager? = null,
    private val resolveFile: suspend (String) -> File
) {
    var state by mutableStateOf<ClipPlayback>(ClipPlayback.Idle)
        private set

    /** The playlist the current clip belongs to, rows keep it pointed at the list. */
    var queue: List<AudioEvent> = emptyList()

    /**
     * F-10: completion stops at the tapped clip by default. Auto-advance raced
     * the Pause tap on 1s clips (title changed under the user's finger); the
     * Next/Prev controls remain the explicit way to move through the queue.
     */
    var autoAdvanceOnCompletion: Boolean = false

    var speed: Float = 1f
        private set

    /** Currently active/loading/failed event ID, or null when idle. */
    val activeEventId: Long?
        get() = when (val s = state) {
            is ClipPlayback.Active -> s.eventId
            is ClipPlayback.Loading -> s.eventId
            is ClipPlayback.Failed -> s.eventId
            ClipPlayback.Idle -> null
        }

    val currentIndex: Int
        get() {
            val id = activeEventId ?: return -1
            return queue.indexOfFirst { it.id == id }
        }

    private val playbackAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> pause()
        }
    }

    private val audioFocusRequest: AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(playbackAudioAttributes)
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()

    private val mediaPlayer = MediaPlayer().apply {
        setAudioAttributes(playbackAudioAttributes)
    }
    private var tempFile: File? = null
    private var loadJob: Job? = null
    @Volatile
    private var hasAudioFocus = false
    @Volatile
    private var released = false
    @Volatile
    private var seeking = false
    internal val isSeekingForTest: Boolean
        get() = seeking
    /**
     * Monotonic token identifying the current load. The load coroutine finishes
     * as soon as `prepareAsync()` returns, so its `isActive` is already false when
     * the prepared callback later fires — callback guards must key off this token
     * (and the Loading state), never the load job's active flag.
     */
    @Volatile
    private var playbackGeneration = 0

    fun play(event: AudioEvent) {
        if (released) return
        if ((state as? ClipPlayback.Loading)?.eventId == event.id) return
        val generation = ++playbackGeneration
        seeking = false
        loadJob?.cancel()
        loadJob = scope.launch {
            stopInternal()
            state = ClipPlayback.Loading(event.id)
            var resolvedTemp: File? = null
            try {
                val file = withContext(Dispatchers.IO) {
                    val resolved = resolveFile(event.clipPath ?: "")
                    if (!isActive || released) {
                        if (resolved.name.startsWith("play_")) resolved.delete()
                    } else if (resolved.name.startsWith("play_")) {
                        resolvedTemp = resolved
                    }
                    resolved
                }
                if (!isActive || released) {
                    resolvedTemp?.delete()
                    return@launch
                }
                if (!file.exists()) {
                    resolvedTemp?.delete()
                    state = ClipPlayback.Failed(event.id, "Recording file is missing.")
                    return@launch
                }
                tempFile = resolvedTemp
                mediaPlayer.reset()
                mediaPlayer.setOnSeekCompleteListener {
                    if (!released && generation == playbackGeneration) {
                        seeking = false
                    }
                }
                mediaPlayer.setOnCompletionListener {
                    // Stale callback from a superseded/stopped load: never advance
                    // the queue or touch state for a clip that is no longer current.
                    if (released || generation != playbackGeneration) return@setOnCompletionListener
                    val current = state
                    if (current !is ClipPlayback.Active || current.eventId != event.id) {
                        return@setOnCompletionListener
                    }
                    seeking = false
                    val next = queue.getOrNull(currentIndex + 1)
                    if (clipCompletionAction(autoAdvanceOnCompletion, next != null) == ClipCompletionAction.ADVANCE && next != null) {
                        clearTemp()
                        play(next)
                    } else {
                        // Keep the docked player visible and ready to replay instead of
                        // collapsing to Idle (which snapped the page layout upward on 1s clips).
                        abandonAudioFocus()
                        state = current.copy(paused = true, positionMs = 0)
                    }
                }
                mediaPlayer.setOnErrorListener { _, what, extra ->
                    if (!released && generation == playbackGeneration) {
                        val current = state
                        val isCurrent = (current is ClipPlayback.Loading && current.eventId == event.id) ||
                            (current is ClipPlayback.Active && current.eventId == event.id)
                        if (isCurrent) {
                            Log.e(TAG, "Clip playback failed: what=$what extra=$extra")
                            abandonAudioFocus()
                            clearTemp()
                            state = ClipPlayback.Failed(event.id, "Could not play this recording.")
                        }
                    }
                    true
                }
                mediaPlayer.setDataSource(file.path)
                mediaPlayer.setOnPreparedListener {
                    // The load coroutine has already completed by the time this fires
                    // (prepareAsync returned immediately), so `isActive` here is always
                    // false. Guard on release + generation + still-Loading instead.
                    if (released || generation != playbackGeneration) return@setOnPreparedListener
                    if ((state as? ClipPlayback.Loading)?.eventId != event.id) {
                        return@setOnPreparedListener
                    }
                    seeking = false
                    requestAudioFocus()
                    applySpeed()
                    it.start()
                    state = ClipPlayback.Active(
                        eventId = event.id,
                        paused = false,
                        positionMs = 0,
                        durationMs = it.duration.coerceAtLeast(0),
                        speed = speed
                    )
                }
                mediaPlayer.prepareAsync()
            } catch (e: CancellationException) {
                clearTemp()
                resolvedTemp?.delete()
                throw e
            } catch (e: Exception) {
                clearTemp()
                resolvedTemp?.delete()
                // No throwable and no path: setDataSource embeds the clip path in the
                // exception, and Log.e survives release stripping.
                Log.e(TAG, "Failed to play clip (${e.javaClass.simpleName})")
                // A superseded load failing late must not clobber the newer clip's state.
                if (!released && generation == playbackGeneration) {
                    state = ClipPlayback.Failed(event.id, "Could not play this recording.")
                }
            }
        }
    }

    fun toggle(event: AudioEvent) {
        when (val current = state) {
            is ClipPlayback.Active if current.eventId == event.id -> {
                if (current.paused) {
                    if (current.positionMs == 0) {
                        runCatching { mediaPlayer.seekTo(0) }
                    }
                    requestAudioFocus()
                    applySpeed()
                    mediaPlayer.start()
                    state = current.copy(paused = false)
                } else {
                    pause()
                }
            }
            else -> play(event)
        }
    }

    /** Pauses active playback safely (safe no-op when idle, loading, or already paused). */
    fun pause() {
        val current = state as? ClipPlayback.Active ?: return
        if (current.paused) return
        runCatching { mediaPlayer.pause() }
        val pos = runCatching { mediaPlayer.currentPosition }
            .getOrDefault(current.positionMs)
            .coerceIn(0, current.durationMs)
        abandonAudioFocus()
        state = current.copy(paused = true, positionMs = pos)
    }

    fun stop() {
        playbackGeneration++
        seeking = false
        loadJob?.cancel()
        loadJob = null
        stopInternal()
        state = ClipPlayback.Idle
    }

    /** Next clip, if there is one. */
    fun next() {
        val i = currentIndex
        if (i >= 0 && i < queue.lastIndex) play(queue[i + 1])
    }

    /**
     * Restarts the clip past 3s in (music-player behavior), otherwise the
     * previous clip.
     */
    fun previous() {
        val current = state as? ClipPlayback.Active
        if (current != null && current.positionMs > 3000) {
            seekTo(0)
            return
        }
        val i = currentIndex
        if (i > 0) play(queue[i - 1])
    }

    fun seekTo(ms: Int) {
        val current = state
        if (current is ClipPlayback.Active) {
            val clamped = ms.coerceIn(0, current.durationMs)
            seeking = true
            runCatching { mediaPlayer.seekTo(clamped) }
                .onFailure { seeking = false }
            state = current.copy(positionMs = clamped)
        }
    }

    fun cycleSpeed() {
        speed = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size]
        val current = state as? ClipPlayback.Active
        // On Android MediaPlayer, setting playbackParams speed while paused implicitly
        // starts playback; defer applySpeed() until resume in toggle()/onPrepared().
        if (current != null && !current.paused) {
            applySpeed()
        }
        current?.let { state = it.copy(speed = speed) }
    }

    /** Polls progress while playing. Called from a LaunchedEffect loop. */
    fun refresh() {
        val current = state
        if (current is ClipPlayback.Active && !current.paused && !seeking) {
            state = try {
                current.copy(positionMs = mediaPlayer.currentPosition.coerceIn(0, current.durationMs))
            } catch (_: IllegalStateException) {
                ClipPlayback.Idle
            }
        }
    }

    fun release() {
        playbackGeneration++
        seeking = false
        released = true
        loadJob?.cancel()
        loadJob = null
        abandonAudioFocus()
        runCatching { mediaPlayer.release() }
        clearTemp()
    }

    private fun requestAudioFocus() {
        val manager = audioManager ?: return
        runCatching {
            val result = manager.requestAudioFocus(audioFocusRequest)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                hasAudioFocus = true
            }
        }
    }

    private fun abandonAudioFocus() {
        if (!hasAudioFocus) return
        hasAudioFocus = false
        runCatching { audioManager?.abandonAudioFocusRequest(audioFocusRequest) }
    }

    private fun applySpeed() {
        runCatching {
            mediaPlayer.playbackParams = mediaPlayer.playbackParams.setSpeed(speed)
        }
    }

    private fun stopInternal() {
        seeking = false
        abandonAudioFocus()
        runCatching {
            if (mediaPlayer.isPlaying) mediaPlayer.stop()
        }
        clearTemp()
    }

    private fun clearTemp() {
        tempFile?.takeIf { it.name.startsWith("play_") }?.delete()
        tempFile = null
    }
}

@Composable
fun rememberAudioClipPlayer(resolveFile: suspend (String) -> File): AudioClipPlayer {
    val context = LocalContext.current
    val audioManager = remember(context) { context.getSystemService(AudioManager::class.java) }
    val scope = rememberCoroutineScope()
    val player = remember(audioManager) { AudioClipPlayer(scope, audioManager, resolveFile) }
    DisposableEffect(player) { onDispose { player.release() } }
    return player
}

private fun formatMs(ms: Int): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    return "${totalSec / 60}:${"%02d".format(totalSec % 60)}"
}

private fun speedLabel(speed: Float): String =
    (if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()) + "x"

private fun typeIcon(type: AudioEventType) = when (type) {
    AudioEventType.TALK -> Icons.Default.RecordVoiceOver
    AudioEventType.SNORE -> Icons.Default.Bedtime
    AudioEventType.COUGH, AudioEventType.SNEEZE, AudioEventType.BREATHING -> Icons.Default.Air
    AudioEventType.MOVEMENT, AudioEventType.AMBIENT, AudioEventType.DEVICE_NOISE, AudioEventType.ANOMALY ->
        Icons.Default.Warning
}

/**
 * Now-playing deck for the current clip: artwork medallion, track position,
 * scrubbable progress, transport controls, speed, and close.
 */
@Composable
private fun NowPlayingCard(
    player: AudioClipPlayer,
    event: AudioEvent,
    formatTime: (Long) -> String,
    modifier: Modifier = Modifier
) {
    val playback = player.state
    val index = player.currentIndex
    SleepCard(title = stringResource(R.string.now_playing), modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))
            ) {
                Icon(
                    imageVector = typeIcon(event.type),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${event.type.localizedLabel()} · ${formatTime(event.timestampMillis)}",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = if (index >= 0) stringResource(R.string.track_of, index + 1, player.queue.size) else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = { player.stop() }) {
                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.close_player))
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        when (playback) {
            is ClipPlayback.Loading -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.loading),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            is ClipPlayback.Failed -> {
                Text(
                    text = when (playback.message) {
                        "Recording file is missing." -> stringResource(R.string.recording_file_missing)
                        "Could not play this recording." -> stringResource(R.string.recording_play_failed)
                        else -> playback.message
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.height(4.dp))
                TextButton(onClick = { player.play(event) }) { Text(stringResource(R.string.retry)) }
            }
            is ClipPlayback.Active -> {
                var scrubbing by remember(event.id) { mutableStateOf(false) }
                var scrubValue by remember(event.id) {
                    mutableFloatStateOf(playback.positionMs.toFloat())
                }
                val maxRange = playback.durationMs.coerceAtLeast(1).toFloat()
                Slider(
                    value = (if (scrubbing) scrubValue else playback.positionMs.toFloat()).coerceIn(0f, maxRange),
                    onValueChange = {
                        scrubbing = true
                        scrubValue = it
                    },
                    onValueChangeFinished = {
                        player.seekTo(scrubValue.toInt())
                        scrubbing = false
                    },
                    valueRange = 0f..maxRange,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = formatMs(if (scrubbing) scrubValue.toInt() else playback.positionMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = formatMs(playback.durationMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { player.previous() },
                        enabled = index > 0 || playback.positionMs > 3000
                    ) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = stringResource(R.string.previous_clip))
                    }
                    FilledTonalIconButton(
                        onClick = { player.toggle(event) },
                        modifier = Modifier.size(56.dp)
                    ) {
                        Icon(
                            if (playback.paused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = stringResource(if (playback.paused) R.string.play else R.string.pause),
                            modifier = Modifier.size(30.dp)
                        )
                    }
                    IconButton(
                        onClick = { player.next() },
                        enabled = index in 0 until player.queue.lastIndex
                    ) {
                        Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.next_clip))
                    }
                    TextButton(onClick = { player.cycleSpeed() }) {
                        Text(speedLabel(playback.speed), style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
            ClipPlayback.Idle -> Unit
        }
    }
}

/**
 * Bottom-docked now-playing deck for [SessionDetailScreen]'s Scaffold `bottomBar`.
 * Keeping the deck outside the scrolling column avoids layout/scroll snapping when
 * short clips start, load, or finish, while polling at 50 ms (~20 fps) for smooth
 * slider motion even on 1-3 s clips.
 */
@Composable
fun AudioNowPlayingDeck(
    events: List<AudioEvent>,
    player: AudioClipPlayer,
    formatTime: (Long) -> String,
    modifier: Modifier = Modifier
) {
    player.queue = events
    val playback = player.state
    if (playback is ClipPlayback.Active && !playback.paused) {
        LaunchedEffect(playback.eventId, playback.paused) {
            while (true) {
                delay(50)
                player.refresh()
            }
        }
    }
    val nowPlayingId = when (playback) {
        is ClipPlayback.Active -> playback.eventId
        is ClipPlayback.Loading -> playback.eventId
        is ClipPlayback.Failed -> playback.eventId
        ClipPlayback.Idle -> null
    }
    val activeEvent = events.find { it.id == nowPlayingId }
    var lastEvent by remember { mutableStateOf<AudioEvent?>(null) }
    if (activeEvent != null) {
        lastEvent = activeEvent
    }
    AnimatedVisibility(
        visible = activeEvent != null,
        enter = slideInVertically { it } + fadeIn(animationSpec = tween(durationMillis = 150)),
        exit = slideOutVertically { it } + fadeOut(animationSpec = tween(durationMillis = 150)),
        modifier = modifier
    ) {
        lastEvent?.let { event ->
            var dragOffsetY by remember { mutableFloatStateOf(0f) }
            var isDragging by remember { mutableStateOf(false) }
            val animatedOffsetY by animateFloatAsState(
                targetValue = dragOffsetY,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "nowPlayingDragY"
            )
            val dismissThresholdPx = with(LocalDensity.current) { 72.dp.toPx() }
            LaunchedEffect(activeEvent?.id) {
                dragOffsetY = 0f
                isDragging = false
            }
            val visualOffsetY = if (isDragging) dragOffsetY else animatedOffsetY
            Surface(
                tonalElevation = 3.dp,
                shadowElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { translationY = visualOffsetY }
                    .pointerInput(player, dismissThresholdPx) {
                        val tracker = VelocityTracker()
                        detectVerticalDragGestures(
                            onDragStart = {
                                isDragging = true
                                tracker.resetTracking()
                            },
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                tracker.addPosition(change.uptimeMillis, change.position)
                                dragOffsetY = (dragOffsetY + dragAmount).coerceAtLeast(0f)
                            },
                            onDragEnd = {
                                val vy = tracker.calculateVelocity().y
                                isDragging = false
                                if (shouldDismissNowPlayingDrag(dragOffsetY, vy, dismissThresholdPx)) {
                                    dragOffsetY = 0f
                                    player.stop()
                                } else {
                                    dragOffsetY = 0f
                                }
                            },
                            onDragCancel = {
                                isDragging = false
                                dragOffsetY = 0f
                            }
                        )
                    }
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .size(width = 36.dp, height = 4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f))
                    )
                    NowPlayingCard(
                        player = player,
                        event = event,
                        formatTime = formatTime,
                        modifier = Modifier
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }
}

/**
 * Recordings section: collapsible clip list. Playback controls live in
 * [AudioNowPlayingDeck] so toggling play/stop never shifts the scroll position.
 */
@Composable
fun AudioRecordingsCard(
    events: List<AudioEvent>,
    player: AudioClipPlayer,
    formatTime: (Long) -> String,
    modifier: Modifier = Modifier,
    selectedEventId: Long? = null,
    onShareClick: (AudioEvent) -> Unit = {},
    onExportAllClick: (() -> Unit)? = null
) {
    if (events.isEmpty()) return
    player.queue = events
    val playback = player.state
    var listExpanded by remember { mutableStateOf(false) }
    // Rows are composed eagerly in a Column (the parent screen scrolls, so no LazyColumn
    // here): a loud night can carry thousands of clips, and composing all of them at once
    // froze the screen. Page through them instead; the count never resets mid-session
    // because events identity is stable for a loaded session.
    var visibleCount by remember(events) { mutableIntStateOf(RECORDINGS_PAGE_SIZE) }
    LaunchedEffect(selectedEventId, events) {
        visibleCount = recordingsVisibleCountForSelection(visibleCount, events, selectedEventId)
    }

    val nowPlayingId = when (playback) {
        is ClipPlayback.Active -> playback.eventId
        is ClipPlayback.Loading -> playback.eventId
        is ClipPlayback.Failed -> playback.eventId
        ClipPlayback.Idle -> null
    }

    SleepCard(
        title = stringResource(R.string.recordings_count, events.size),
        modifier = modifier,
        onHeaderClick = { listExpanded = !listExpanded },
        action = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onExportAllClick != null) {
                    IconButton(onClick = onExportAllClick) {
                        Icon(
                            Icons.Default.Download,
                            contentDescription = stringResource(R.string.export_all_clips)
                        )
                    }
                }
                IconButton(onClick = { listExpanded = !listExpanded }) {
                    Icon(
                        if (listExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = stringResource(if (listExpanded) R.string.collapse_recordings else R.string.expand_recordings)
                    )
                }
            }
        }
    ) {
        AnimatedVisibility(
            visible = listExpanded,
            enter = SomnMotion.expandTop(),
            exit = SomnMotion.collapseTop()
        ) {
            Column {
                val visibleEvents = events.take(visibleCount)
                visibleEvents.forEachIndexed { index, event ->
                    val activeId = (playback as? ClipPlayback.Active)?.eventId
                    val isCurrent = event.id == nowPlayingId
                    val localizedType = event.type.localizedLabel()
                    Column {
                        ListItem(
                            headlineContent = {
                                Text(
                                    text = "$localizedType · ${formatTime(event.timestampMillis)}",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            },
                            supportingContent = {
                                Text(
                                    text = "${event.durationSeconds}s · ${event.intensityDecibels} dB",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            leadingContent = {
                                Icon(
                                    imageVector = typeIcon(event.type),
                                    contentDescription = null,
                                    tint = if (isCurrent) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { onShareClick(event) }) {
                                        Icon(
                                            Icons.Default.Share,
                                            contentDescription = stringResource(R.string.export_clip, localizedType.lowercase())
                                        )
                                    }
                                    IconButton(onClick = { player.toggle(event) }) {
                                        Icon(
                                            if (activeId == event.id &&
                                                (playback as? ClipPlayback.Active)?.paused == false
                                            ) Icons.Default.Pause else Icons.Default.PlayArrow,
                                            contentDescription = stringResource(R.string.play_clip, localizedType.lowercase())
                                        )
                                    }
                                }
                            },
                            tonalElevation = if (event.id == selectedEventId || isCurrent) 2.dp else 0.dp
                        )
                    }
                    if (index < visibleEvents.lastIndex) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
                if (visibleCount < events.size) {
                    TextButton(
                        onClick = {
                            visibleCount = (visibleCount + RECORDINGS_PAGE_SIZE)
                                .coerceAtMost(events.size)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.show_more_clips, events.size - visibleCount))
                    }
                }
            }
        }
    }
}
