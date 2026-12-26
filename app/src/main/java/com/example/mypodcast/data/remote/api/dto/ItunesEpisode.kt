package com.example.mypodcast.data.remote.api.dto

import com.google.gson.annotations.SerializedName

data class ItunesEpisodeResponse(
    val results: List<ItunesEpisode>
)

/**
 * One row of an episode lookup. The first row describes the show itself, so
 * every field is nullable and callers must check [wrapperType].
 */
data class ItunesEpisode(
    val wrapperType: String? = null,
    val episodeGuid: String? = null,
    val episodeUrl: String? = null,
    val trackName: String? = null,
    val description: String? = null,
    val releaseDate: String? = null,
    val trackTimeMillis: Long? = null,
    @SerializedName("artworkUrl600") val artworkUrl: String? = null
)
