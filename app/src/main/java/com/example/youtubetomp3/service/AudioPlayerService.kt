package com.example.youtubetomp3.service

import android.content.Context
import android.net.Uri
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.os.Build
import android.provider.MediaStore
import android.app.PendingIntent
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.AudioAttributes
import androidx.media3.session.MediaSession
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.AudioManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import com.example.youtubetomp3.MainActivity

@Singleton
class AudioPlayerService @Inject constructor(
    private val context: Context
) {
    
    private var exoPlayer: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private var lastKnownPosition: Long = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var positionJob: Job? = null
    private var bluetoothReceiver: BroadcastReceiver? = null
    private var wasPlayingBeforeBluetoothDisconnect = false
    private var autoCloseJob: Job? = null
    private var pausedDueToBluetoothDisconnect = false
    private var forcedNextPath: String? = null
    private var forcedNextStarted = false
    private var shouldRestoreShuffleAfterForcedNext = false
    private var fadeJob: Job? = null
    private var metadataJob: Job? = null
    
    private val _playerState = MutableStateFlow(PlayerState())
    val playerState: StateFlow<PlayerState> = _playerState.asStateFlow()
    private val _events = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 1)
    val events: SharedFlow<PlayerEvent> = _events
    
    companion object {
        private const val TAG = "AudioPlayerService"
        private const val AUTO_CLOSE_DELAY_MS = 5 * 60 * 1000L // 5 minutes
    }
    
    /** Build playback resources only after the user asks to play or queue audio. */
    private fun ensurePlayer(): ExoPlayer {
        exoPlayer?.let { return it }
        initializePlayer()
        registerBluetoothReceiver()
        return checkNotNull(exoPlayer)
    }

    private fun initializePlayer() {
        exoPlayer = ExoPlayer.Builder(context).build().apply {
            val audioAttributes = AudioAttributes.Builder()
                .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MUSIC)
                .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                .build()
            setAudioAttributes(audioAttributes, /* handleAudioFocus= */ true)

            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    updateStateFromPlayer()
                    if (exoPlayer?.isPlaying == true) startPositionUpdates() else stopPositionUpdates()
                    if (playbackState == Player.STATE_ENDED) {
                        _events.tryEmit(
                            PlayerEvent.TrackEnded(
                                finishedPath = _playerState.value.currentFilePath,
                                autoAdvanced = false
                            )
                        )
                    }
                }
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    val previousPath = _playerState.value.currentFilePath
                    updateStateFromPlayer()
                    ensureRichMetadataForCurrent()
                    handleForcedNextTransition(mediaItem)
                    // ExoPlayer advances mid-playlist without STATE_ENDED; notify so user-queue handoff can run.
                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                        _events.tryEmit(
                            PlayerEvent.TrackEnded(
                                finishedPath = previousPath,
                                autoAdvanced = true
                            )
                        )
                    }
                }
                
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    updateStateFromPlayer()
                    if (isPlaying) {
                        // Playback resumed - cancel auto-close timer
                        cancelAutoCloseTimer()
                        pausedDueToBluetoothDisconnect = false
                        startPositionUpdates()
                    } else {
                        stopPositionUpdates()
                        // When playback stops, save position in case it was paused due to audio focus loss
                        // (e.g., Bluetooth disconnection). This allows resuming from the same position.
                        exoPlayer?.let { player ->
                            if (player.currentPosition > 0L) {
                                lastKnownPosition = player.currentPosition
                            }
                        }
                    }
                }
                
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    _playerState.value = _playerState.value.copy(
                        error = error.message ?: "Playback error occurred"
                    )
                }
            })
        }
        exoPlayer?.let { player ->
            val activityIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
            val sessionActivity = PendingIntent.getActivity(context, 0, activityIntent, pendingFlags)
            mediaSession = MediaSession.Builder(context, player)
                .setSessionActivity(sessionActivity)
                .build()
        }
    }

    private fun ensureMediaSession() {
        val player = ensurePlayer()
        if (mediaSession != null) return
        val activityIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val sessionActivity = PendingIntent.getActivity(context, 0, activityIntent, pendingFlags)
        mediaSession = MediaSession.Builder(context, player)
            .setSessionActivity(sessionActivity)
            .build()
    }
    
    fun playAudio(filePath: String) {
        try {
            // Cancel auto-close timer when user starts playing
            cancelAutoCloseTimer()
            pausedDueToBluetoothDisconnect = false
            val player = ensurePlayer()
            ensureMediaSession()
            player.volume = 1f

            val uri = Uri.parse(filePath)
            player.apply {
                val currentItem = currentMediaItem
                val isSameItem = currentItem?.localConfiguration?.uri == uri
                if (!isSameItem) {
                    // New item or first play: replace, reset position, and prepare
                    stop()
                    // Set a MediaItem immediately so MediaSession/Bluetooth has title metadata.
                    val item = buildBasicMediaItem(uri)
                    setMediaItem(item, /* startPositionMs= */ 0)
                    prepare()
                    lastKnownPosition = 0L
                } else {
                    // If previously stopped or ended, player is IDLE/ENDED and needs prepare again
                    if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                        prepare()
                    }
                    if (lastKnownPosition > 0L) {
                        seekTo(lastKnownPosition)
                    }
                }
                play()
            }
            enrichCurrentMetadataAsync()
            startPlaybackServiceIfNeeded()
            
            _playerState.value = _playerState.value.copy(
                currentFilePath = filePath,
                error = null
            )
            updateStateFromPlayer()
            startPositionUpdates()
        } catch (e: Exception) {
            _playerState.value = _playerState.value.copy(
                error = "Failed to play audio: ${e.message}"
            )
        }
    }
    
    fun pauseAudio() {
        exoPlayer?.let { player ->
            lastKnownPosition = player.currentPosition
            player.pause()
        }
        updateStateFromPlayer()
        stopPositionUpdates()
        
        // If paused due to Bluetooth disconnect, start auto-close timer
        if (pausedDueToBluetoothDisconnect) {
            startAutoCloseTimer()
        } else {
            // User manually paused - cancel any existing auto-close timer
            cancelAutoCloseTimer()
        }
    }
    
    fun resumeAudio() {
        // Cancel auto-close timer when user resumes playback
        cancelAutoCloseTimer()
        pausedDueToBluetoothDisconnect = false
        ensureMediaSession()
        exoPlayer?.volume = 1f

        exoPlayer?.let { player ->
            if (lastKnownPosition > 0L) player.seekTo(lastKnownPosition)
            player.play()
        }
        startPlaybackServiceIfNeeded()
        updateStateFromPlayer()
        startPositionUpdates()
    }
    
    fun stopAudio() {
        cancelAutoCloseTimer()
        pausedDueToBluetoothDisconnect = false
        fadeJob?.cancel()
        fadeJob = null

        exoPlayer?.stop()
        exoPlayer?.volume = 1f
        lastKnownPosition = 0L
        // Release MediaSession so the system media controls/notification disappear
        mediaSession?.release()
        mediaSession = null
        _playerState.value = _playerState.value.copy(
            currentFilePath = null,
            isPlaying = false,
            positionMs = 0L,
            artworkData = null
        )
        stopPositionUpdates()
        stopPlaybackService()
    }

    /**
     * Smoothly fade volume then fully stop playback and clear the active session.
     * @param durationMs fade length (recommended 300–800ms)
     */
    fun fadeOutAndStop(durationMs: Long = 500L, onDone: (() -> Unit)? = null) {
        fadeJob?.cancel()
        fadeJob = scope.launch {
            val player = exoPlayer
            if (player == null) {
                stopAudio()
                onDone?.invoke()
                return@launch
            }
            val startVol = player.volume.coerceIn(0f, 1f)
            val steps = 16
            val stepMs = (durationMs / steps).coerceAtLeast(16L)
            for (i in 1..steps) {
                player.volume = startVol * (1f - i.toFloat() / steps.toFloat())
                delay(stepMs)
            }
            stopAudio()
            onDone?.invoke()
        }
    }
    
    fun seekTo(position: Long) {
        exoPlayer?.seekTo(position)
        updateStateFromPlayer()
    }
    
    fun getCurrentPosition(): Long {
        return exoPlayer?.currentPosition ?: 0L
    }
    
    fun getDuration(): Long {
        return exoPlayer?.duration ?: 0L
    }
    
    fun isPlaying(): Boolean {
        return exoPlayer?.isPlaying ?: false
    }
    
    fun release() {
        cancelAutoCloseTimer()
        unregisterBluetoothReceiver()
        mediaSession?.release()
        mediaSession = null
        exoPlayer?.release()
        exoPlayer = null
        stopPositionUpdates()
        stopPlaybackService()
    }
    
    /**
     * Register BroadcastReceiver to detect audio output disconnection
     * (Bluetooth, wired headphones, etc.) and pause playback automatically
     */
    private fun registerBluetoothReceiver() {
        bluetoothReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                    // This is triggered when audio output becomes unavailable
                    // (e.g., Bluetooth disconnects, headphones unplugged, audio route changes)
                    Log.d(TAG, "Audio output disconnected - pausing playback")
                    val player = exoPlayer
                    if (player != null && player.isPlaying) {
                        wasPlayingBeforeBluetoothDisconnect = true
                        pausedDueToBluetoothDisconnect = true
                        Log.d(TAG, "Pausing playback due to audio output disconnection")
                        pauseAudio()
                        // Auto-close timer will be started by pauseAudio() since pausedDueToBluetoothDisconnect is true
                    }
                }
            }
        }
        
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        
        try {
            context.registerReceiver(bluetoothReceiver, filter)
            Log.d(TAG, "Audio output receiver registered")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register audio output receiver", e)
        }
    }
    
    /**
     * Start auto-close timer when paused due to Bluetooth disconnect
     * After 5 minutes of inactivity, release resources to save battery
     */
    private fun startAutoCloseTimer() {
        // Cancel any existing timer first
        cancelAutoCloseTimer()
        
        autoCloseJob = scope.launch {
            try {
                Log.d(TAG, "Auto-close timer started (5 minutes)")
                delay(AUTO_CLOSE_DELAY_MS)
                
                // Check if still paused and due to Bluetooth disconnect
                val player = exoPlayer
                if (player != null && !player.isPlaying && pausedDueToBluetoothDisconnect) {
                    Log.d(TAG, "Auto-closing app after 5 minutes of inactivity")
                    
                    // Release player resources to save battery
                    stopAudio()
                    
                    // Emit event to notify ViewModel/UI if needed
                    _events.tryEmit(PlayerEvent.AutoClosed)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in auto-close timer", e)
            }
        }
    }
    
    /**
     * Cancel the auto-close timer
     */
    private fun cancelAutoCloseTimer() {
        autoCloseJob?.cancel()
        autoCloseJob = null
    }
    
    private fun unregisterBluetoothReceiver() {
        bluetoothReceiver?.let { receiver ->
            try {
                context.unregisterReceiver(receiver)
                Log.d(TAG, "Bluetooth receiver unregistered")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to unregister Bluetooth receiver", e)
            }
            bluetoothReceiver = null
        }
    }

    fun getPlayer(): ExoPlayer? = exoPlayer
    fun getMediaSession(): MediaSession? = mediaSession

    fun getQueuePaths(): List<String> {
        val player = exoPlayer ?: return emptyList()
        return try {
            (0 until player.mediaItemCount).mapNotNull { i ->
                player.getMediaItemAt(i).localConfiguration?.uri?.toString()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getQueueCurrentIndex(): Int {
        val player = exoPlayer ?: return -1
        return try { player.currentMediaItemIndex } catch (_: Exception) { -1 }
    }

    /** Returns the active item and the remaining items in the exact order ExoPlayer will visit them. */
    fun getCurrentPlaybackOrderPaths(): List<String> {
        val player = exoPlayer ?: return emptyList()
        return try {
            val timeline = player.currentTimeline
            if (timeline.isEmpty) return emptyList()
            var index = player.currentMediaItemIndex.takeIf { it in 0 until timeline.windowCount }
                ?: timeline.getFirstWindowIndex(player.shuffleModeEnabled)
            val paths = mutableListOf<String>()
            val seen = mutableSetOf<Int>()
            while (index in 0 until timeline.windowCount && seen.size < timeline.windowCount) {
                if (!seen.add(index)) break
                player.getMediaItemAt(index).localConfiguration?.uri?.toString()?.let(paths::add)
                val next = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
                // Save the whole generated shuffle cycle, starting from the current song.
                index = if (next >= 0) next else timeline.getFirstWindowIndex(player.shuffleModeEnabled)
            }
            paths
        } catch (_: Exception) {
            emptyList()
        }
    }
    
    private fun startPositionUpdates() {
        if (positionJob?.isActive == true) return
        positionJob = scope.launch {
            while (isActive) {
                val player = exoPlayer
                if (player != null) {
                    val newPos = player.currentPosition.coerceAtLeast(0L)
                    val newDur = player.duration.takeIf { it > 0 } ?: _playerState.value.durationMs
                    val newIsPlaying = player.isPlaying
                    val newIsLoading = player.playbackState == Player.STATE_BUFFERING
                    val prev = _playerState.value
                    val posThreshold = if (newIsPlaying) 250L else 750L
                    val posChanged = kotlin.math.abs(newPos - prev.positionMs) >= posThreshold
                    if (posChanged ||
                        newDur != prev.durationMs ||
                        newIsPlaying != prev.isPlaying ||
                        newIsLoading != prev.isLoading) {
                        _playerState.value = prev.copy(
                            positionMs = newPos,
                            durationMs = newDur,
                            isPlaying = newIsPlaying,
                            isLoading = newIsLoading
                        )
                    }
                }
                delay(750)
            }
        }
    }

    private fun stopPositionUpdates() {
        positionJob?.cancel()
        positionJob = null
    }

    private fun updateStateFromPlayer() {
        val player = exoPlayer
        if (player != null) {
            val newPos = player.currentPosition.coerceAtLeast(0L)
            val newDur = player.duration.takeIf { it > 0 } ?: _playerState.value.durationMs
            val newIsPlaying = player.isPlaying
            val newIsLoading = player.playbackState == Player.STATE_BUFFERING
            val newPath = player.currentMediaItem?.localConfiguration?.uri?.toString()
            val newArt = player.mediaMetadata.artworkData
            val newSessionId = try { player.audioSessionId } catch (_: Exception) { 0 }
            val prev = _playerState.value
            if (newPos != prev.positionMs ||
                newDur != prev.durationMs ||
                newIsPlaying != prev.isPlaying ||
                newIsLoading != prev.isLoading ||
                newPath != prev.currentFilePath ||
                newSessionId != prev.audioSessionId ||
                !java.util.Arrays.equals(newArt, prev.artworkData)
            ) {
                _playerState.value = prev.copy(
                    isPlaying = newIsPlaying,
                    isLoading = newIsLoading,
                    positionMs = newPos,
                    durationMs = newDur,
                    currentFilePath = newPath,
                    artworkData = newArt,
                    audioSessionId = newSessionId
                )
            }
        }
    }

    // --- Queue/Playlist controls ---
    fun setQueue(paths: List<String>, startIndex: Int) {
        try {
            val player = ensurePlayer()
            clearForcedNextState()
            ensureMediaSession()
            player.volume = 1f
            val items = paths.map { p -> buildBasicMediaItem(Uri.parse(p)) }
            player.stop()
            player.clearMediaItems()
            player.setMediaItems(items, startIndex, /*startPositionMs=*/0)
            player.prepare()
            player.play()
            enrichCurrentMetadataAsync()
            startPlaybackServiceIfNeeded()
        } catch (_: Exception) { }
    }

    fun setShuffle(enabled: Boolean) {
        if (!enabled) {
            // User explicitly turned shuffle off; don't auto-restore later.
            shouldRestoreShuffleAfterForcedNext = false
        }
        exoPlayer?.shuffleModeEnabled = enabled
    }

    fun setRepeatOne(enabled: Boolean) {
        exoPlayer?.repeatMode = if (enabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    fun skipToNext() { exoPlayer?.seekToNextMediaItem() }
    fun skipToPrevious() { exoPlayer?.seekToPreviousMediaItem() }
    fun playPrevious(restartThresholdMs: Long): Boolean {
        val player = exoPlayer ?: return false
        return try {
            if (player.currentPosition >= restartThresholdMs) {
                player.seekTo(0L)
                player.playWhenReady = true
                player.play()
                true
            } else {
                val timeline = player.currentTimeline
                val current = player.currentMediaItemIndex
                if (timeline.isEmpty || current !in 0 until timeline.windowCount || timeline.windowCount < 2) {
                    false
                } else {
                    val previous = timeline.getPreviousWindowIndex(current, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
                    val target = if (previous >= 0) previous else timeline.getLastWindowIndex(player.shuffleModeEnabled)
                    if (target !in 0 until timeline.windowCount || target == current) false else {
                        player.seekTo(target, 0L)
                        player.playWhenReady = true
                        player.play()
                        true
                    }
                }
            }
        } catch (_: Exception) { false }
    }
    fun playQueueItem(filePath: String): Boolean {
        val player = exoPlayer ?: return false
        val uri = Uri.parse(filePath)
        val index = (0 until player.mediaItemCount).firstOrNull { i ->
            player.getMediaItemAt(i).localConfiguration?.uri == uri
        } ?: return false
        clearForcedNextState()
        player.seekTo(index, 0L)
        player.playWhenReady = true
        player.play()
        return true
    }

    fun addToQueue(filePath: String, insertAfterPath: String? = null) {
        try {
            val player = ensurePlayer()
            val uri = Uri.parse(filePath)
            if (player.currentMediaItem?.localConfiguration?.uri == uri) return
            // Keep queue deterministic and place user additions directly after the current
            // user queue tail, ahead of the source playlist's remaining tracks.
            val existingIndex = (0 until player.mediaItemCount).firstOrNull { i ->
                player.getMediaItemAt(i).localConfiguration?.uri == uri
            }
            if (existingIndex != null) {
                player.removeMediaItem(existingIndex)
            }
            val anchorUri = insertAfterPath?.let { Uri.parse(it) }
            val anchorIndex = anchorUri?.let { anchor ->
                (0 until player.mediaItemCount).firstOrNull { i ->
                    player.getMediaItemAt(i).localConfiguration?.uri == anchor
                }
            }
            val insertIndex = anchorIndex?.plus(1) ?: (player.currentMediaItemIndex + 1).coerceAtLeast(0)
            player.addMediaItem(insertIndex.coerceAtMost(player.mediaItemCount), buildBasicMediaItem(uri))
            if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
                player.prepare()
            }
        } catch (_: Exception) { }
    }

    fun playNextInQueue(filePath: String) {
        try {
            val player = ensurePlayer()
            val uri = Uri.parse(filePath)
            if (player.currentMediaItem?.localConfiguration?.uri == uri) return
            // Ensure single upcoming "play next": remove duplicate existing queue entry first.
            val existingIndex = (0 until player.mediaItemCount).firstOrNull { i ->
                player.getMediaItemAt(i).localConfiguration?.uri == uri
            }
            if (existingIndex != null) {
                player.removeMediaItem(existingIndex)
            }
            val idx = (player.currentMediaItemIndex + 1).coerceAtLeast(0)
            player.addMediaItem(idx, buildBasicMediaItem(uri))

            // If shuffle is enabled, temporarily disable it so this inserted item is guaranteed next.
            if (player.shuffleModeEnabled) {
                shouldRestoreShuffleAfterForcedNext = true
                player.shuffleModeEnabled = false
            }
            forcedNextPath = filePath
            forcedNextStarted = false
        } catch (_: Exception) { }
    }

    private fun handleForcedNextTransition(mediaItem: MediaItem?) {
        val target = forcedNextPath ?: return
        val current = mediaItem?.localConfiguration?.uri?.toString()
        if (!forcedNextStarted) {
            if (current == target) {
                forcedNextStarted = true
            }
            return
        }
        // Forced-next song has been played and we moved away from it; restore shuffle behavior.
        if (current != target) {
            if (shouldRestoreShuffleAfterForcedNext) {
                exoPlayer?.shuffleModeEnabled = true
            }
            clearForcedNextState()
        }
    }

    private fun clearForcedNextState() {
        forcedNextPath = null
        forcedNextStarted = false
        shouldRestoreShuffleAfterForcedNext = false
    }

    fun setCurrentArtwork(artworkData: ByteArray?) {
        val player = exoPlayer ?: return
        val idx = player.currentMediaItemIndex
        if (idx < 0) return
        val cur = player.currentMediaItem ?: return
        val uri = cur.localConfiguration?.uri ?: return
        val md = cur.mediaMetadata
        val builder = MediaMetadata.Builder()
            .setTitle(md.title)
            .setArtist(md.artist)
            .setAlbumTitle(md.albumTitle)

        if (artworkData != null) {
            builder.setArtworkData(artworkData, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        }

        try {
            player.replaceMediaItem(idx, MediaItem.Builder().setUri(uri).setMediaMetadata(builder.build()).build())
        } catch (_: Exception) { }
    }

    private fun buildBasicMediaItem(uri: Uri): MediaItem {
        val title = uri.lastPathSegment ?: "Audio"
        val md = MediaMetadata.Builder()
            .setTitle(title)
            .build()
        return MediaItem.Builder().setUri(uri).setMediaMetadata(md).build()
    }

    private data class MediaStoreMeta(
        val title: String?,
        val artist: String?,
        val album: String?,
        val displayName: String?
    )

    private fun queryMediaStoreMeta(uri: Uri): MediaStoreMeta? {
        if (!"content".equals(uri.scheme, ignoreCase = true)) return null
        return try {
            val proj = arrayOf(
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DISPLAY_NAME
            )
            context.contentResolver.query(uri, proj, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return null
                fun get(idx: Int): String? = if (idx >= 0) c.getString(idx) else null
                val title = get(c.getColumnIndex(MediaStore.Audio.Media.TITLE))
                val artist = get(c.getColumnIndex(MediaStore.Audio.Media.ARTIST))
                val album = get(c.getColumnIndex(MediaStore.Audio.Media.ALBUM))
                val displayName = get(c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME))
                MediaStoreMeta(title = title, artist = artist, album = album, displayName = displayName)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildRichMediaItem(uri: Uri): MediaItem {
        // Prefer MediaStore fields for content:// URIs (Bluetooth/car head units often rely on these)
        val ms = queryMediaStoreMeta(uri)
        var title: String? = ms?.title
        var artist: String? = ms?.artist
        var album: String? = ms?.album
        var artData: ByteArray? = null
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, uri)
            // Only override if MediaStore didn't provide values
            if (title.isNullOrBlank()) title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            if (artist.isNullOrBlank()) artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            if (album.isNullOrBlank()) album = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
            artData = mmr.embeddedPicture
        } catch (_: Exception) { }
        finally { try { mmr.release() } catch (_: Exception) { } }

        val displayTitle = when {
            !title.isNullOrBlank() -> title
            !ms?.displayName.isNullOrBlank() -> ms?.displayName
            else -> uri.lastPathSegment ?: "Audio"
        }
        val mdBuilder = MediaMetadata.Builder()
            .setTitle(displayTitle)
            .setArtist(artist)
            .setAlbumTitle(album)
        if (artData != null) mdBuilder.setArtworkData(artData, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        return MediaItem.Builder().setUri(uri).setMediaMetadata(mdBuilder.build()).build()
    }

    data class PlayerState(
        val isPlaying: Boolean = false,
        val isLoading: Boolean = false,
        val currentFilePath: String? = null,
        val error: String? = null,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        val artworkData: ByteArray? = null,
        val audioSessionId: Int = 0
    )

    sealed class PlayerEvent {
        data class TrackEnded(
            val finishedPath: String?,
            val autoAdvanced: Boolean
        ) : PlayerEvent()
        object AutoClosed : PlayerEvent()
    }

    private fun ensureRichMetadataForCurrent() {
        val player = exoPlayer ?: return
        val cur = player.currentMediaItem ?: return
        val hasArt = cur.mediaMetadata.artworkData != null
        val hasArtist = cur.mediaMetadata.artist != null
        if (hasArt && hasArtist) return
        val uri = cur.localConfiguration?.uri ?: return
        enrichCurrentMetadataAsync(uri)
    }

    /** Query MediaStore and embedded artwork off the UI thread, then enrich the still-current item. */
    private fun enrichCurrentMetadataAsync(expectedUri: Uri? = null) {
        val player = exoPlayer ?: return
        val item = player.currentMediaItem ?: return
        val uri = expectedUri ?: item.localConfiguration?.uri ?: return
        val expectedPath = uri.toString()
        if (item.localConfiguration?.uri?.toString() != expectedPath) return
        metadataJob?.cancel()
        metadataJob = scope.launch {
            val richItem = try {
                withContext(Dispatchers.IO) { buildRichMediaItem(uri) }
            } catch (_: Exception) {
                return@launch
            }
            val activePlayer = exoPlayer ?: return@launch
            val activeItem = activePlayer.currentMediaItem ?: return@launch
            if (activeItem.localConfiguration?.uri?.toString() == expectedPath) {
                val index = activePlayer.currentMediaItemIndex
                if (index >= 0) {
                    try { activePlayer.replaceMediaItem(index, richItem) } catch (_: Exception) { }
                }
            }
        }
    }

    private fun startPlaybackServiceIfNeeded() {
        try {
            val intent = Intent(context, PlaybackForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (_: Exception) { }
    }

    private fun stopPlaybackService() {
        try {
            val intent = Intent(context, PlaybackForegroundService::class.java)
            context.stopService(intent)
        } catch (_: Exception) { }
    }
}
