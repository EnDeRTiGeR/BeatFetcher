package com.example.youtubetomp3.data

data class SavedPlaylist(
    val name: String,
    /** Ordered MediaStore content URIs captured from the player's current shuffle order. */
    val songs: List<String>
)
