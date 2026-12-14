package com.example.youtubetomp3.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.youtubetomp3.R
import com.example.youtubetomp3.data.DownloadItem
import com.example.youtubetomp3.data.SavedPlaylist
import com.example.youtubetomp3.repository.DownloadRepository
import com.example.youtubetomp3.service.AudioPlayerService
import com.example.youtubetomp3.service.AudioDownloadService
import com.example.youtubetomp3.newpipe.NewPipeLinkProcessor
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import android.media.MediaMetadataRetriever
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.edit
import com.example.youtubetomp3.data.appDataStore
import android.provider.MediaStore
import android.content.ContentUris
import android.content.IntentSender
import android.app.RecoverableSecurityException
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import javax.inject.Inject
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONArray
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import androidx.lifecycle.Observer
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import com.example.youtubetomp3.service.YouTubeDownloadWorker
import java.util.concurrent.ConcurrentHashMap

 

@HiltViewModel
class MainViewModel @Inject constructor(
    private val downloadRepository: DownloadRepository,
    private val audioPlayerService: AudioPlayerService,
    private val audioDownloadService: AudioDownloadService,
    private val newPipeLinkProcessor: NewPipeLinkProcessor,
    private val httpClient: OkHttpClient,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    // Emits newly shared URLs so the UI can react even when activity is already running
    private val _sharedUrlEvents = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val sharedUrlEvents: SharedFlow<String> = _sharedUrlEvents.asSharedFlow()

    // Emits an IntentSender when the OS requires user confirmation to delete a MediaStore item.
    private val _deleteRequestEvents = MutableSharedFlow<IntentSender>(extraBufferCapacity = 1)
    val deleteRequestEvents: SharedFlow<IntentSender> = _deleteRequestEvents.asSharedFlow()

    private var pendingDeleteUri: Uri? = null
    private val enqueueingVideoIds = ConcurrentHashMap.newKeySet<String>()
    private var duplicateCleanupStarted = false

    // Smoothing job for transform stage (0.70 -> ~0.90)
    private var transformSmoothingJob: Job? = null

    // Notification rate-limiting state
    private var notifyLastTs = 0L
    private var notifyLastPercent = -1
    private var notifyLastLabel = ""
    private var notifyInProgress = false

    // UI debouncing to limit Compose recompositions and main-thread work
    private var uiProgressLastTs = 0L
    private var uiProgressLastPercent = -1
    private var uiProgressLastLabel = ""
    private var byteUiLastTs = 0L
    private var byteUiLastBytes = 0L

    // Persist last playback info
    private val KEY_LAST_PATH = stringPreferencesKey("last_path")
    private val KEY_LAST_POS = longPreferencesKey("last_pos_ms")
    private var lastPersistedPath: String? = null
    private var lastPersistedPos: Long = -1L

    private val KEY_LIBRARY_MOODS_JSON = stringPreferencesKey("library_moods_json")
    private val KEY_AUTO_QUEUE = booleanPreferencesKey("auto_queue_enabled")
    private val KEY_SAVED_PLAYLISTS = stringPreferencesKey("saved_playlists_json")
    private val KEY_OTHER_AUDIO = stringPreferencesKey("other_audio_uris_json")
    private val KEY_FORCE_MUSIC = stringPreferencesKey("music_uris_json")
    private var libraryRefreshJob: Job? = null
    @Volatile private var libraryScanJob: Job? = null
    @Volatile private var libraryLoaded = false
    private var userQueueSessionActive = false
    private var userQueueHandoffJob: Job? = null
    private var recentUserQueuePaths: List<String> = emptyList()
    private var activePlaylistPaths: List<String>? = null
    private var shuffleBeforeSavedPlaylist: Boolean? = null
    private var repeatBeforeSavedPlaylist: Boolean? = null
    private val mediaStoreObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            requestLibraryRefresh()
        }
    }

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "download_channel"
        private const val CHANNEL_NAME = "Downloads"
    }

    init {
        // Observe downloads via Room Flow to auto-update UI
        viewModelScope.launch {
            try {
                downloadRepository.getAllDownloadsFlow()
                    .catch { e ->
                        Log.e("MainViewModel", "Downloads flow error", e)
                        _uiState.update { it.copy(downloads = emptyList()) }
                    }
                    .collect { downloads ->
                        Log.d("MainViewModel", "Loaded ${downloads.size} downloads (flow)")
                        _uiState.update { it.copy(downloads = downloads) }
                        if (!duplicateCleanupStarted) {
                            duplicateCleanupStarted = true
                            viewModelScope.launch(Dispatchers.IO) { removeDuplicateDownloadedTracks() }
                        }
                    }
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to collect downloads flow", e)
                _uiState.update { it.copy(downloads = emptyList()) }
            }
        }
        // Observe audio player state to drive UI play/pause and progress
        viewModelScope.launch {
            try {
                audioPlayerService.playerState.collect { ps ->
                    _uiState.update {
                        it.copy(
                            isPlaying = ps.isPlaying,
                            currentlyPlayingPath = ps.currentFilePath,
                            playbackPositionMs = ps.positionMs,
                            playbackDurationMs = ps.durationMs,
                            artworkData = ps.artworkData,
                            audioSessionId = ps.audioSessionId
                        )
                    }
                    // Persist last playback path/position occasionally
                    val path = ps.currentFilePath
                    val pos = ps.positionMs
                    val now = System.currentTimeMillis()
                    val shouldPersist = path != null && (
                        path != lastPersistedPath ||
                        kotlin.math.abs(pos - lastPersistedPos) >= 2000
                    )
                    if (shouldPersist) {
                        try {
                            context.appDataStore.edit { prefs ->
                                prefs[KEY_LAST_PATH] = path!!
                                prefs[KEY_LAST_POS] = pos
                            }
                            lastPersistedPath = path
                            lastPersistedPos = pos
                        } catch (_: Exception) { }
                    }
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "Player state collection failed", e)
            }
        }
        // Load last saved playback info on startup
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val prefs = context.appDataStore.data.first()
                val p = prefs[KEY_LAST_PATH]
                val ms = prefs[KEY_LAST_POS] ?: 0L
                val autoQ = prefs[KEY_AUTO_QUEUE] ?: true
                if (!p.isNullOrBlank()) {
                    withContext(Dispatchers.Main) {
                        _uiState.update {
                            it.copy(
                                currentlyPlayingPath = p,
                                playbackPositionMs = ms,
                                autoQueueEnabled = autoQ
                            )
                        }
                        lastPersistedPath = p
                        lastPersistedPos = ms
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        _uiState.update { it.copy(autoQueueEnabled = autoQ) }
                    }
                }
            } catch (_: Exception) { }
        }
        // Auto-advance when a track ends
        viewModelScope.launch {
            try {
                audioPlayerService.events.collect { ev ->
                    when (ev) {
                        is com.example.youtubetomp3.service.AudioPlayerService.PlayerEvent.TrackEnded -> {
                            handleTrackEnded(ev.finishedPath, ev.autoAdvanced)
                        }
                        is com.example.youtubetomp3.service.AudioPlayerService.PlayerEvent.AutoClosed -> {
                            // Handle auto-closed event
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "Player events collection failed", e)
            }
        }
        viewModelScope.launch {
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            callbackFlow {
                val workInfos = WorkManager.getInstance(context)
                    .getWorkInfosByTagLiveData(YouTubeDownloadWorker.TAG)
                val observer = Observer<List<WorkInfo>> { trySend(it) }
                workInfos.observeForever(observer)
                awaitClose { workInfos.removeObserver(observer) }
            }.collect { infos ->
                val activeCandidates = infos.filter { !it.state.isFinished }
                val seenVideoIds = mutableSetOf<String>()
                val active = activeCandidates.filter { work ->
                    val videoId = work.tags.firstOrNull {
                        it.startsWith(YouTubeDownloadWorker.VIDEO_ID_TAG_PREFIX)
                    }?.removePrefix(YouTubeDownloadWorker.VIDEO_ID_TAG_PREFIX)
                    if (videoId == null || seenVideoIds.add(videoId)) {
                        true
                    } else {
                        WorkManager.getInstance(context).cancelWorkById(work.id)
                        Log.w("MainViewModel", "Cancelled duplicate active download for $videoId")
                        false
                    }
                }
                val running = active.firstOrNull { it.state == WorkInfo.State.RUNNING }
                val cards = active.map { work ->
                    val progressData = work.progress
                    val duration = progressData.getLong(YouTubeDownloadWorker.KEY_DURATION_MS, 0L)
                    DownloadQueueCardState(
                        id = work.id.toString(),
                        title = progressData.getString(YouTubeDownloadWorker.KEY_TITLE)
                            ?.takeIf { it.isNotBlank() } ?: "Preparing music",
                        thumbnailUrl = progressData.getString(YouTubeDownloadWorker.KEY_THUMBNAIL)
                            ?.takeIf { it.isNotBlank() },
                        stage = progressData.getString(YouTubeDownloadWorker.KEY_STAGE)
                            ?: YouTubeDownloadWorker.STAGE_FETCHING,
                        progress = (progressData.getInt(YouTubeDownloadWorker.KEY_PROGRESS, 0) / 100f)
                            .coerceIn(0f, 1f),
                        durationMs = duration.takeIf { it > 0L }
                    )
                }
                val progress = running?.progress?.getInt(YouTubeDownloadWorker.KEY_PROGRESS, 0) ?: 0
                val title = running?.progress?.getString(YouTubeDownloadWorker.KEY_TITLE)
                _uiState.update { state ->
                    state.copy(
                        activeDownloads = active.size,
                        downloadQueueCards = cards,
                        isLoading = active.isNotEmpty() || state.isLoading && state.activeDownloads == 0,
                        currentDownloadProgress = if (active.isEmpty()) 0f else progress / 100f,
                        currentProgressLabel = when {
                            active.size > 1 -> ""
                            running != null -> title?.let { "Downloading $it" } ?: "Downloading"
                            active.isNotEmpty() -> "Download queued"
                            else -> ""
                        },
                        progressIndeterminate = active.isNotEmpty() && (running == null || progress == 0)
                    )
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val prefs = context.appDataStore.data.first()
                val storedPlaylists = prefs[KEY_SAVED_PLAYLISTS]
                val playlists = decodePlaylists(storedPlaylists)
                _uiState.update { it.copy(savedPlaylists = playlists) }
                val normalized = encodePlaylists(playlists)
                if (storedPlaylists != null && storedPlaylists != normalized) {
                    context.appDataStore.edit { it[KEY_SAVED_PLAYLISTS] = normalized }
                }
            } catch (_: Exception) { }
        }
        registerMediaStoreObserver()
        createNotificationChannel()
    }

    fun scanLibrary(force: Boolean = false) {
        if (libraryLoaded && !force) return
        if (libraryScanJob?.isActive == true && !force) return
        libraryScanJob?.cancel()
        libraryScanJob = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            _uiState.update { it.copy(libraryLoading = true, libraryError = null) }
            try {
                val resolver = context.contentResolver
                val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
                } else {
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                }
                val projection = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.MIME_TYPE,
                    MediaStore.Audio.Media.IS_MUSIC
                )
                // Only include files stored in Music/ (including its subfolders).
                // MediaStore's external audio collection otherwise returns recordings and
                // notification/ringtone audio from all shared-storage directories.
                val selection = "${MediaStore.Audio.Media.MIME_TYPE} LIKE ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
                val selectionArgs = arrayOf(
                    "audio/%",
                    "${android.os.Environment.DIRECTORY_MUSIC}/%"
                )
                val sortOrder = MediaStore.Audio.Media.DATE_ADDED + " DESC"
                val preferences = context.appDataStore.data.first()
                val otherUris = decodeUriSet(preferences[KEY_OTHER_AUDIO])
                val musicUris = decodeUriSet(preferences[KEY_FORCE_MUSIC])

                val items = mutableListOf<com.example.youtubetomp3.data.LibrarySong>()
                resolver.query(collection, projection, selection, selectionArgs, sortOrder)?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    val isMusicCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_MUSIC)
                    while (c.moveToNext()) {
                        val id = c.getLong(idCol)
                        val title = c.getString(titleCol) ?: "Unknown Title"
                        val artist = c.getString(artistCol)
                        val duration = c.getLong(durCol)
                        val contentUri = ContentUris.withAppendedId(collection, id)
                        val uri = contentUri.toString()
                        val song = com.example.youtubetomp3.data.LibrarySong(
                            title = title,
                            artist = artist,
                            durationMs = duration,
                            uri = uri,
                            isOtherAudio = uri in otherUris || (
                                uri !in musicUris &&
                                    ((duration in 1L until 60_000L) || c.getInt(isMusicCol) == 0)
                                )
                        )
                        items.add(song)
                    }
                }
                withContext(Dispatchers.Main) {
                    _uiState.update {
                        it.copy(
                            librarySongs = items.filterNot { song -> song.isOtherAudio },
                            otherAudioSongs = items.filter { song -> song.isOtherAudio },
                            libraryLoading = false,
                            libraryError = null
                        )
                    }
                    libraryLoaded = true
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    _uiState.update { it.copy(libraryLoading = false, libraryError = e.message ?: "Failed to scan library") }
                }
            } finally {
                if (libraryScanJob === kotlinx.coroutines.currentCoroutineContext()[Job]) {
                    libraryScanJob = null
                }
            }
        }
        libraryScanJob?.start()
    }

    fun convertToMP3(youtubeUrl: String) {
        val videoId = extractVideoId(youtubeUrl)
        if (videoId == null) {
            _uiState.update { it.copy(error = "Invalid YouTube URL. Please check the URL format.") }
            return
        }
        if (!enqueueingVideoIds.add(videoId)) {
            _uiState.update { it.copy(error = "This song is already being added to downloads.") }
            return
        }
        val normalizedUrl = if (youtubeUrl.trim().matches(Regex("^[A-Za-z0-9_-]{11}$"))) {
            "https://www.youtube.com/watch?v=${youtubeUrl.trim()}"
        } else youtubeUrl.trim()
        viewModelScope.launch {
            val workManager = WorkManager.getInstance(context)
            val uniqueName = "${YouTubeDownloadWorker.UNIQUE_WORK_PREFIX}$videoId"
            try {
                val alreadyDownloaded = withContext(Dispatchers.IO) {
                    downloadRepository.getAllDownloads().any { extractVideoId(it.youtubeUrl) == videoId }
                }
                if (alreadyDownloaded) {
                    _uiState.update { it.copy(error = "This song is already downloaded.") }
                    return@launch
                }

                val duplicateActiveWork = withContext(Dispatchers.IO) {
                    workManager.getWorkInfosByTag(YouTubeDownloadWorker.videoIdTag(videoId)).get().any { work ->
                        !work.state.isFinished
                    }
                }
                if (duplicateActiveWork) {
                    _uiState.update { it.copy(error = "This song is already queued or downloading.") }
                    return@launch
                }

                val request = OneTimeWorkRequestBuilder<YouTubeDownloadWorker>()
                    .setInputData(workDataOf(
                        YouTubeDownloadWorker.KEY_URL to normalizedUrl,
                        YouTubeDownloadWorker.KEY_VIDEO_ID to videoId
                    ))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .addTag(YouTubeDownloadWorker.TAG)
                    .addTag(YouTubeDownloadWorker.videoIdTag(videoId))
                    .build()
                withContext(Dispatchers.IO) {
                    workManager.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.KEEP, request).result.get()
                }
                _uiState.update { it.copy(error = null) }
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to queue download for $videoId", e)
                _uiState.update { it.copy(error = "Failed to add download: ${e.message ?: "unknown error"}") }
            } finally {
                enqueueingVideoIds.remove(videoId)
            }
        }
    }

    private suspend fun removeDuplicateDownloadedTracks() {
        try {
            val all = downloadRepository.getAllDownloads()
            val groups = all.mapNotNull { item ->
                extractVideoId(item.youtubeUrl)?.let { it to item }
            }.groupBy({ it.first }, { it.second })
            val duplicateGroups = groups.values.filter { it.size > 1 }
            if (duplicateGroups.isEmpty()) return

            val pathsSharedWithOtherSongs = all.groupBy { it.filePath }
                .filterValues { rows -> rows.mapNotNull { extractVideoId(it.youtubeUrl) }.distinct().size > 1 }
                .keys
            val currentlyPlaying = uiState.value.currentlyPlayingPath
            var removedCount = 0
            duplicateGroups.forEach { group ->
                val keep = group.firstOrNull { it.filePath == currentlyPlaying }
                    ?: group.maxByOrNull { it.downloadDate }
                    ?: return@forEach
                group.filterNot { it.id == keep.id }.forEach { duplicate ->
                    val protectedPath = duplicate.filePath == keep.filePath ||
                        duplicate.filePath == currentlyPlaying || duplicate.filePath in pathsSharedWithOtherSongs
                    val fileRemoved = protectedPath || audioDownloadService.deleteMP3File(duplicate.filePath)
                    if (fileRemoved) {
                        downloadRepository.deleteDownload(duplicate.id)
                        removedCount++
                    } else {
                        Log.w("MainViewModel", "Kept duplicate record ${duplicate.id}; backing file could not be safely removed")
                    }
                }
            }
            if (removedCount > 0) Log.i("MainViewModel", "Removed $removedCount duplicate download records")
        } catch (e: Exception) {
            Log.e("MainViewModel", "Duplicate download cleanup failed", e)
        }
    }
    @androidx.media3.common.util.UnstableApi
    fun convertLocalFile(uri: Uri) {
        // Prevent concurrent conversions
        if (uiState.value.isLoading) {
            Log.w("MainViewModel", "Conversion already in progress, ignoring local request")
            return
        }
        Log.d("MainViewModel", "Starting local conversion for uri: $uri")
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null, currentDownloadProgress = 0f) }

            // Show initial notification
            notifyInProgress = true
            updateProgressNotification("Preparing conversion", null, indeterminate = true, force = true)

            try {
                val filePath = audioDownloadService.convertLocalVideoToAudio(
                    
                    inputUri = uri,
                    title = "local audio"
                ) { progress ->
                    val p = progress.coerceIn(0f, 1f)
                    var label = ""
                    var indeterminate = false

                    when {
                        p < 0.70f -> {
                            label = "Preparing conversion"
                            indeterminate = true
                        }
                        p < 0.95f -> {
                            label = "Converting"
                            indeterminate = true
                            if (transformSmoothingJob?.isActive != true) {
                                transformSmoothingJob = viewModelScope.launch {
                                    var local = uiState.value.currentDownloadProgress
                                    if (local < 0.70f) local = 0.70f
                                    while (isActive) {
                                        delay(500)
                                        val current = uiState.value.currentDownloadProgress
                                        val target = 0.90f
                                        if (current >= 0.95f || !uiState.value.isLoading || !uiState.value.progressIndeterminate) break
                                        val next = (current + 0.01f).coerceAtMost(target)
                                        _uiState.update { it.copy(currentDownloadProgress = next) }
                                        if (next >= target) break
                                    }
                                }
                            }
                        }
                        p < 1.0f -> {
                            label = "Finishing up"
                        }
                        else -> {
                            label = "Completed"
                        }
                    }

                    if (p >= 0.95f) {
                        transformSmoothingJob?.cancel()
                        indeterminate = false
                    }

                    _uiState.update {
                        it.copy(
                            currentDownloadProgress = if (p < 0.95f && it.progressIndeterminate) it.currentDownloadProgress else p,
                            currentProgressLabel = label,
                            progressIndeterminate = indeterminate
                        )
                    }

                    val percentInt = if (!indeterminate) (_uiState.value.currentDownloadProgress * 100).toInt() else null
                    updateProgressNotification(label, percentInt, indeterminate)
                }

                // Build download item
                val download = DownloadItem(
                    title = "local audio",
                    artist = resolveArtist(filePath) ?: "Local",
                    duration = resolveDuration(filePath) ?: "Unknown",
                    filePath = filePath,
                    fileSize = getFileSize(filePath),
                    youtubeUrl = "local://",
                    thumbnailUrl = null
                )

                try {
                    downloadRepository.insertDownload(download)
                    scanLibrary(force = true)
                } catch (e: Exception) {
                    Log.e("MainViewModel", "Failed to save local conversion", e)
                    _uiState.update {
                        it.copy(isLoading = false, error = "Failed to save download info: ${e.message}")
                    }
                    completeNotification("Failed to save download info")
                    return@launch
                }

                _uiState.update {
                    it.copy(
                        isLoading = false,
                        currentDownloadProgress = 0f,
                        currentProgressLabel = "",
                        progressIndeterminate = false,
                        error = null
                    )
                }

                completeNotification("Saved: local audio")
                delay(3000)
                clearNotification()
                Log.d("MainViewModel", "Local conversion completed successfully")
            } catch (e: Exception) {
                Log.e("MainViewModel", "Local convert failed", e)
                transformSmoothingJob?.cancel()
                _uiState.update {
                    it.copy(isLoading = false, error = "Failed to convert file: ${e.message}")
                }
                completeNotification("Conversion failed: ${e.message}")
            }
        }
    }

    fun playAudio(filePath: String) {
        Log.d("MainViewModel", "Playing audio: $filePath")
        viewModelScope.launch {
            try {
                userQueueHandoffJob?.cancel()
                userQueueSessionActive = false
                val exitingSavedPlaylist = activePlaylistPaths != null
                if (exitingSavedPlaylist) clearSavedPlaylistMode(restorePlayerSettings = true)
                // Resume only if the underlying player has the same item loaded.
                // After app relaunch, UI may restore `currentlyPlayingPath` but ExoPlayer has no media item prepared yet.
                val canResume = if (exitingSavedPlaylist) false else try {
                    val player = audioPlayerService.getPlayer()
                    val curUri = player?.currentMediaItem?.localConfiguration?.uri?.toString()
                    uiState.value.currentlyPlayingPath == filePath && !uiState.value.isPlaying && curUri == filePath
                } catch (_: Exception) { false }

                if (canResume) {
                    Log.d("MainViewModel", "Resuming existing audio instead of re-queueing: $filePath")
                    audioPlayerService.resumeAudio()
                    // Re-apply preferences in case they changed while paused
                    audioPlayerService.setShuffle(uiState.value.shuffleEnabled)
                    audioPlayerService.setRepeatOne(uiState.value.repeatOne)
                    return@launch
                }

                val lib = uiState.value.librarySongs.map { it.uri }
                val downloads = uiState.value.downloads
                val isLibrary = lib.contains(filePath)
                val isOtherAudio = uiState.value.otherAudioSongs.any { it.uri == filePath }

                // Mood-based queue for downloads: if the chosen track has a moodTag, prefer that mood first.
                val list = if (isOtherAudio) {
                    listOf(filePath)
                } else if (isLibrary) {
                    lib
                } else {
                    val picked = downloads.find { it.filePath == filePath }
                    val mood = picked?.moodTag?.takeIf { !it.isNullOrBlank() }
                    if (mood != null) {
                        val sameMood = downloads.filter { it.filePath != filePath && it.moodTag.equals(mood, ignoreCase = true) }
                        val other = downloads.filter { it.filePath != filePath && !it.moodTag.equals(mood, ignoreCase = true) }
                        listOf(filePath) + sameMood.map { it.filePath } + other.map { it.filePath }
                    } else {
                        downloads.map { it.filePath }
                    }
                }

                val idx = list.indexOf(filePath).let { if (it < 0) 0 else it }
                // Build full queue so notification prev/next work
                audioPlayerService.setQueue(list, idx)
                // Apply current shuffle/repeat preferences to player
                audioPlayerService.setShuffle(uiState.value.shuffleEnabled)
                audioPlayerService.setRepeatOne(uiState.value.repeatOne)

                // If this is an app-downloaded item, repair title metadata and fetch thumbnail artwork.
                val dlMatch = uiState.value.downloads.find { it.filePath == filePath }
                if (dlMatch != null) {
                    repairMediaStoreMetadataIfNeeded(dlMatch)
                    dlMatch.thumbnailUrl?.let { thumb ->
                        val bytes = fetchImageBytes(thumb)
                        if (bytes != null && bytes.isNotEmpty()) {
                            audioPlayerService.setCurrentArtwork(bytes)
                        }
                    }
                }
                Log.d("MainViewModel", "Audio queue set and playback started at index=$idx")
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to play audio", e)
                _uiState.update { it.copy(error = "Failed to play audio: ${e.message}") }
            }
        }
    }

    fun playNextFor(filePath: String) {
        if (activePlaylistPaths != null) clearSavedPlaylistMode(restorePlayerSettings = true)
        audioPlayerService.playNextInQueue(filePath)
        // Explicit user requests must stay in their chosen order even when shuffle is enabled.
        audioPlayerService.setShuffle(false)
        appendToUserQueue(filePath, playNext = true)
    }

    fun addToQueue(filePath: String) {
        if (activePlaylistPaths != null) clearSavedPlaylistMode(restorePlayerSettings = true)
        val state = uiState.value
        val insertAfter = state.userQueue.lastOrNull() ?: state.currentlyPlayingPath
        audioPlayerService.addToQueue(filePath, insertAfter)
        audioPlayerService.setShuffle(false)
        appendToUserQueue(filePath, playNext = false)
    }

    fun playQueuedItem(filePath: String) {
        if (!audioPlayerService.playQueueItem(filePath)) return
        _uiState.update { state ->
            val index = state.userQueue.indexOf(filePath)
            if (index < 0) state else state.copy(userQueue = state.userQueue.drop(index))
        }
        userQueueSessionActive = true
        userQueueHandoffJob?.cancel()
    }

    private fun appendToUserQueue(filePath: String, playNext: Boolean) {
        userQueueSessionActive = true
        userQueueHandoffJob?.cancel()
        _uiState.update { state ->
            val without = state.userQueue.filter { it != filePath }
            val next = if (playNext) {
                val cur = state.currentlyPlayingPath
                val curIdx = without.indexOf(cur)
                if (curIdx >= 0) {
                    without.toMutableList().apply { add(curIdx + 1, filePath) }
                } else {
                    listOf(filePath) + without
                }
            } else {
                without + filePath
            }
            recentUserQueuePaths = next
            state.copy(userQueue = next)
        }
    }

    fun setAutoQueueEnabled(enabled: Boolean) {
        _uiState.update { it.copy(autoQueueEnabled = enabled) }
        viewModelScope.launch {
            try {
                context.appDataStore.edit { it[KEY_AUTO_QUEUE] = enabled }
            } catch (_: Exception) { }
        }
    }

    /**
     * User-only queue for UI: currently playing (if in user queue) + next up to 9 upcoming user songs.
     */
    fun getUserQueueDisplay(): List<String> {
        val uq = uiState.value.userQueue
        if (uq.isEmpty()) return emptyList()
        val cur = uiState.value.currentlyPlayingPath
        val start = uq.indexOf(cur).let { if (it >= 0) it else 0 }
        return uq.drop(start).take(10)
    }

    @Deprecated("Use getUserQueueDisplay() for the user-only queue UI")
    fun getQueueSnapshot(): Pair<List<String>, Int> {
        val paths = getUserQueueDisplay()
        val cur = uiState.value.currentlyPlayingPath
        val idx = paths.indexOf(cur)
        return paths to idx
    }

    private fun handleTrackEnded(finishedPath: String?, autoAdvanced: Boolean) {
        val finished = finishedPath ?: uiState.value.currentlyPlayingPath
        if (activePlaylistPaths != null && !autoAdvanced) {
            restoreNormalPlaybackAfterSavedPlaylist(finished, advanceAfterFinished = true)
            return
        }
        val previousQueue = uiState.value.userQueue
        val finishedWasQueued = finished != null && previousQueue.contains(finished)
        val remaining = if (finished != null) {
            previousQueue.filter { it != finished }
        } else {
            previousQueue
        }
        if (userQueueSessionActive && finishedWasQueued) {
            _uiState.update { it.copy(userQueue = remaining) }
        }

        if (userQueueSessionActive && finishedWasQueued && remaining.isEmpty()) {
            // Last explicitly queued song finished → stop any auto-advanced next track,
            // wait five seconds, then start separate auto recommendations or stop.
            if (autoAdvanced) {
                try { audioPlayerService.pauseAudio() } catch (_: Exception) { }
            }
            userQueueHandoffJob?.cancel()
            userQueueHandoffJob = viewModelScope.launch {
                delay(5000)
                if (!userQueueSessionActive) return@launch
                if (uiState.value.userQueue.isNotEmpty()) return@launch
                if (uiState.value.autoQueueEnabled) {
                    startAutoRecommendations()
                } else {
                    audioPlayerService.stopAudio()
                }
                userQueueSessionActive = false
            }
            return
        }

        if (userQueueSessionActive && remaining.isNotEmpty()) {
            val expected = remaining.firstOrNull()
            val cur = audioPlayerService.getPlayer()?.currentMediaItem?.localConfiguration?.uri?.toString()
            if (expected != null && cur != expected) {
                // Recover when the native queue ended or skipped outside the explicit user queue.
                audioPlayerService.setQueue(remaining, 0)
            }
            return
        }

        // Playlist fully ended (or no user-queue session): advance / wrap via playNext.
        if (!autoAdvanced) {
            playNext()
        }
    }

    private fun startAutoRecommendations() {
        val lib = uiState.value.librarySongs.map { it.uri }
        if (lib.isEmpty()) {
            audioPlayerService.stopAudio()
            return
        }
        val exclude = recentUserQueuePaths.toSet()
        val pool = lib.filter { it !in exclude }.ifEmpty { lib }.shuffled()
        // Auto recommendations must NOT appear in the user queue list.
        _uiState.update { it.copy(userQueue = emptyList()) }
        audioPlayerService.setQueue(pool, 0)
        audioPlayerService.setShuffle(uiState.value.shuffleEnabled)
        audioPlayerService.setRepeatOne(uiState.value.repeatOne)
        userQueueSessionActive = false
    }

    fun saveCurrentQueueAsPlaylist(name: String): Boolean {
        return savePlaybackOrderAsPlaylist(name)
    }

    fun saveShuffledPlaybackAsPlaylist(name: String): Boolean {
        if (!uiState.value.shuffleEnabled) return false
        return savePlaybackOrderAsPlaylist(name, maxTracks = 25)
    }

    private fun savePlaybackOrderAsPlaylist(name: String, maxTracks: Int? = null): Boolean {
        val cleanName = name.trim().take(48)
        if (cleanName.isBlank()) return false
        val otherUris = uiState.value.otherAudioSongs.mapTo(mutableSetOf()) { it.uri }
        val paths = audioPlayerService.getCurrentPlaybackOrderPaths()
            .filterNot { it in otherUris }
            .distinct()
            .let { if (maxTracks == null) it else it.take(maxTracks) }
        if (paths.isEmpty()) return false
        viewModelScope.launch(Dispatchers.IO) {
            val existing = uiState.value.savedPlaylists.filterNot { it.name.equals(cleanName, true) }
            val updated = existing + SavedPlaylist(cleanName, paths)
            context.appDataStore.edit { it[KEY_SAVED_PLAYLISTS] = encodePlaylists(updated) }
            _uiState.update { it.copy(savedPlaylists = updated) }
        }
        return true
    }

    fun playSavedPlaylist(playlist: SavedPlaylist) {
        val available = (uiState.value.librarySongs.map { it.uri } +
            uiState.value.otherAudioSongs.map { it.uri } +
            uiState.value.downloads.map { it.filePath }).toSet()
        val paths = playlist.songs.distinct().filter { it in available }
        if (paths.isEmpty()) {
            _uiState.update { it.copy(error = "This playlist has no available tracks") }
            return
        }
        if (activePlaylistPaths == null) {
            shuffleBeforeSavedPlaylist = uiState.value.shuffleEnabled
            repeatBeforeSavedPlaylist = uiState.value.repeatOne
        }
        userQueueHandoffJob?.cancel()
        userQueueSessionActive = false
        activePlaylistPaths = paths
        _uiState.update {
            it.copy(
                userQueue = emptyList(),
                shuffleEnabled = false,
                repeatOne = false,
                isSavedPlaylistPlaying = true
            )
        }
        audioPlayerService.setQueue(paths, 0)
        audioPlayerService.setShuffle(false)
        audioPlayerService.setRepeatOne(false)
    }

    private fun clearSavedPlaylistMode(restorePlayerSettings: Boolean): Pair<Boolean, Boolean> {
        activePlaylistPaths = null
        val shuffle = shuffleBeforeSavedPlaylist ?: uiState.value.shuffleEnabled
        val repeat = repeatBeforeSavedPlaylist ?: uiState.value.repeatOne
        shuffleBeforeSavedPlaylist = null
        repeatBeforeSavedPlaylist = null
        _uiState.update {
            it.copy(
                isSavedPlaylistPlaying = false,
                shuffleEnabled = shuffle,
                repeatOne = repeat
            )
        }
        if (restorePlayerSettings) {
            audioPlayerService.setShuffle(shuffle)
            audioPlayerService.setRepeatOne(repeat)
        }
        return shuffle to repeat
    }

    private fun restoreNormalPlaybackAfterSavedPlaylist(finishedPath: String?, advanceAfterFinished: Boolean) {
        if (activePlaylistPaths == null) return
        val (shuffle, repeat) = clearSavedPlaylistMode(restorePlayerSettings = false)
        val state = uiState.value
        val libraryPaths = state.librarySongs.map { it.uri }.distinct()
        val downloadedPaths = state.downloads.map { it.filePath }.distinct()
        val normalPaths = when {
            finishedPath != null && finishedPath in libraryPaths -> libraryPaths
            finishedPath != null && finishedPath in downloadedPaths -> downloadedPaths
            libraryPaths.isNotEmpty() -> libraryPaths
            else -> downloadedPaths
        }
        if (normalPaths.isEmpty()) {
            audioPlayerService.stopAudio()
            audioPlayerService.setShuffle(shuffle)
            audioPlayerService.setRepeatOne(repeat)
            return
        }

        val currentIndex = finishedPath?.let(normalPaths::indexOf)?.takeIf { it >= 0 }
        val startIndex = when {
            currentIndex == null -> 0
            !advanceAfterFinished -> currentIndex
            currentIndex == normalPaths.lastIndex -> 0
            else -> currentIndex + 1
        }
        if (advanceAfterFinished && normalPaths.size == 1 && normalPaths[0] == finishedPath) {
            audioPlayerService.stopAudio()
        } else {
            val position = if (advanceAfterFinished) 0L else audioPlayerService.getCurrentPosition()
            audioPlayerService.setQueue(normalPaths, startIndex)
            if (position > 0L) audioPlayerService.seekTo(position)
        }
        audioPlayerService.setShuffle(shuffle)
        audioPlayerService.setRepeatOne(repeat)
    }

    fun returnToNormalPlaybackForAppClose() {
        restoreNormalPlaybackAfterSavedPlaylist(
            finishedPath = uiState.value.currentlyPlayingPath,
            advanceAfterFinished = false
        )
    }

    fun deleteSavedPlaylist(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = uiState.value.savedPlaylists.filterNot { it.name == name }
            context.appDataStore.edit { it[KEY_SAVED_PLAYLISTS] = encodePlaylists(updated) }
            _uiState.update { it.copy(savedPlaylists = updated) }
        }
    }

    fun updateSavedPlaylistOrder(name: String, songs: List<String>) {
        val uniqueSongs = songs.distinct()
        viewModelScope.launch(Dispatchers.IO) {
            val updated = uiState.value.savedPlaylists.map { playlist ->
                if (playlist.name == name) playlist.copy(songs = uniqueSongs) else playlist
            }
            context.appDataStore.edit { it[KEY_SAVED_PLAYLISTS] = encodePlaylists(updated) }
            _uiState.update { it.copy(savedPlaylists = updated) }
        }
    }

    fun setSongAsOtherAudio(path: String, isOther: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val prefs = context.appDataStore.data.first()
            val uris = decodeUriSet(prefs[KEY_OTHER_AUDIO]).toMutableSet()
            val musicUris = decodeUriSet(prefs[KEY_FORCE_MUSIC]).toMutableSet()
            if (isOther) uris.add(path) else uris.remove(path)
            if (isOther) musicUris.remove(path) else musicUris.add(path)
            val updatedPlaylists = if (isOther) {
                uiState.value.savedPlaylists.mapNotNull { playlist ->
                    val songs = playlist.songs.filterNot { it == path }
                    playlist.takeIf { songs.isNotEmpty() }?.copy(songs = songs)
                }
            } else uiState.value.savedPlaylists
            context.appDataStore.edit {
                it[KEY_OTHER_AUDIO] = JSONArray(uris.toList()).toString()
                it[KEY_FORCE_MUSIC] = JSONArray(musicUris.toList()).toString()
                it[KEY_SAVED_PLAYLISTS] = encodePlaylists(updatedPlaylists)
            }
            _uiState.update { it.copy(savedPlaylists = updatedPlaylists) }
            scanLibrary(force = true)
        }
    }

    private fun decodeUriSet(raw: String?): Set<String> = try {
        val json = JSONArray(raw ?: "[]")
        (0 until json.length()).mapNotNull { json.optString(it).takeIf { value -> value.isNotBlank() } }.toSet()
    } catch (_: Exception) { emptySet() }

    private fun decodePlaylists(raw: String?): List<SavedPlaylist> = try {
        val json = JSONArray(raw ?: "[]")
        (0 until json.length()).mapNotNull { index ->
            val item = json.optJSONObject(index) ?: return@mapNotNull null
            val songsJson = item.optJSONArray("songs") ?: return@mapNotNull null
            val songs = (0 until songsJson.length())
                .mapNotNull { songsJson.optString(it).takeIf { value -> value.isNotBlank() } }
                .distinct()
            item.optString("name").takeIf { it.isNotBlank() && songs.isNotEmpty() }?.let { SavedPlaylist(it, songs) }
        }
    } catch (_: Exception) { emptyList() }

    private fun encodePlaylists(playlists: List<SavedPlaylist>): String = JSONArray().apply {
        playlists.forEach { playlist ->
            put(JSONObject().put("name", playlist.name).put("songs", JSONArray(playlist.songs)))
        }
    }.toString()

    fun fadeOutAndStopPlayback() {
        userQueueHandoffJob?.cancel()
        userQueueSessionActive = false
        _uiState.update { it.copy(userQueue = emptyList()) }
        audioPlayerService.fadeOutAndStop(durationMs = 500L)
    }

    fun updateDownloadMoodTag(downloadId: Long, moodTag: String?) {
        viewModelScope.launch {
            try {
                val dl = downloadRepository.getDownloadById(downloadId) ?: return@launch
                val normalized = moodTag?.trim()?.takeIf { it.isNotBlank() }
                downloadRepository.updateDownload(dl.copy(moodTag = normalized))
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to update mood tag", e)
                _uiState.update { it.copy(error = "Failed to update mood: ${e.message}") }
            }
        }
    }

    suspend fun getLibraryMoodTag(uri: String): String? {
        return try {
            val json = context.appDataStore.data.first()[KEY_LIBRARY_MOODS_JSON] ?: return null
            val obj = JSONObject(json)
            obj.optString(uri, "").trim().ifBlank { null }
        } catch (_: Exception) {
            null
        }
    }

    fun setLibraryMoodTag(uri: String, moodTag: String?) {
        val normalized = moodTag?.trim()?.takeIf { it.isNotBlank() }
        viewModelScope.launch {
            try {
                context.appDataStore.edit { prefs ->
                    val cur = prefs[KEY_LIBRARY_MOODS_JSON]
                    val obj = try { JSONObject(cur ?: "{}") } catch (_: Exception) { JSONObject() }
                    if (normalized == null) {
                        obj.remove(uri)
                    } else {
                        obj.put(uri, normalized)
                    }
                    prefs[KEY_LIBRARY_MOODS_JSON] = obj.toString()
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to set library mood tag", e)
                _uiState.update { it.copy(error = "Failed to update mood: ${e.message}") }
            }
        }
    }

    fun deleteLibrarySong(uri: String) {
        viewModelScope.launch {
            try {
                val parsed = try { Uri.parse(uri) } catch (_: Exception) { null }
                if (parsed == null) {
                    _uiState.update { it.copy(error = "Invalid track uri") }
                    return@launch
                }
                val deleted = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.delete(parsed, null, null)
                    } catch (e: SecurityException) {
                        // Android may require a user-confirmed delete request for MediaStore items
                        // (especially those not created by this app).
                        pendingDeleteUri = parsed

                        val intentSender: IntentSender? = when {
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                                try {
                                    MediaStore.createDeleteRequest(context.contentResolver, listOf(parsed)).intentSender
                                } catch (_: Exception) {
                                    null
                                }
                            }
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                                val rse = (e as? RecoverableSecurityException)
                                rse?.userAction?.actionIntent?.intentSender
                            }
                            else -> null
                        }

                        if (intentSender != null) {
                            _deleteRequestEvents.tryEmit(intentSender)
                        }
                        0
                    } catch (_: Exception) {
                        0
                    }
                }
                if (deleted <= 0) {
                    // If we emitted a delete request, UI will prompt the user. Otherwise show an error.
                    if (pendingDeleteUri == null) {
                        _uiState.update { it.copy(error = "Unable to delete track (file not found)") }
                    } else {
                        _uiState.update { it.copy(error = "Delete needs permission approval") }
                    }
                    return@launch
                }
                // Refresh library
                scanLibrary(force = true)
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to delete library song", e)
                _uiState.update { it.copy(error = "Failed to delete track: ${e.message}") }
            }
        }
    }

    fun onDeletePermissionResult(approved: Boolean) {
        if (!approved) {
            pendingDeleteUri = null
            _uiState.update { it.copy(error = "Delete cancelled") }
            return
        }
        val uri = pendingDeleteUri ?: return
        pendingDeleteUri = null
        viewModelScope.launch {
            try {
                val deleted = withContext(Dispatchers.IO) {
                    try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) { 0 }
                }
                if (deleted > 0) {
                    scanLibrary(force = true)
                } else {
                    _uiState.update { it.copy(error = "Unable to delete track") }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(error = "Failed to delete track: ${e.message}") }
            }
        }
    }

    private suspend fun fetchImageBytes(url: String): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                resp.body?.bytes()
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun repairMediaStoreMetadataIfNeeded(download: DownloadItem) {
        val uri = try { Uri.parse(download.filePath) } catch (_: Exception) { null } ?: return
        if (!"content".equals(uri.scheme, ignoreCase = true)) return
        try {
            val values = android.content.ContentValues().apply {
                put(MediaStore.Audio.Media.TITLE, download.title)
                if (!download.artist.isNullOrBlank()) put(MediaStore.Audio.Media.ARTIST, download.artist)
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
            }
            withContext(Dispatchers.IO) {
                context.contentResolver.update(uri, values, null, null)
            }
        } catch (_: Exception) {
        }
    }
    
    fun pauseAudio() {
        Log.d("MainViewModel", "Pausing audio")
        audioPlayerService.pauseAudio()
    }
    
    fun stopAudio() {
        Log.d("MainViewModel", "Stopping audio")
        userQueueHandoffJob?.cancel()
        userQueueSessionActive = false
        if (activePlaylistPaths != null) clearSavedPlaylistMode(restorePlayerSettings = true)
        audioPlayerService.stopAudio()
    }

    fun resumeLastPlayback() {
        val path = uiState.value.currentlyPlayingPath ?: return
        val pos = uiState.value.playbackPositionMs
        viewModelScope.launch {
            try {
                audioPlayerService.playAudio(path)
                if (pos > 0L) audioPlayerService.seekTo(pos)
            } catch (_: Exception) { }
        }
    }

    // --- Spotify-like controls ---
    fun toggleShuffle() {
        if (activePlaylistPaths != null) return
        val newVal = !uiState.value.shuffleEnabled
        _uiState.update { it.copy(shuffleEnabled = newVal) }
        audioPlayerService.setShuffle(newVal)
    }

    fun toggleRepeatOne() {
        if (activePlaylistPaths != null) return
        val newVal = !uiState.value.repeatOne
        _uiState.update { it.copy(repeatOne = newVal) }
        audioPlayerService.setRepeatOne(newVal)
    }

    private fun currentList(): List<String> {
        val state = uiState.value
        val cur = state.currentlyPlayingPath
        activePlaylistPaths?.let { playlist ->
            if (cur == null || cur in playlist) return playlist
        }
        if (state.otherAudioSongs.any { it.uri == cur }) return listOf(cur!!)
        val lib = state.librarySongs
        return if (cur != null && lib.any { it.uri == cur }) {
            lib.map { it.uri }
        } else {
            state.downloads.map { it.filePath }
        }
    }

    private fun currentIndex(): Int? {
        val cur = uiState.value.currentlyPlayingPath ?: return null
        val list = currentList()
        val idx = list.indexOf(cur)
        return if (idx >= 0) idx else null
    }

    fun playIndex(index: Int) {
        val list = currentList()
        if (index in list.indices) {
            activePlaylistPaths?.let { playlist ->
                audioPlayerService.setQueue(playlist, index)
                audioPlayerService.setShuffle(false)
                return
            }
            playAudio(list[index])
        }
    }

    fun playNext() {
        val player = try { audioPlayerService.getPlayer() } catch (_: Exception) { null }
        val hasNext = try { player?.hasNextMediaItem() == true } catch (_: Exception) { false }
        if (hasNext) {
            audioPlayerService.skipToNext()
            return
        }

        if (activePlaylistPaths != null) {
            restoreNormalPlaybackAfterSavedPlaylist(
                finishedPath = uiState.value.currentlyPlayingPath,
                advanceAfterFinished = true
            )
            return
        }
        if (uiState.value.otherAudioSongs.any { it.uri == uiState.value.currentlyPlayingPath }) {
            audioPlayerService.stopAudio()
            return
        }

        // Fallback: compute next index from our current list
        val list = currentList()
        val idx = currentIndex()
        Log.d("MainViewModel", "No next media item reported by player. Falling back. listSize=${list.size} curIdx=${idx}")
        if (list.isEmpty()) return
        val nextIdx = if (idx == null) 0 else (idx + 1).coerceAtMost(list.lastIndex)
        // If we are already at the end, restart at 0 (continuous playback)
        val target = if (idx != null && idx >= list.lastIndex) 0 else nextIdx
        playIndex(target)
    }

    fun playPrevious() {
        // Standardize on a 15-second restart threshold; earlier taps go to the prior track.
        audioPlayerService.playPrevious(restartThresholdMs = 15_000L)
    }

    fun seekToPercent(percent: Float) {
        val dur = uiState.value.playbackDurationMs
        if (dur > 0L) {
            val p = percent.coerceIn(0f, 1f)
            val to = (dur * p).toLong()
            audioPlayerService.seekTo(to)
        }
    }

    fun deleteDownload(downloadId: Long) {
        Log.d("MainViewModel", "Deleting download: $downloadId")
        viewModelScope.launch {
            try {
                val download = downloadRepository.getDownloadById(downloadId)
                download?.let {
                    // Delete the actual MP3 file
                    audioDownloadService.deleteMP3File(it.filePath)
                    // Delete from database
                    downloadRepository.deleteDownload(downloadId)
                    scanLibrary(force = true)
                    Log.d("MainViewModel", "Download deleted successfully")
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "Failed to delete download", e)
                _uiState.update { it.copy(error = "Failed to delete download: ${e.message}") }
            }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }


    // Call this when the user types or pastes a URL
    fun onUrlInputChanged(url: String) {
        val videoId = extractVideoId(url)
        Log.d("MainViewModel", "URL input changed: $url -> Video ID: $videoId")
        _uiState.update { it.copy(currentVideoId = videoId) }
    }

    // Call this when a URL is shared to the app
    fun onSharedUrlReceived(url: String) {
        val videoId = extractVideoId(url)
        Log.d("MainViewModel", "Shared URL received: $url -> Video ID: $videoId")
        _uiState.update { it.copy(currentVideoId = videoId) }
        viewModelScope.launch { _sharedUrlEvents.emit(url) }
    }
    
    // Simple video ID extraction without API
    private fun extractVideoId(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return null

        val idRegex = Regex("^[A-Za-z0-9_-]{11}$")
        fun normalizeCandidate(candidate: String?): String? {
            val c = candidate?.trim()?.takeIf { it.isNotBlank() } ?: return null
            return if (idRegex.matches(c)) c else null
        }

        // If user already pasted a plain videoId
        normalizeCandidate(trimmed)?.let { return it }

        // Try parsing as Uri first (more reliable than regex)
        val uri = try { Uri.parse(trimmed) } catch (_: Exception) { null }
        if (uri != null) {
            // https://www.youtube.com/watch?v=VIDEO_ID
            normalizeCandidate(uri.getQueryParameter("v"))?.let { return it }

            val host = (uri.host ?: "").lowercase()
            val pathSegments = uri.pathSegments ?: emptyList()

            // https://youtu.be/VIDEO_ID
            if (host.endsWith("youtu.be") && pathSegments.isNotEmpty()) {
                normalizeCandidate(pathSegments.firstOrNull())?.let { return it }
            }

            // https://www.youtube.com/shorts/VIDEO_ID
            val shortsIdx = pathSegments.indexOfFirst { it.equals("shorts", ignoreCase = true) }
            if (shortsIdx != -1 && pathSegments.size > shortsIdx + 1) {
                normalizeCandidate(pathSegments[shortsIdx + 1])?.let { return it }
            }

            // https://www.youtube.com/embed/VIDEO_ID
            val embedIdx = pathSegments.indexOfFirst { it.equals("embed", ignoreCase = true) }
            if (embedIdx != -1 && pathSegments.size > embedIdx + 1) {
                normalizeCandidate(pathSegments[embedIdx + 1])?.let { return it }
            }
        }

        // Fallback regexes (also covers music.youtube.com)
        val patterns = listOf(
            Regex("(?:youtube\\.com|music\\.youtube\\.com)/watch\\?.*?[?&]v=([A-Za-z0-9_-]{11})"),
            Regex("youtu\\.be/([A-Za-z0-9_-]{11})"),
            Regex("youtube\\.com/shorts/([A-Za-z0-9_-]{11})"),
            Regex("youtube\\.com/embed/([A-Za-z0-9_-]{11})")
        )

        for (pattern in patterns) {
            val match = pattern.find(trimmed)
            if (match != null) {
                normalizeCandidate(match.groupValues[1])?.let { return it }
            }
        }

        return null
    }

    // Read duration (as mm:ss) and artist metadata from audio file/uri when available
    private fun resolveDuration(path: String): String? = try {
        val retriever = MediaMetadataRetriever()
        val uri = Uri.parse(path)
        if ("content".equals(uri.scheme, ignoreCase = true)) {
            retriever.setDataSource(context, uri)
        } else {
            retriever.setDataSource(path)
        }
        val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        retriever.release()
        durMs?.let { ms ->
            val totalSec = (ms / 1000).toInt()
            val m = totalSec / 60
            val s = totalSec % 60
            String.format(java.util.Locale.US, "%d:%02d", m, s)
        }
    } catch (e: Exception) { null }

    private fun resolveArtist(path: String): String? = try {
        val retriever = MediaMetadataRetriever()
        val uri = Uri.parse(path)
        if ("content".equals(uri.scheme, ignoreCase = true)) {
            retriever.setDataSource(context, uri)
        } else {
            retriever.setDataSource(path)
        }
        val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_AUTHOR)
            ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
        retriever.release()
        artist
    } catch (e: Exception) { null }

    // Resolve size for both content URIs and file paths
    private fun getFileSize(path: String): Long {
        return try {
            val uri = Uri.parse(path)
            if ("content".equals(uri.scheme, ignoreCase = true)) {
                context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                    val idx = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (idx != -1 && c.moveToFirst()) c.getLong(idx) else 0L
                } ?: 0L
            } else {
                java.io.File(path).length()
            }
        } catch (e: Exception) { 0L }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = CHANNEL_NAME
            val descriptionText = "Channel for download notifications"
            val importance = NotificationManager.IMPORTANCE_LOW
            val channel = NotificationChannel(CHANNEL_ID, name, importance).apply {
                description = descriptionText
            }
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    // Throttled progress notification to avoid system muting for noisy updates
    private fun updateProgressNotification(label: String, percent: Int?, indeterminate: Boolean, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val p = percent?.coerceIn(0, 100)
        val shouldNotify = force ||
            (now - notifyLastTs) >= 1000L ||
            (p != null && kotlin.math.abs(p - notifyLastPercent) >= 2) ||
            (label != notifyLastLabel)

        if (!shouldNotify) return

        notifyLastTs = now
        if (p != null) notifyLastPercent = p
        notifyLastLabel = label

        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle("YouTube to MP3")
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setOngoing(notifyInProgress)

        if (indeterminate) {
            builder.setContentText(label)
            builder.setProgress(0, 0, true)
        } else {
            val text = if (p != null) "$label: ${'$'}p%" else label
            builder.setContentText(text)
            if (p != null) builder.setProgress(100, p, false) else builder.setProgress(0, 0, true)
        }

        notificationManager.notify(NOTIFICATION_ID, builder.build())
    }

    private fun formatMB(bytes: Long): String {
        val mb = bytes / 1024.0 / 1024.0
        return String.format(java.util.Locale.US, "%.2f MB", mb)
    }

    private fun completeNotification(message: String) {
        notifyInProgress = false
        notifyLastPercent = -1
        notifyLastLabel = ""
        notifyLastTs = 0L

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_download)
                .setContentTitle("BeatFetcher")
                .setContentText(message)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build()
            notificationManager.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(message: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_download)
                .setContentTitle("BeatFetcher")
                .setContentText(message)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build()
            notificationManager.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun clearNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.cancel(NOTIFICATION_ID)
        }
    }

    private fun registerMediaStoreObserver() {
        try {
            context.contentResolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                true,
                mediaStoreObserver
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.registerContentObserver(
                    MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                    true,
                    mediaStoreObserver
                )
            }
        } catch (e: Exception) {
            Log.w("MainViewModel", "Failed to register MediaStore observer", e)
        }
    }

    private fun requestLibraryRefresh() {
        libraryRefreshJob?.cancel()
        libraryRefreshJob = viewModelScope.launch {
            delay(300)
            scanLibrary(force = true)
        }
    }

    override fun onCleared() {
        super.onCleared()
        try {
            context.contentResolver.unregisterContentObserver(mediaStoreObserver)
        } catch (_: Exception) { }
    }
}
