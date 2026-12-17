package com.example.treemp3

import android.Manifest
import android.content.ComponentName
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val DarkPalette = darkColorScheme(
    primary = Color(0xFF7C9CFF),
    secondary = Color(0xFF4FD1C5),
    background = Color(0xFF0E1015),
    surface = Color(0xFF161A22),
    surfaceVariant = Color(0xFF202633),
    onBackground = Color(0xFFECEFF4),
    onSurface = Color(0xFFECEFF4)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = DarkPalette) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    PlayerApp()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dao = remember { AppDatabase.get(context).groupDao() }

    var hasAudioPermission by remember { mutableStateOf(false) }
    var allTracks by remember { mutableStateOf<List<AudioTrack>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var showAllTracksTab by remember { mutableStateOf(false) }

    // Стек открытых групп: пустой = корень
    var groupStack by remember { mutableStateOf<List<TrackGroup>>(emptyList()) }
    val currentGroup = groupStack.lastOrNull()

    val subGroups by dao.observeChildren(currentGroup?.id).collectAsState(initial = emptyList())
    val currentGroupTrackIds by remember(currentGroup?.id) {
        if (currentGroup == null) kotlinx.coroutines.flow.flowOf(emptyList())
        else dao.observeTrackIds(currentGroup.id)
    }.collectAsState(initial = emptyList())

    var showNewGroupDialog by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf("") }
    var showAddTrackDialog by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val audioKey = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        hasAudioPermission = grants[audioKey] == true
        if (hasAudioPermission) {
            allTracks = scanLocalMp3(context)
        }
    }

    LaunchedEffect(Unit) {
        val perms = buildList {
            if (Build.VERSION.SDK_INT >= 33) {
                add(Manifest.permission.READ_MEDIA_AUDIO)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    var controller by remember { mutableStateOf<MediaController?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var currentTitle by remember { mutableStateOf("Ничего не играет") }
    var currentArtist by remember { mutableStateOf("") }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var shuffleEnabled by remember { mutableStateOf(false) }
    var repeatMode by remember { mutableIntStateOf(Player.REPEAT_MODE_OFF) }
    var speed by remember { mutableFloatStateOf(1.0f) }

    DisposableEffect(context) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            val ctrl = future.get()
            controller = ctrl
            ctrl.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) {
                    isPlaying = playing
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    currentTitle = mediaItem?.mediaMetadata?.title?.toString() ?: "Без названия"
                    currentArtist = mediaItem?.mediaMetadata?.artist?.toString().orEmpty()
                    durationMs = ctrl.duration.coerceAtLeast(0L)
                }

                override fun onShuffleModeEnabledChanged(enabled: Boolean) {
                    shuffleEnabled = enabled
                }

                override fun onRepeatModeChanged(mode: Int) {
                    repeatMode = mode
                }
            })
        }, MoreExecutors.directExecutor())
        onDispose {
            MediaController.releaseFuture(future)
        }
    }

    LaunchedEffect(controller, isPlaying) {
        while (true) {
            controller?.let {
                positionMs = it.currentPosition.coerceAtLeast(0L)
                durationMs = it.duration.coerceAtLeast(0L)
            }
            delay(500)
        }
    }

    fun playQueue(queue: List<AudioTrack>, startIndex: Int) {
        val ctrl = controller ?: return
        if (queue.isEmpty()) return
        val items = queue.map { track ->
            MediaItem.Builder()
                .setMediaId(track.id.toString())
                .setUri(track.uri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(track.title)
                        .setArtist(track.artist)
                        .build()
                )
                .build()
        }
        ctrl.setMediaItems(items, startIndex, 0L)
        ctrl.prepare()
        ctrl.play()
    }

    val displayedTracks = remember(showAllTracksTab, allTracks, currentGroupTrackIds, searchQuery) {
        val base = if (showAllTracksTab) {
            allTracks
        } else {
            val idSet = currentGroupTrackIds.toSet()
            allTracks.filter { it.id in idSet }
        }
        if (searchQuery.isBlank()) base
        else base.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
                it.artist.contains(searchQuery, ignoreCase = true)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = when {
                            showAllTracksTab -> "Все MP3"
                            currentGroup != null -> currentGroup.name
                            else -> "Группы"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    if (!showAllTracksTab && groupStack.isNotEmpty()) {
                        IconButton(onClick = { groupStack = groupStack.dropLast(1) }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                        }
                    }
                },
                actions = {
                    if (!showAllTracksTab && currentGroup != null) {
                        IconButton(onClick = { showAddTrackDialog = true }) {
                            Icon(Icons.Default.LibraryAdd, contentDescription = "Добавить трек")
                        }
                    }
                    IconButton(onClick = { if (hasAudioPermission) allTracks = scanLocalMp3(context) }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Обновить")
                    }
                }
            )
        },
        floatingActionButton = {
            if (!showAllTracksTab) {
                FloatingActionButton(onClick = { showNewGroupDialog = true }) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = "Новая группа")
                }
            }
        },
        bottomBar = {
            Column {
                PlayerBar(
                    title = currentTitle,
                    artist = currentArtist,
                    isPlaying = isPlaying,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    shuffleEnabled = shuffleEnabled,
                    repeatMode = repeatMode,
                    speed = speed,
                    onSeek = { controller?.seekTo(it) },
                    onTogglePlay = {
                        controller?.let { if (it.isPlaying) it.pause() else it.play() }
                    },
                    onPrev = { controller?.seekToPrevious() },
                    onNext = { controller?.seekToNext() },
                    onToggleShuffle = {
                        controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
                    },
                                        onCycleRepeat = {
                        controller?.let {
                            it.repeatMode = when (it.repeatMode) {
                                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                                else -> Player.REPEAT_MODE_OFF
                            }
                        }
                    },
                    onCycleSpeed = {
                        val next = when (speed) {
                            1.0f -> 1.25f
                            1.25f -> 1.5f
                            1.5f -> 2.0f
                            else -> 1.0f
                        }
                        speed = next
                        controller?.setPlaybackSpeed(next)
                    }
                )
                NavigationBar {

