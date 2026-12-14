package com.example.youtubetomp3.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.youtubetomp3.data.DownloadItem
import com.example.youtubetomp3.data.LibrarySong
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import kotlinx.coroutines.delay
import androidx.compose.runtime.withFrameNanos
import coil.compose.AsyncImage
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.app.Activity
import androidx.compose.ui.res.painterResource
import com.example.youtubetomp3.R
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.key
import androidx.compose.ui.unit.IntOffset
import kotlin.random.Random
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.material.icons.rounded.MusicNote
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.sin

@Composable
fun MediaPlayerScreen(
    viewModel: MainViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val showExtraArtwork = false
    var showNowPlaying by rememberSaveable { mutableStateOf(false) }
    var showMiniDrawer by rememberSaveable { mutableStateOf(true) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var drawerDragY by remember { mutableFloatStateOf(0f) }
    var lastAutoShownPath by rememberSaveable { mutableStateOf<String?>(null) }
    var actionsOpenKey by remember { mutableIntStateOf(0) }

    var actionsSheetOpen by rememberSaveable { mutableStateOf(false) }
    var actionsSong by remember { mutableStateOf<LibrarySong?>(null) }
    var actionsDownload by remember { mutableStateOf<DownloadItem?>(null) }
    var moodDialogOpen by rememberSaveable { mutableStateOf(false) }
    var moodText by rememberSaveable { mutableStateOf("") }
    var queueSheetOpen by rememberSaveable { mutableStateOf(false) }
    var savePlaylistDialog by rememberSaveable { mutableStateOf(false) }
    var saveShuffleOrder by rememberSaveable { mutableStateOf(false) }
    var newPlaylistName by rememberSaveable { mutableStateOf("") }
    var openPlaylistName by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchExpanded by rememberSaveable { mutableStateOf(false) }
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val searchFocusRequester = remember { FocusRequester() }
    LaunchedEffect(searchExpanded) {
        if (searchExpanded) {
            withFrameNanos { }
            searchFocusRequester.requestFocus()
            keyboardController?.show()
        }
    }
    fun clearSongSearch() {
        query = ""
        searchExpanded = false
        keyboardController?.hide()
        focusManager.clearFocus()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    val actionsSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    @OptIn(ExperimentalMaterial3Api::class)
    val queueSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val deleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onDeletePermissionResult(result.resultCode == Activity.RESULT_OK)
    }

    if (savePlaylistDialog) {
        AlertDialog(
            onDismissRequest = { savePlaylistDialog = false },
            title = { Text(if (saveShuffleOrder) "Save shuffled order" else "Save playback order") },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it.take(48) },
                    singleLine = true,
                    label = { Text("Playlist name") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val saved = if (saveShuffleOrder) {
                        viewModel.saveShuffledPlaybackAsPlaylist(newPlaylistName)
                    } else {
                        viewModel.saveCurrentQueueAsPlaylist(newPlaylistName)
                    }
                    if (saved) {
                        newPlaylistName = ""
                        savePlaylistDialog = false
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { savePlaylistDialog = false }) { Text("Cancel") } }
        )
    }

    LaunchedEffect(Unit) {
        viewModel.deleteRequestEvents.collect { sender ->
            try {
                deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
            } catch (_: Exception) {
                viewModel.onDeletePermissionResult(false)
            }
        }
    }

    if (moodDialogOpen && actionsSong != null) {
        AlertDialog(
            onDismissRequest = { moodDialogOpen = false },
            title = { Text("Set Mood") },
            text = {
                Column {
                    OutlinedTextField(
                        value = moodText,
                        onValueChange = { moodText = it },
                        singleLine = true,
                        label = { Text("Mood (e.g. Party, Chill)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val v = moodText.trim().ifBlank { null }
                        val dl = actionsDownload
                        if (dl != null) {
                            viewModel.updateDownloadMoodTag(dl.id, v)
                        } else {
                            actionsSong?.let { s -> viewModel.setLibraryMoodTag(s.uri, v) }
                        }
                        moodDialogOpen = false
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        val dl = actionsDownload
                        if (dl != null) {
                            viewModel.updateDownloadMoodTag(dl.id, null)
                        } else {
                            actionsSong?.let { s -> viewModel.setLibraryMoodTag(s.uri, null) }
                        }
                        moodText = ""
                        moodDialogOpen = false
                    }
                ) { Text("Clear") }
            }
        )
    }

    LaunchedEffect(Unit) {
        viewModel.scanLibrary()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 16.dp)
        ) {
        // Search controls
        var selectedSection by rememberSaveable { mutableStateOf("Music") }
        BackHandler(enabled = selectedSection == "Playlists" && openPlaylistName != null) {
            openPlaylistName = null
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.requiredWidth(maxWidth + 8.dp).offset(x = (-4).dp)) {
                AnimatedVisibility(
                    visible = searchExpanded,
                    enter = expandVertically(expandFrom = Alignment.Top, animationSpec = tween(240)) + fadeIn(tween(180)),
                    exit = shrinkVertically(shrinkTowards = Alignment.Top, animationSpec = tween(220)) + fadeOut(tween(140))
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth().height(52.dp).padding(bottom = 4.dp)
                            .focusRequester(searchFocusRequester),
                        placeholder = { Text("Search music") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = if (query.isNotEmpty()) {
                            { IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, contentDescription = "Clear search") } }
                        } else null,
                        singleLine = true
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(
                onClick = {
                    searchExpanded = !searchExpanded
                    if (!searchExpanded) {
                        keyboardController?.hide()
                        focusManager.clearFocus()
                    }
                }
            ) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.MusicNote, contentDescription = null, modifier = Modifier.size(25.dp))
                    Icon(
                        Icons.Default.Search,
                        contentDescription = if (searchExpanded) "Close search" else "Search music",
                        modifier = Modifier.align(Alignment.BottomEnd).size(16.dp)
                            .background(MaterialTheme.colorScheme.surface, CircleShape)
                    )
                }
            }
            listOf("Music", "Other Audio", "Playlists").forEach { section ->
                FilterChip(
                    selected = selectedSection == section,
                    onClick = {
                        selectedSection = section
                        if (section != "Playlists") openPlaylistName = null
                    },
                    label = { Text(section) }
                )
            }
            AssistChip(
                onClick = { queueSheetOpen = true },
                label = { Text("Queue") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null) }
            )
        }

        when {
            uiState.libraryLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            uiState.libraryError != null -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Failed to load library: ${uiState.libraryError}")
                }
            }
            selectedSection == "Playlists" -> {
                val openedPlaylist = uiState.savedPlaylists.firstOrNull { it.name == openPlaylistName }
                if (openedPlaylist != null) {
                    val songsByUri = remember(uiState.librarySongs, uiState.otherAudioSongs, uiState.downloads) {
                        buildMap {
                            uiState.librarySongs.forEach { put(it.uri, it) }
                            uiState.otherAudioSongs.forEach { put(it.uri, it) }
                            uiState.downloads.forEach { download ->
                                put(download.filePath, LibrarySong(download.title, download.artist, download.duration?.toLongOrNull() ?: 0L, download.filePath))
                            }
                        }
                    }
                    SavedPlaylistDetailScreen(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        playlist = openedPlaylist,
                        songsByUri = songsByUri,
                        onBack = { openPlaylistName = null },
                        onPlay = { viewModel.playSavedPlaylist(openedPlaylist.copy(songs = it)) },
                        onOrderChanged = { viewModel.updateSavedPlaylistOrder(openedPlaylist.name, it) }
                    )
                } else if (uiState.savedPlaylists.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No saved playlists yet. Save the current playback order from Queue.")
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(uiState.savedPlaylists, key = { it.name }) { playlist ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 5.dp)
                                    .clickable { openPlaylistName = playlist.name },
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(playlist.name, style = MaterialTheme.typography.titleSmall)
                                        Text("Tap to open", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    TextButton(onClick = { viewModel.playSavedPlaylist(playlist) }) { Text("Play") }
                                    TextButton(onClick = { viewModel.deleteSavedPlaylist(playlist.name) }) { Text("Delete") }
                                }
                            }
                        }
                    }
                }
            }
            (if (selectedSection == "Other Audio") uiState.otherAudioSongs else uiState.librarySongs).isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(if (selectedSection == "Other Audio") "No audio is separated here" else "No music found on device")
                }
            }
            else -> {
                val scope = rememberCoroutineScope()
                val listState = rememberLazyListState()

                val sourceSongs = if (selectedSection == "Other Audio") uiState.otherAudioSongs else uiState.librarySongs
                val filteredSorted = remember(sourceSongs, query) {
                    val base = sourceSongs.filter { s ->
                        val q = query.trim()
                        if (q.isEmpty()) true else {
                            s.title.contains(q, ignoreCase = true) || (s.artist?.contains(q, ignoreCase = true) == true)
                        }
                    }
                    base.sortedBy { it.title.lowercase() }
                }
                val groups = remember(filteredSorted) {
                    filteredSorted.groupBy { item ->
                        item.title.firstOrNull()?.uppercaseChar() ?: '#'
                    }.toSortedMap(compareBy { it })
                }
                val sectionIndexMap = remember(groups) {
                    var idx = 0
                    buildMap<Char, Int> {
                        groups.forEach { (ch, list) ->
                            this[ch] = idx
                        idx += list.size + 1 // one row header plus its tracks
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        groups.forEach { (ch, list) ->
                            item(key = "section-$ch") {
                                Surface(
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = tween(180),
                                        placementSpec = spring(stiffness = Spring.StiffnessMediumLow),
                                        fadeOutSpec = tween(120)
                                    ),
                                    color = MaterialTheme.colorScheme.surface
                                ) {
                                    Text(
                                        text = ch.toString(),
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp)
                                    )
                                }
                            }
                            items(items = list, key = { it.uri }) { song ->
                                val isCurrent = uiState.currentlyPlayingPath == song.uri
                                val matchingDownload = remember(uiState.downloads, song.uri, song.title) {
                                    // Primary: exact path match
                                    uiState.downloads.find { it.filePath == song.uri }
                                        ?: run {
                                            // Fallback: match by filename (covers file:// vs content:// differences)
                                            val songName = try {
                                                android.net.Uri.parse(song.uri).lastPathSegment?.substringAfterLast('/')
                                            } catch (_: Exception) { null }
                                            uiState.downloads.find { dl ->
                                                val dlName = try {
                                                    android.net.Uri.parse(dl.filePath).lastPathSegment?.substringAfterLast('/')
                                                } catch (_: Exception) { null }
                                                !songName.isNullOrBlank() && !dlName.isNullOrBlank() && songName.equals(dlName, ignoreCase = true)
                                            }
                                        }
                                        ?: uiState.downloads.find { dl ->
                                            // Last resort: title+artist match
                                            dl.title.equals(song.title, ignoreCase = true) && (dl.artist ?: "").equals(song.artist ?: "", ignoreCase = true)
                                        }
                                }
                                LibrarySongRow(
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = tween(180),
                                        placementSpec = spring(
                                            dampingRatio = Spring.DampingRatioMediumBouncy,
                                            stiffness = Spring.StiffnessMediumLow
                                        ),
                                        fadeOutSpec = tween(120)
                                    ),
                                    song = song,
                                    download = matchingDownload,
                                    isPlaying = uiState.isPlaying && isCurrent,
                                    positionMs = if (isCurrent) uiState.playbackPositionMs else 0L,
                                    durationMs = if (isCurrent) uiState.playbackDurationMs else 0L,
                                    onOpenActions = {
                                        actionsSong = song
                                        actionsDownload = matchingDownload
                                        actionsOpenKey += 1
                                        actionsSheetOpen = true
                                    },
                                    onPlay = {
                                        clearSongSearch()
                                        viewModel.playAudio(song.uri)
                                    },
                                    onPause = { viewModel.pauseAudio() },
                                    onStop = { viewModel.stopAudio() }
                                )
                                Spacer(Modifier.height(6.dp))
                            }
                        }
                    }

                    // A–Z fast scroller for available groups
                    Column(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        groups.keys.forEach { ch ->
                            Text(
                                text = ch.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier
                                    .clickable {
                                        sectionIndexMap[ch]?.let { target ->
                                            scope.launch { listState.animateScrollToItem(target.coerceAtLeast(0)) }
                                        }
                                    }
                                    .padding(1.dp)
                            )
                        }
                    }
                }
            }
        }

        }

        // Close main Column so overlays render above it within the root Box.
        }

        // Auto-show Now Playing when a track starts
        LaunchedEffect(uiState.currentlyPlayingPath) {
            val path = uiState.currentlyPlayingPath
            if (path != null && path != lastAutoShownPath) {
                lastAutoShownPath = path
                showMiniDrawer = true
                showNowPlaying = true
            }
            if (path == null) {
                showNowPlaying = false
                showMiniDrawer = false
                lastAutoShownPath = null
            }
        }

        if (uiState.currentlyPlayingPath != null && showNowPlaying) {
            BackHandler(enabled = true) { showNowPlaying = false }

            val bgBmp = remember(uiState.artworkData, showExtraArtwork) {
                if (!showExtraArtwork) null else {
                uiState.artworkData?.let { data ->
                    try { BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap() } catch (_: Exception) { null }
                }
            }
            }

            val nowPlayingScrimColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)

            Box(modifier = Modifier.fillMaxSize()) {
                // Always paint a background/scrim so the underlying list never shows through.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface)
                )

                if (bgBmp != null) {
                    Image(
                        bgBmp,
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = 0.22f },
                        contentScale = ContentScale.Crop
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            drawRect(nowPlayingScrimColor)
                        }
                )

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                        .graphicsLayer { translationY = dragY }
                        .pointerInput(Unit) {
                            detectVerticalDragGestures(
                                onDragEnd = {
                                    // Stage 1: collapse Now Playing → bottom Media Player Drawer
                                    if (dragY > 200f) {
                                        showNowPlaying = false
                                        showMiniDrawer = true
                                    }
                                    dragY = 0f
                                },
                                onVerticalDrag = { _, dy ->
                                    dragY = (dragY + dy).coerceAtLeast(0f)
                                }
                            )
                        }
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Now Playing",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(start = 0.dp)
                        )
                    }
                    Spacer(Modifier.height(28.dp))
                    val libMatch = uiState.librarySongs.find { it.uri == uiState.currentlyPlayingPath }
                    val dlMatch = uiState.downloads.find { it.filePath == uiState.currentlyPlayingPath }

                    BeatReactiveOrb(
                        artworkData = uiState.artworkData,
                        fallbackArtworkUrl = dlMatch?.thumbnailUrl,
                        isPlaying = uiState.isPlaying,
                        audioSessionId = uiState.audioSessionId
                    )
                    Spacer(Modifier.height(8.dp))
                    Spacer(Modifier.weight(1f))
                    NowPlayingControls(
                        title = libMatch?.title ?: dlMatch?.title ?: "Playing",
                        artist = libMatch?.artist ?: dlMatch?.artist,
                        artworkData = if (showExtraArtwork) uiState.artworkData else null,
                        isPlaying = uiState.isPlaying,
                        positionMs = uiState.playbackPositionMs,
                        durationMs = uiState.playbackDurationMs,
                        shuffleEnabled = uiState.shuffleEnabled,
                        repeatOne = uiState.repeatOne,
                        allowShuffle = !uiState.isSavedPlaylistPlaying,
                        allowRepeatOne = !uiState.isSavedPlaylistPlaying,
                        onToggleShuffle = {
                            val newState = !uiState.shuffleEnabled
                            viewModel.toggleShuffle()
                            android.widget.Toast.makeText(
                                context,
                                if (newState) "Shuffle On" else "Shuffle Off",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        },
                        onPrev = { viewModel.playPrevious() },
                        onPlay = { uiState.currentlyPlayingPath?.let { viewModel.playAudio(it) } },
                        onPause = { viewModel.pauseAudio() },
                        onNext = { viewModel.playNext() },
                        onToggleRepeatOne = {
                            val newState = !uiState.repeatOne
                            viewModel.toggleRepeatOne()
                            android.widget.Toast.makeText(
                                context,
                                if (newState) "Repeat One On" else "Repeat One Off",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        },
                        onSeekPercent = { p -> viewModel.seekToPercent(p) }
                    )
                }
            }
        }

        // Mini player drawer when Now Playing is collapsed (Stage 1 result)
        if (uiState.currentlyPlayingPath != null && !showNowPlaying && showMiniDrawer) {
            val libMatch = uiState.librarySongs.find { it.uri == uiState.currentlyPlayingPath }
            val dlMatch = uiState.downloads.find { it.filePath == uiState.currentlyPlayingPath }
            val title = libMatch?.title ?: dlMatch?.title ?: "Playing"
            val artist = libMatch?.artist ?: dlMatch?.artist
            val progress = if (uiState.playbackDurationMs > 0L)
                (uiState.playbackPositionMs.toFloat() / uiState.playbackDurationMs.toFloat()).coerceIn(0f, 1f) else 0f
            Box(modifier = Modifier.fillMaxSize()) {
                Card(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(12.dp)
                        .graphicsLayer { translationY = drawerDragY }
                        .pointerInput(Unit) {
                            detectVerticalDragGestures(
                                onDragEnd = {
                                    // Stage 2: swipe down on drawer → fade out + stop + clear session
                                    if (drawerDragY > 120f) {
                                        showMiniDrawer = false
                                        viewModel.fadeOutAndStopPlayback()
                                    }
                                    drawerDragY = 0f
                                },
                                onVerticalDrag = { _, dy ->
                                    drawerDragY = (drawerDragY + dy).coerceAtLeast(0f)
                                }
                            )
                        }
                        .clickable { showNowPlaying = true },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Artwork thumb
                            val bmp = remember(uiState.artworkData) {
                                uiState.artworkData?.let { data ->
                                    try { BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap() } catch (_: Exception) { null }
                                }
                            }
                            if (bmp != null) {
                                Image(bmp, contentDescription = null, modifier = Modifier.size(48.dp))
                            } else {
                                Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                if (!artist.isNullOrBlank()) {
                                    Text(artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                }
                            }
                            IconButton(onClick = { if (uiState.isPlaying) viewModel.pauseAudio() else uiState.currentlyPlayingPath?.let { viewModel.playAudio(it) } }) {
                                if (uiState.isPlaying) Icon(Icons.Default.Pause, contentDescription = null) else Icon(Icons.Default.PlayArrow, contentDescription = null)
                            }
                            IconButton(onClick = { viewModel.playNext() }) { Icon(Icons.Default.SkipNext, contentDescription = null) }
                        }
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }

        if (actionsSheetOpen && actionsSong != null) {
            key(actionsOpenKey) {
            val song = actionsSong!!
            val isCurrent = uiState.currentlyPlayingPath == song.uri
            val isPlayingThis = uiState.isPlaying && isCurrent
            val dl = actionsDownload

            LaunchedEffect(actionsSheetOpen, song.uri, dl?.id) {
                if (actionsSheetOpen) {
                    moodText = if (dl != null) {
                        dl.moodTag ?: ""
                    } else {
                        viewModel.getLibraryMoodTag(song.uri) ?: ""
                    }
                }
            }

            var appearCount by remember { mutableIntStateOf(0) }
            LaunchedEffect(Unit) {
                appearCount = 0
                val total = 7
                for (i in 1..total) {
                    appearCount = i
                    delay(60)
                }
            }

            @OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
            ModalBottomSheet(
                onDismissRequest = {
                    actionsSheetOpen = false
                    actionsSong = null
                    actionsDownload = null
                },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(song.title, style = MaterialTheme.typography.titleMedium)
                    song.artist?.takeIf { it.isNotBlank() }?.let { artist ->
                        Text(artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(12.dp))

                    @Composable
                    fun bubble(visibleIndex: Int, label: String, onClick: () -> Unit) {
                        AnimatedVisibility(
                            visible = appearCount >= visibleIndex,
                            enter = fadeIn(animationSpec = tween(120)) + scaleIn(initialScale = 0.85f, animationSpec = spring(stiffness = Spring.StiffnessMediumLow))
                        ) {
                            AssistChip(
                                onClick = onClick,
                                label = { Text(label) },
                                modifier = Modifier.padding(end = 8.dp, bottom = 8.dp)
                            )
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Start,
                        verticalArrangement = Arrangement.Top
                    ) {
                        var idx = 1
                        bubble(idx, if (isPlayingThis) "Pause" else "Play") {
                            actionsSheetOpen = false
                            if (isPlayingThis) viewModel.pauseAudio() else {
                                clearSongSearch()
                                viewModel.playAudio(song.uri)
                            }
                        }
                        idx += 1
                        bubble(idx, "Stop") {
                            actionsSheetOpen = false
                            viewModel.stopAudio()
                        }
                        idx += 1
                        if (!song.isOtherAudio) {
                            bubble(idx, "Play Next") {
                                actionsSheetOpen = false
                                viewModel.playNextFor(song.uri)
                            }
                            idx += 1
                            bubble(idx, "Add to Queue") {
                                actionsSheetOpen = false
                                viewModel.addToQueue(song.uri)
                            }
                            idx += 1
                        }
                        bubble(idx, if (song.isOtherAudio) "Move to Music" else "Move to Other Audio") {
                            actionsSheetOpen = false
                            viewModel.setSongAsOtherAudio(song.uri, !song.isOtherAudio)
                        }
                        idx += 1
                        bubble(idx, "Set Mood") {
                            actionsSheetOpen = false
                            moodDialogOpen = true
                        }
                        idx += 1
                        bubble(idx, "Delete") {
                            actionsSheetOpen = false
                            if (dl != null) {
                                viewModel.deleteDownload(dl.id)
                            } else {
                                viewModel.deleteLibrarySong(song.uri)
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                }
            }
            } // key(actionsOpenKey)
        }

        if (queueSheetOpen) {
            val queuePaths = viewModel.getUserQueueDisplay()
            val currentPath = uiState.currentlyPlayingPath
            @OptIn(ExperimentalMaterial3Api::class)
            ModalBottomSheet(
                onDismissRequest = { queueSheetOpen = false },
                sheetState = queueSheetState
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text("User Queue", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Auto Queue after user queue ends",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = uiState.autoQueueEnabled,
                            onCheckedChange = { viewModel.setAutoQueueEnabled(it) }
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = {
                            queueSheetOpen = false
                            saveShuffleOrder = false
                            newPlaylistName = ""
                            savePlaylistDialog = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Save current playback order as playlist") }
                    Spacer(Modifier.height(10.dp))
                    if (uiState.shuffleEnabled) {
                        OutlinedButton(
                            onClick = {
                                queueSheetOpen = false
                                saveShuffleOrder = true
                                newPlaylistName = ""
                                savePlaylistDialog = true
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Save shuffled order as playlist") }
                        Spacer(Modifier.height(10.dp))
                    }
                    if (queuePaths.isEmpty()) {
                        Text(
                            "Queue is empty. Use song options → Add to Queue / Play Next.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxWidth()) {
                            items(queuePaths.size) { idx ->
                                val path = queuePaths[idx]
                                val lib = uiState.librarySongs.find { it.uri == path }
                                val dl = uiState.downloads.find { it.filePath == path }
                                val title = lib?.title
                                    ?: dl?.title
                                    ?: (try { android.net.Uri.parse(path).lastPathSegment } catch (_: Exception) { null })
                                    ?: "Audio"
                                val isCurrent = path == currentPath
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            viewModel.playQueuedItem(path)
                                            queueSheetOpen = false
                                        }
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        if (isCurrent) Icons.Default.PlayArrow else Icons.Default.MusicNote,
                                        contentDescription = null,
                                        tint = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = title,
                                        color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1
                                    )
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }


@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun SavedPlaylistDetailScreen(
    modifier: Modifier = Modifier,
    playlist: com.example.youtubetomp3.data.SavedPlaylist,
    songsByUri: Map<String, LibrarySong>,
    onBack: () -> Unit,
    onPlay: (List<String>) -> Unit,
    onOrderChanged: (List<String>) -> Unit
) {
    var orderedPaths by remember(playlist.name, playlist.songs) {
        mutableStateOf(playlist.songs.distinct())
    }
    val orderRef = remember(playlist.name) { mutableStateOf(orderedPaths) }
    SideEffect { orderRef.value = orderedPaths }
    var draggingPath by remember { mutableStateOf<String?>(null) }
    var dragCenterY by remember { mutableFloatStateOf(0f) }
    var edgeScrollDirection by remember { mutableIntStateOf(0) }
    var autoScrollJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val edgeScrollZonePx = with(LocalDensity.current) { 72.dp.toPx() }
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.tertiary
    val shape = RoundedCornerShape(20.dp)

    fun moveDraggedSong(direction: Int) {
        if (direction == 0) return
        val draggedPath = draggingPath ?: return
        val order = orderRef.value
        val from = order.indexOf(draggedPath)
        if (from < 0) return
        val neighborIndex = from + direction
        val neighborPath = order.getOrNull(neighborIndex) ?: return
        val visibleItems = listState.layoutInfo.visibleItemsInfo
        val draggedInfo = visibleItems.firstOrNull { it.key == draggedPath } ?: return
        val neighborInfo = visibleItems.firstOrNull { it.key == neighborPath } ?: return
        val draggedCenter = dragCenterY.takeIf { it != 0f }
            ?: (draggedInfo.offset + draggedInfo.size / 2f)
        val neighborCenter = neighborInfo.offset + neighborInfo.size / 2f
        val crossed = if (direction > 0) draggedCenter > neighborCenter else draggedCenter < neighborCenter
        if (!crossed) return

        val nextOrder = order.toMutableList().apply {
            add(neighborIndex, removeAt(from))
        }
        orderRef.value = nextOrder
        orderedPaths = nextOrder
    }

    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onBack) { Text("‹  Playlists") }
            FilledTonalButton(onClick = { onPlay(orderedPaths.distinct()) }, enabled = orderedPaths.isNotEmpty()) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Play")
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 18.dp)
        ) {
            itemsIndexed(orderedPaths, key = { _, path -> path }) { index, path ->
                val song = songsByUri[path]
                val isDragging = draggingPath == path
                val dragScale by animateFloatAsState(
                    targetValue = if (isDragging) 1.045f else 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium
                    ),
                    label = "playlist-drag-scale"
                )
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isDragging) Modifier else Modifier.animateItem(
                                placementSpec = spring(
                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                    stiffness = Spring.StiffnessMediumLow
                                )
                            )
                        )
                        .padding(vertical = 5.dp)
                        .graphicsLayer {
                            val draggedInfo = if (draggingPath == path) {
                                listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == path }
                            } else null
                            translationY = draggedInfo?.let { dragCenterY - (it.offset + it.size / 2f) } ?: 0f
                            scaleX = dragScale
                            scaleY = dragScale
                        }
                        .shadow(
                            elevation = if (isDragging) 14.dp else 5.dp,
                            shape = shape,
                            ambientColor = primary.copy(alpha = if (isDragging) 0.34f else 0.13f),
                            spotColor = secondary.copy(alpha = if (isDragging) 0.30f else 0.11f)
                        )
                        .pointerInput(path) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    draggingPath = path
                                    edgeScrollDirection = 0
                                    val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == path }
                                    dragCenterY = item?.let { it.offset + it.size / 2f } ?: 0f
                                },
                                onDragEnd = {
                                    draggingPath = null
                                    dragCenterY = 0f
                                    edgeScrollDirection = 0
                                    autoScrollJob?.cancel()
                                    autoScrollJob = null
                                    onOrderChanged(orderRef.value.distinct())
                                },
                                onDragCancel = {
                                    draggingPath = null
                                    dragCenterY = 0f
                                    edgeScrollDirection = 0
                                    autoScrollJob?.cancel()
                                    autoScrollJob = null
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragCenterY += dragAmount.y
                                    val initialLayout = listState.layoutInfo
                                    val initialDraggedInfo = initialLayout.visibleItemsInfo.firstOrNull { it.key == path } ?: return@detectDragGesturesAfterLongPress
                                    edgeScrollDirection = when {
                                        dragCenterY < initialLayout.viewportStartOffset + edgeScrollZonePx -> -1
                                        dragCenterY > initialLayout.viewportEndOffset - edgeScrollZonePx -> 1
                                        else -> 0
                                    }
                                    if (edgeScrollDirection != 0 && autoScrollJob?.isActive != true) {
                                        autoScrollJob = scope.launch {
                                            while (edgeScrollDirection != 0 && draggingPath == path) {
                                                val layout = listState.layoutInfo
                                                val edgeDistance = if (edgeScrollDirection < 0) {
                                                    dragCenterY - layout.viewportStartOffset
                                                } else {
                                                    layout.viewportEndOffset - dragCenterY
                                                }
                                                val intensity = (1f - edgeDistance / edgeScrollZonePx).coerceIn(0f, 1f)
                                                listState.scrollBy(edgeScrollDirection * (2f + intensity * 6f))
                                                withFrameNanos { }
                                                moveDraggedSong(edgeScrollDirection)
                                                delay(16)
                                            }
                                        }
                                    }
                                    val visibleItems = listState.layoutInfo.visibleItemsInfo
                                    if (visibleItems.none { it.key == path }) return@detectDragGesturesAfterLongPress

                                    val direction = dragAmount.y.compareTo(0f)
                                    // Swap one adjacent row at a time after crossing its midpoint.
                                    if (visibleItems.any { it.key == path }) moveDraggedSong(direction)
                                }
                            )
                        },
                    shape = shape,
                    colors = CardDefaults.cardColors(
                        containerColor = if (isDragging) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    border = BorderStroke(1.dp, primary.copy(alpha = if (isDragging) 0.65f else 0.22f))
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = (index + 1).toString().padStart(2, '0'),
                            style = MaterialTheme.typography.labelMedium,
                            color = primary,
                            modifier = Modifier.width(30.dp)
                        )
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .background(Brush.linearGradient(listOf(primary.copy(alpha = 0.22f), secondary.copy(alpha = 0.16f))), RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.MusicNote, contentDescription = null, tint = primary)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                song?.title ?: android.net.Uri.parse(path).lastPathSegment ?: "Unavailable track",
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1
                            )
                            Text(
                                listOfNotNull(song?.artist?.takeIf { it.isNotBlank() }, song?.durationMs?.takeIf { it > 0 }?.let(::formatTime)).ifEmpty { listOf("In saved order") }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        Text("⠿", style = MaterialTheme.typography.titleMedium, color = primary.copy(alpha = 0.8f))
                    }
                }
            }
        }
    }
}


@Composable
private fun PlayerItemRow(
    item: DownloadItem,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = item.title, style = MaterialTheme.typography.titleSmall)
                Text(text = item.artist ?: "Unknown Artist", style = MaterialTheme.typography.bodySmall)
                if (isPlaying && durationMs > 0L) {
                    val progress = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .padding(top = 6.dp)
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isPlaying) {
                    IconButton(onClick = onPause) { Icon(Icons.Default.Pause, contentDescription = null) }
                    IconButton(onClick = onStop) { Icon(Icons.Default.Stop, contentDescription = null) }
                } else {
                    IconButton(onClick = onPlay) { Icon(Icons.Default.PlayArrow, contentDescription = null) }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun LibrarySongRow(
    song: LibrarySong,
    modifier: Modifier = Modifier,
    download: DownloadItem?,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onOpenActions: () -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = {
                    if (isPlaying) onPause() else onPlay()
                },
                onLongClick = onOpenActions
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Thumbnail / artwork fallback
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(MaterialTheme.shapes.small),
                contentAlignment = Alignment.Center
            ) {
                val thumb = download?.thumbnailUrl
                if (!thumb.isNullOrBlank()) {
                    AsyncImage(
                        model = thumb,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(text = song.title, style = MaterialTheme.typography.titleSmall)
                Text(text = song.artist ?: "Unknown Artist", style = MaterialTheme.typography.bodySmall)
                download?.moodTag?.takeIf { it.isNotBlank() }?.let { tag ->
                    Text(
                        text = "Mood: $tag",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (isPlaying && durationMs > 0L) {
                    val progress = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .padding(top = 6.dp)
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onOpenActions) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More")
                }
                if (isPlaying) {
                    IconButton(onClick = onPause) { Icon(Icons.Default.Pause, contentDescription = null) }
                    IconButton(onClick = onStop) { Icon(Icons.Default.Stop, contentDescription = null) }
                } else {
                    IconButton(onClick = onPlay) { Icon(Icons.Default.PlayArrow, contentDescription = null) }
                }
            }
        }
    }
}

@Composable
private fun NowPlayingControls(
    title: String,
    artist: String?,
    artworkData: ByteArray?,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    shuffleEnabled: Boolean,
    repeatOne: Boolean,
    allowShuffle: Boolean,
    allowRepeatOne: Boolean,
    onToggleShuffle: () -> Unit,
    onPrev: () -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onNext: () -> Unit,
    onToggleRepeatOne: () -> Unit,
    onSeekPercent: (Float) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp)
        ) {
            // Artwork with slight pulse when playing
            val artBitmap = remember(artworkData) {
                artworkData?.let { data ->
                    try { BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap() } catch (_: Exception) { null }
                }
            }
            val artScale by animateFloatAsState(targetValue = if (isPlaying) 1.03f else 1.0f, label = "artScale")
            if (artBitmap != null) {
                Image(
                    artBitmap,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .graphicsLayer { scaleX = artScale; scaleY = artScale }
                )
                Spacer(Modifier.height(8.dp))
            }
            // Title + artist
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            if (!artist.isNullOrBlank()) {
                Text(text = artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // Progress slider with time labels
            var isSliding by remember { mutableStateOf(false) }
            var sliderPos by remember { mutableFloatStateOf(0f) }
            LaunchedEffect(positionMs, durationMs, isSliding) {
                if (!isSliding && durationMs > 0L) {
                    sliderPos = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                }
            }
            if (durationMs > 0L) {
                Slider(
                    value = sliderPos,
                    onValueChange = { v ->
                        isSliding = true
                        sliderPos = v
                    },
                    onValueChangeFinished = {
                        onSeekPercent(sliderPos)
                        isSliding = false
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatTime(positionMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val remaining = (durationMs - positionMs).coerceAtLeast(0L)
                    Text("-${formatTime(remaining)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // Control row
            val shuffleScale by animateFloatAsState(
                targetValue = if (shuffleEnabled) 1.1f else 1.0f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
                label = "shuffleScale"
            )
            val repeatScale by animateFloatAsState(
                targetValue = if (repeatOne) 1.1f else 1.0f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
                label = "repeatScale"
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (allowShuffle) {
                    IconButton(onClick = onToggleShuffle) {
                        Icon(
                            Icons.Default.Shuffle,
                            contentDescription = "Shuffle",
                            tint = if (shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.scale(shuffleScale)
                        )
                    }
                } else Spacer(Modifier.width(48.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onPrev) { Icon(Icons.Default.SkipPrevious, contentDescription = "Previous") }
                    // Big play/pause
                    FilledIconButton(onClick = { if (isPlaying) onPause() else onPlay() }) {
                        if (isPlaying) {
                            Icon(Icons.Default.Pause, contentDescription = "Pause")
                        } else {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Play")
                        }
                    }
                    IconButton(onClick = onNext) { Icon(Icons.Default.SkipNext, contentDescription = "Next") }
                }

                if (allowRepeatOne) {
                    IconButton(onClick = onToggleRepeatOne) {
                        if (repeatOne) {
                            BadgedBox(badge = { Badge { Text("1") } }) {
                                Icon(
                                    Icons.Default.Repeat,
                                    contentDescription = "Repeat One",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.scale(repeatScale)
                                )
                            }
                        } else {
                            Icon(
                                Icons.Default.Repeat,
                                contentDescription = "Repeat One",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.scale(repeatScale)
                            )
                        }
                    }
                } else Spacer(Modifier.width(48.dp))
            }
        }
    }
}

@Composable
private fun RotatingDisk(
    artworkData: ByteArray?,
    isPlaying: Boolean,
    sizeDp: androidx.compose.ui.unit.Dp = 220.dp
) {
    val bitmap = remember(artworkData) {
        artworkData?.let { data ->
            try { BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap() } catch (_: Exception) { null }
        }
    }
    // Capture theme colors outside of drawBehind (draw scope is not @Composable)
    val surfaceVariantColor = MaterialTheme.colorScheme.surfaceVariant
    val primaryColor = MaterialTheme.colorScheme.primary
    val bgColor = MaterialTheme.colorScheme.background
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(isPlaying) {
        if (isPlaying) {
            while (true) {
                rotation.animateTo(
                    rotation.value + 360f,
                    animationSpec = tween(durationMillis = 8000, easing = LinearEasing)
                )
            }
        }
    }
    val rot = rotation.value % 360f

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(sizeDp)
            .graphicsLayer { rotationZ = rot },
        contentAlignment = Alignment.Center
    ) {
        val diskModifier = Modifier
            .size(sizeDp)
            .clip(CircleShape)
        if (bitmap != null) {
            Image(
                bitmap,
                contentDescription = null,
                modifier = diskModifier,
                contentScale = ContentScale.Crop
            )
        } else {
            // Stylized placeholder disk
            Box(
                modifier = diskModifier.drawBehind {
                    val r = size.minDimension / 2f
                    drawCircle(color = surfaceVariantColor)
                    drawCircle(color = primaryColor.copy(alpha = 0.2f), radius = r * 0.85f)
                    drawCircle(color = primaryColor.copy(alpha = 0.15f), radius = r * 0.65f)
                }
            )
        }
        // Center hole
        Box(
            modifier = Modifier
                .size(sizeDp * 0.14f)
                .clip(CircleShape)
                .drawBehind { drawCircle(color = bgColor) }
        )
    }
}

@Composable
private fun BeatReactiveOrb(
    artworkData: ByteArray?,
    fallbackArtworkUrl: String?,
    isPlaying: Boolean,
    audioSessionId: Int,
    sizeDp: androidx.compose.ui.unit.Dp = 240.dp
) {
    val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant
    val primary = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    val bg = MaterialTheme.colorScheme.background

    // Real beat level from Visualizer (falls back to synthetic pulse if unavailable).
    val visLevel = rememberVisualizerBeatLevel(
        enabled = isPlaying,
        audioSessionId = audioSessionId
    )

    // Synthetic fallback (and also a smoothing carrier for devices where Visualizer is blocked).
    val infinite = rememberInfiniteTransition(label = "beat")
    val beat by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 520, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "beatPhase"
    )
    val phase = if (isPlaying) beat else 0f
    val synth = if (isPlaying) (0.78f + 0.22f * sin(phase * (Math.PI * 2.0).toFloat())).coerceIn(0.72f, 1.05f) else 0.88f
    // Blend: when Visualizer works, it dominates; otherwise we stay on synth.
    val pulse = if (isPlaying) {
        val reactive = (0.82f + (visLevel * 0.30f)).coerceIn(0.74f, 1.10f)
        // If visLevel is near-zero (no data), keep synth so the UI doesn't look dead.
        val w = (visLevel * 1.25f).coerceIn(0f, 1f)
        (synth * (1f - w) + reactive * w)
    } else synth

    // Center uses a premium music logo; artwork args kept for call-site compatibility.
    @Suppress("UNUSED_PARAMETER")
    val _artworkKeep = artworkData to fallbackArtworkUrl
    val contentRotation = remember { Animatable(0f) }
    LaunchedEffect(isPlaying) {
        if (isPlaying) {
            while (true) {
                contentRotation.animateTo(
                    contentRotation.value + 360f,
                    animationSpec = tween(durationMillis = 9000, easing = LinearEasing)
                )
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(sizeDp),
        contentAlignment = Alignment.Center
    ) {
        // Abstract reactive orb background
        Canvas(
            modifier = Modifier
                .size(sizeDp)
                .graphicsLayer {
                    scaleX = pulse
                    scaleY = pulse
                }
        ) {
            val r = size.minDimension / 2f
            val center = Offset(size.width / 2f, size.height / 2f)

            // Soft base disk
            drawCircle(color = surfaceVariant.copy(alpha = 0.55f), radius = r, center = center)

            // Outer glow ring
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(primary.copy(alpha = 0.55f), primary.copy(alpha = 0.0f)),
                    center = center,
                    radius = r * 1.15f
                ),
                radius = r * 1.05f,
                center = center
            )

            // Three “beat blobs” orbiting the rim
            val angles = floatArrayOf(phase * 6.28f, phase * 6.28f + 2.15f, phase * 6.28f + 4.1f)
            val blobRadius = r * 0.16f
            val orbit = r * 0.78f
            angles.forEachIndexed { idx, a ->
                val wobble = 0.92f + 0.08f * kotlin.math.sin(phase * 6.28f + idx)
                val x = center.x + orbit * kotlin.math.cos(a) * wobble
                val y = center.y + orbit * kotlin.math.sin(a) * wobble
                drawCircle(
                    color = primary.copy(alpha = 0.22f),
                    radius = blobRadius * (0.85f + 0.25f * wobble),
                    center = Offset(x, y)
                )
            }

            // Inner highlight ring
            drawCircle(
                color = onSurface.copy(alpha = if (isPlaying) 0.09f else 0.06f),
                radius = r * 0.88f,
                center = center,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = r * 0.03f)
            )

            // Subtle inner gradient
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(bg.copy(alpha = 0.0f), bg.copy(alpha = 0.28f)),
                    center = center,
                    radius = r
                ),
                radius = r,
                center = center
            )
        }

        // Premium centered music logo (replaces artwork/app-icon disc)
        val centerSize = sizeDp * 0.46f
        val borderSize = sizeDp * 0.52f

        Box(
            modifier = Modifier
                .size(borderSize)
                .clip(CircleShape)
                .background(Color.Transparent)
                .drawBehind {
                    val stroke = size.minDimension * 0.035f
                    drawCircle(
                        color = primary.copy(alpha = 0.42f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke)
                    )
                }
        )

        Box(
            modifier = Modifier
                .size(centerSize)
                .graphicsLayer { rotationZ = contentRotation.value % 360f }
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            primary.copy(alpha = 0.55f),
                            surfaceVariant.copy(alpha = 0.92f),
                            bg.copy(alpha = 0.85f)
                        )
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            // Soft inner disc
            Box(
                modifier = Modifier
                    .fillMaxSize(0.78f)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.18f),
                                primary.copy(alpha = 0.28f),
                                Color.Transparent
                            )
                        )
                    )
            )
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = onSurface.copy(alpha = 0.92f),
                modifier = Modifier.size(centerSize * 0.42f)
            )
        }

        // Falling musical notes — spawn only while playing; existing notes finish falling on pause
        FallingMusicNotes(
            isPlaying = isPlaying,
            modifier = Modifier
                .fillMaxWidth()
                .height(sizeDp)
        )
    }
}

private data class FallingNote(
    val id: Long,
    val startXFrac: Float,
    val sizeDp: Float,
    val rotation: Float,
    val durationMs: Int,
    val drift: Float,
    val alpha: Float
)

@Composable
private fun FallingMusicNotes(
    isPlaying: Boolean,
    modifier: Modifier = Modifier
) {
    var notes by remember { mutableStateOf<List<FallingNote>>(emptyList()) }
    var nextId by remember { mutableLongStateOf(0L) }

    // Spawn gently while playing; stop spawning immediately on pause/stop
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        while (true) {
            delay(Random.nextLong(420L, 780L))
            if (!isPlaying) break
            // Keep the field uncluttered
            if (notes.size >= 7) continue
            nextId += 1
            notes = notes + FallingNote(
                id = nextId,
                startXFrac = Random.nextFloat(),
                sizeDp = Random.nextFloat() * 10f + 22f,
                rotation = Random.nextFloat() * 50f - 25f,
                durationMs = Random.nextInt(2800, 4200),
                drift = Random.nextFloat() * 48f - 24f,
                alpha = Random.nextFloat() * 0.25f + 0.45f
            )
        }
    }

    BoxWithConstraints(modifier = modifier) {
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val density = androidx.compose.ui.platform.LocalDensity.current

        notes.forEach { note ->
            key(note.id) {
                val progress = remember { Animatable(0f) }
                LaunchedEffect(note.id) {
                    progress.animateTo(
                        1f,
                        animationSpec = tween(
                            durationMillis = note.durationMs,
                            easing = LinearEasing
                        )
                    )
                    notes = notes.filter { it.id != note.id }
                }
                val y = -40f + (heightPx + 80f) * progress.value
                val x = note.startXFrac * widthPx + note.drift * progress.value
                val rot = note.rotation + progress.value * (note.drift * 0.35f)
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = note.alpha * (1f - progress.value * 0.35f)),
                    modifier = Modifier
                        .offset {
                            IntOffset(x.toInt(), y.toInt())
                        }
                        .size(with(density) { note.sizeDp.dp })
                        .graphicsLayer {
                            rotationZ = rot
                            // Slight scale for a thicker/heavier feel
                            scaleX = 1.15f
                            scaleY = 1.15f
                        }
                )
            }
        }
    }
}

@Composable
private fun rememberVisualizerBeatLevel(
    enabled: Boolean,
    audioSessionId: Int
): Float {
    var level by remember { mutableFloatStateOf(0f) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    DisposableEffect(enabled, audioSessionId) {
        var visualizer: Visualizer? = null
        if (!enabled || audioSessionId <= 0) {
            level = 0f
            onDispose { }
        } else {
            try {
                val v = Visualizer(audioSessionId)
                visualizer = v

                // Smallest capture size to keep overhead low
                val range = try { Visualizer.getCaptureSizeRange() } catch (_: Exception) { intArrayOf(128, 1024) }
                val captureSize = range.firstOrNull()?.coerceAtLeast(128) ?: 128
                try { v.captureSize = captureSize } catch (_: Exception) { }

                // Throttle via Visualizer's built-in rate (we also smooth)
                v.setDataCaptureListener(
                    object : Visualizer.OnDataCaptureListener {
                        // Simple envelope follower: RMS of waveform bytes -> 0..1
                        override fun onWaveFormDataCapture(
                            visualizer: Visualizer?,
                            waveform: ByteArray?,
                            samplingRate: Int
                        ) {
                            val data = waveform ?: return
                            if (data.isEmpty()) return
                            var sum = 0.0
                            // data is signed 8-bit PCM centered at 0
                            for (b in data) {
                                val x = b.toInt() / 128.0
                                sum += x * x
                            }
                            val rms = sqrt(sum / data.size.toDouble()) // 0..~1
                            val target = (rms * 1.35).coerceIn(0.0, 1.0).toFloat()
                            mainHandler.post {
                                // Attack/decay smoothing: fast up, slower down
                                val cur = level
                                val next = if (target > cur) (cur * 0.55f + target * 0.45f) else (cur * 0.80f + target * 0.20f)
                                level = next.coerceIn(0f, 1f)
                            }
                        }

                        override fun onFftDataCapture(
                            visualizer: Visualizer?,
                            fft: ByteArray?,
                            samplingRate: Int
                        ) {
                            // Not used (FFT is heavier; waveform RMS is enough for beat feel)
                        }
                    },
                    Visualizer.getMaxCaptureRate() / 2,
                    true,
                    false
                )
                v.enabled = true
            } catch (_: SecurityException) {
                // Some devices require RECORD_AUDIO permission; fall back silently.
                level = 0f
            } catch (_: Throwable) {
                level = 0f
            }

            onDispose {
                try {
                    visualizer?.enabled = false
                } catch (_: Exception) { }
                try {
                    visualizer?.release()
                } catch (_: Exception) { }
            }
        }
    }

    return level
}

private fun formatTime(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = (ms / 1000).toInt()
    val m = totalSec / 60
    val s = totalSec % 60
    return String.format(java.util.Locale.US, "%d:%02d", m, s)
}
