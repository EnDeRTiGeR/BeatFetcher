package com.example.youtubetomp3.ui

import com.example.youtubetomp3.data.DownloadItem
import com.example.youtubetomp3.data.LibrarySong
import com.example.youtubetomp3.data.SavedPlaylist

data class DownloadQueueCardState(
    val id: String,
    val title: String,
    val thumbnailUrl: String?,
    val stage: String,
    val progress: Float,
    val durationMs: Long?
)

data class MainUiState(
    val isLoading: Boolean = false,
    val downloads: List<DownloadItem> = emptyList(),
    val error: String? = null,
    val currentDownloadProgress: Float = 0f,
    val currentProgressLabel: String = "",
    val progressIndeterminate: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    val showByteProgress: Boolean = false,
    val isPlaying: Boolean = false,
    val currentlyPlayingPath: String? = null,
    val playbackPositionMs: Long = 0L,
    val playbackDurationMs: Long = 0L,
    val artworkData: ByteArray? = null,
    val audioSessionId: Int = 0,
    val currentVideoId: String? = null,
    val shuffleEnabled: Boolean = false,
    val repeatOne: Boolean = false,
    val isSavedPlaylistPlaying: Boolean = false,
    /** Songs explicitly added by the user via Add to Queue / Play Next. */
    val userQueue: List<String> = emptyList(),
    /** When true, after the user queue finishes BeatFetchr starts an auto recommendation queue. */
    val autoQueueEnabled: Boolean = true,
    val librarySongs: List<LibrarySong> = emptyList(),
    val otherAudioSongs: List<LibrarySong> = emptyList(),
    val savedPlaylists: List<SavedPlaylist> = emptyList(),
    val activeDownloads: Int = 0,
    val downloadQueueCards: List<DownloadQueueCardState> = emptyList(),
    val libraryLoading: Boolean = false,
    val libraryError: String? = null
)
