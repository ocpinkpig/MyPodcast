package com.example.mypodcast.data.repository

import com.example.mypodcast.data.local.dao.EpisodeDao
import com.example.mypodcast.data.local.dao.PodcastDao
import com.example.mypodcast.data.local.dao.TopShowRow
import com.example.mypodcast.data.local.entity.EpisodeEntity
import com.example.mypodcast.data.remote.api.PodcastApiService
import com.example.mypodcast.data.remote.api.dto.ItunesEpisode
import com.example.mypodcast.data.remote.rss.FeedUnavailableException
import com.example.mypodcast.data.remote.rss.RssParser
import com.example.mypodcast.data.remote.rss.model.RssEpisode
import com.example.mypodcast.domain.model.Episode
import com.example.mypodcast.domain.model.Podcast
import com.example.mypodcast.domain.model.TopShow
import com.example.mypodcast.domain.repository.EpisodeRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.time.Instant
import javax.inject.Inject

class EpisodeRepositoryImpl @Inject constructor(
    private val rssParser: RssParser,
    private val api: PodcastApiService,
    private val episodeDao: EpisodeDao,
    private val podcastDao: PodcastDao
) : EpisodeRepository {

    override suspend fun fetchEpisodesForPodcast(podcastId: Long, feedUrl: String): List<Episode> {
        val feed = try {
            rssParser.parse(feedUrl)
        } catch (e: FeedUnavailableException) {
            return fetchEpisodesFromApple(podcastId, feedError = e)
        }
        val parsed = feed.episodes.map { it.toEntity(podcastId) }

        // Preserve any saved progress before upsert — RSS doesn't carry it.
        val priorByGuid = episodeDao.getByGuids(parsed.map { it.guid }).associateBy { it.guid }
        val merged = parsed.map { e ->
            val prior = priorByGuid[e.guid]
            if (prior == null) e
            else e.copy(
                playbackPosition = prior.playbackPosition,
                isPlayed = prior.isPlayed,
                isFavorite = prior.isFavorite,
                lastPlayedAt = prior.lastPlayedAt
            )
        }
        episodeDao.upsertAll(merged)

        // Backfill channel-level metadata the iTunes Search API doesn't return:
        // <description> / <itunes:summary>, and <language> (used to pick the
        // on-device transcription locale).
        val feedDescription = feed.description?.takeIf { it.isNotBlank() }
        val feedLanguage = feed.language?.takeIf { it.isNotBlank() }
        val existingPodcast = podcastDao.getById(podcastId)
        if (existingPodcast != null) {
            val updated = existingPodcast.copy(
                description = feedDescription
                    ?.takeIf { existingPodcast.description.isNullOrBlank() }
                    ?: existingPodcast.description,
                language = feedLanguage ?: existingPodcast.language
            )
            if (updated != existingPodcast) podcastDao.upsert(updated)
        }

        val podcastArtwork = existingPodcast?.artworkUrl
        return merged.map { it.toDomain(podcastArtwork) }
    }

    /**
     * Fallback for shows whose host refuses our requests: Apple's directory lists
     * the same episodes under the same guids.
     *
     * Only adds episodes we don't have. Apple's rows lack transcripts, file sizes
     * and rich show notes, so they must not replace ones that came from the feed.
     * When the feed works again, its upsert replaces the rows added here.
     *
     * @throws FeedUnavailableException [feedError], if Apple can't help either.
     */
    private suspend fun fetchEpisodesFromApple(
        podcastId: Long,
        feedError: FeedUnavailableException
    ): List<Episode> {
        val episodes = try {
            api.lookupEpisodes(podcastId).results.mapNotNull { it.toEntityOrNull(podcastId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            feedError.addSuppressed(e)
            throw feedError
        }
        if (episodes.isEmpty()) throw feedError

        episodeDao.insertAllIgnore(episodes)
        val podcastArtwork = podcastDao.getById(podcastId)?.artworkUrl
        return episodeDao.getByGuids(episodes.map { it.guid }).map { it.toDomain(podcastArtwork) }
    }

    override fun observeEpisodesForPodcast(podcastId: Long): Flow<List<Episode>> {
        val podcastArtworkFlow = podcastDao.observeByIds(listOf(podcastId))
            .map { it.firstOrNull()?.artworkUrl }
        return episodeDao.observeByPodcast(podcastId).combine(podcastArtworkFlow) { entities, artwork ->
            entities.map { it.toDomain(artwork) }
        }
    }

    override suspend fun getEpisode(guid: String): Episode? {
        val entity = episodeDao.getByGuid(guid) ?: return null
        val podcastArtwork = podcastDao.getById(entity.podcastId)?.artworkUrl
        return entity.toDomain(podcastArtwork)
    }

    override suspend fun getLastUnfinishedPlayback(): Episode? {
        val entity = episodeDao.getLastPlayback() ?: return null
        if (entity.isPlayed) return null
        val podcastArtwork = podcastDao.getById(entity.podcastId)?.artworkUrl
        return entity.toDomain(podcastArtwork)
    }

    override suspend fun updateProgress(guid: String, positionMs: Long, isPlayed: Boolean) =
        episodeDao.updateProgress(guid, positionMs, isPlayed)

    override suspend fun updateFavorite(guid: String, isFavorite: Boolean) =
        episodeDao.updateFavorite(guid, isFavorite)

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeFavoriteEpisodes(): Flow<List<Episode>> =
        episodeDao.observeFavorites().withPodcastArtwork()

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeHistoryEpisodes(): Flow<List<Episode>> =
        episodeDao.observeHistory().withPodcastArtwork()

    override suspend fun touchLastPlayed(guid: String, ts: Long) =
        episodeDao.touchLastPlayed(guid, ts)

    override fun observeNewEpisodeCounts(threshold: Long): Flow<Map<Long, Int>> =
        episodeDao.observeNewEpisodeCounts(threshold).map { rows ->
            rows.associate { it.podcastId to it.count }
        }

    override fun observeTopShows(limit: Int): Flow<List<TopShow>> =
        episodeDao.observeTopShows(limit).map { rows ->
            rows.map { it.toDomain() }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun Flow<List<EpisodeEntity>>.withPodcastArtwork(): Flow<List<Episode>> =
        flatMapLatest { entities ->
            val podcastIds = entities.map { it.podcastId }.distinct()
            if (podcastIds.isEmpty()) {
                flowOf(emptyList())
            } else {
                podcastDao.observeByIds(podcastIds).map { podcasts ->
                    val artworkById = podcasts.associate { it.id to it.artworkUrl }
                    entities.map { it.toDomain(artworkById[it.podcastId]) }
                }
            }
        }

    private fun RssEpisode.toEntity(podcastId: Long) = EpisodeEntity(
        guid = guid,
        podcastId = podcastId,
        title = title,
        description = description,
        audioUrl = audioUrl,
        artworkUrl = artworkUrl,
        publishedAt = publishedAt,
        durationSeconds = durationSeconds,
        fileSizeBytes = fileSizeBytes,
        transcriptUrl = transcriptUrl,
        transcriptType = transcriptType
    )

    private fun ItunesEpisode.toEntityOrNull(podcastId: Long): EpisodeEntity? {
        if (wrapperType != "podcastEpisode") return null
        val audioUrl = episodeUrl?.takeIf { it.isNotBlank() } ?: return null
        return EpisodeEntity(
            guid = episodeGuid?.takeIf { it.isNotBlank() } ?: audioUrl,
            podcastId = podcastId,
            title = trackName.orEmpty(),
            description = description?.takeIf { it.isNotBlank() }?.plainTextToHtml(),
            audioUrl = audioUrl,
            artworkUrl = artworkUrl,
            publishedAt = releaseDate
                ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
                ?: 0L,
            durationSeconds = ((trackTimeMillis ?: 0L) / 1000).toInt(),
            fileSizeBytes = 0L
        )
    }

    /** Show notes are rendered as HTML, which would otherwise collapse line breaks. */
    private fun String.plainTextToHtml(): String =
        replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\n", "<br>")

    private fun EpisodeEntity.toDomain(podcastArtworkFallback: String?) = Episode(
        guid = guid,
        podcastId = podcastId,
        title = title,
        description = description,
        audioUrl = audioUrl,
        artworkUrl = artworkUrl?.takeIf { it.isNotBlank() } ?: podcastArtworkFallback,
        publishedAt = publishedAt,
        durationSeconds = durationSeconds,
        fileSizeBytes = fileSizeBytes,
        playbackPosition = playbackPosition,
        isPlayed = isPlayed,
        isFavorite = isFavorite,
        transcriptUrl = transcriptUrl,
        transcriptType = transcriptType
    )

    private fun TopShowRow.toDomain() = TopShow(
        podcast = Podcast(
            id = id,
            title = title,
            artworkUrl = artworkUrl,
            artistName = artistName,
            feedUrl = feedUrl,
            description = description,
            genres = genres.split(",").filter { it.isNotBlank() },
            episodeCount = episodeCount
        ),
        playedEpisodeCount = playedEpisodeCount,
        latestPlayedAt = latestPlayedAt
    )
}
