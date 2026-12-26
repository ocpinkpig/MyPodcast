package com.example.mypodcast.data.repository

import androidx.room.Room
import com.example.mypodcast.data.local.AppDatabase
import com.example.mypodcast.data.local.entity.EpisodeEntity
import com.example.mypodcast.data.local.entity.PodcastEntity
import com.example.mypodcast.data.remote.api.PodcastApiService
import com.example.mypodcast.data.remote.api.dto.ItunesEpisode
import com.example.mypodcast.data.remote.api.dto.ItunesEpisodeResponse
import com.example.mypodcast.data.remote.api.dto.ItunesSearchResponse
import com.example.mypodcast.data.remote.rss.FeedUnavailableException
import com.example.mypodcast.data.remote.rss.RssParser
import com.example.mypodcast.data.remote.rss.cannedClient
import com.example.mypodcast.data.remote.rss.rss
import junit.framework.TestCase.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EpisodeRepositoryImplTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: EpisodeRepositoryImpl
    private val api = FakeEpisodeLookupApi()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            AppDatabase::class.java
        )
            .allowMainThreadQueries()
            .build()
        repository = repositoryServing(BLOCKED_PAGE)
    }

    private fun repositoryServing(feedBody: String) = EpisodeRepositoryImpl(
        rssParser = RssParser(cannedClient(body = feedBody)),
        api = api,
        episodeDao = db.episodeDao(),
        podcastDao = db.podcastDao()
    )

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun observeTopShows_mapsPodcastAndStatsFromDaoRows() = runTest {
        db.podcastDao().upsert(
            PodcastEntity(
                id = 1L,
                title = "Top Podcast",
                artworkUrl = "https://example.com/art.jpg",
                artistName = "Host",
                feedUrl = "https://example.com/feed.xml",
                description = "Description",
                genres = "Technology,News",
                episodeCount = 10
            )
        )
        db.episodeDao().upsertAll(
            listOf(
                episode("first", lastPlayedAt = 1_000L),
                episode("second", lastPlayedAt = 5_000L)
            )
        )

        val topShows = repository.observeTopShows(limit = 10).first()

        assertEquals(1, topShows.size)
        assertEquals("Top Podcast", topShows.single().podcast.title)
        assertEquals(listOf("Technology", "News"), topShows.single().podcast.genres)
        assertEquals(2, topShows.single().playedEpisodeCount)
        assertEquals(5_000L, topShows.single().latestPlayedAt)
    }

    @Test
    fun fetchEpisodes_addsMissingEpisodesFromAppleWhenFeedIsBlocked() = runTest {
        db.podcastDao().upsert(podcast())
        api.episodes = listOf(
            // Apple's first row describes the show, not an episode.
            ItunesEpisode(wrapperType = "track", trackName = "Show"),
            appleEpisode("new").copy(
                trackName = "New episode",
                releaseDate = "2026-12-23T16:34:59Z",
                trackTimeMillis = 4_350_000L,
                artworkUrl = "https://example.com/new.jpg"
            )
        )

        val returned = repository.fetchEpisodesForPodcast(1L, "https://example.com/feed.xml")

        val stored = db.episodeDao().observeByPodcast(1L).first().single()
        assertEquals("new", stored.guid)
        assertEquals("New episode", stored.title)
        assertEquals("https://example.com/new.m4a", stored.audioUrl)
        assertEquals("https://example.com/new.jpg", stored.artworkUrl)
        assertEquals(1_798_043_699_000L, stored.publishedAt)
        assertEquals(4_350, stored.durationSeconds)
        assertEquals(listOf("new"), returned.map { it.guid })
    }

    @Test
    fun fetchEpisodes_convertsApplePlainTextNotesToHtml() = runTest {
        db.podcastDao().upsert(podcast())
        api.episodes = listOf(appleEpisode("new").copy(description = "00:10 Q&A\n<intro>"))

        repository.fetchEpisodesForPodcast(1L, "https://example.com/feed.xml")

        assertEquals("00:10 Q&amp;A<br>&lt;intro&gt;", db.episodeDao().getByGuid("new")?.description)
    }

    @Test
    fun fetchEpisodes_appleFallbackLeavesExistingEpisodesUntouched() = runTest {
        db.podcastDao().upsert(podcast())
        val existing = episode("known", lastPlayedAt = 5_000L).copy(
            description = "<p>Rich notes</p>",
            playbackPosition = 1_234L,
            transcriptUrl = "https://example.com/known.vtt"
        )
        db.episodeDao().upsertAll(listOf(existing))
        api.episodes = listOf(appleEpisode("known"), appleEpisode("new"))

        repository.fetchEpisodesForPodcast(1L, "https://example.com/feed.xml")

        assertEquals(existing, db.episodeDao().getByGuid("known"))
        assertEquals(2, db.episodeDao().observeByPodcast(1L).first().size)
    }

    @Test
    fun fetchEpisodes_doesNotAskAppleWhenFeedWorks() = runTest {
        db.podcastDao().upsert(podcast())

        repositoryServing(rss("a")).fetchEpisodesForPodcast(1L, "https://example.com/feed.xml")

        assertEquals(0, api.lookupCalls)
        assertEquals("RSS a", db.episodeDao().getByGuid("a")?.title)
    }

    @Test
    fun fetchEpisodes_reportsBlockedFeedWhenAppleHasNoEpisodes() {
        api.episodes = listOf(ItunesEpisode(wrapperType = "track", trackName = "Show"))

        assertThrows(FeedUnavailableException::class.java) {
            runTest { repository.fetchEpisodesForPodcast(1L, "https://example.com/feed.xml") }
        }
        assertEquals(1, api.lookupCalls)
    }

    @Test
    fun fetchEpisodes_reportsBlockedFeedWhenAppleLookupFails() {
        api.failure = IOException("offline")

        assertThrows(FeedUnavailableException::class.java) {
            runTest { repository.fetchEpisodesForPodcast(1L, "https://example.com/feed.xml") }
        }
        assertEquals(1, api.lookupCalls)
    }

    private fun podcast() = PodcastEntity(
        id = 1L,
        title = "Show",
        artworkUrl = "https://example.com/art.jpg",
        artistName = "Host",
        feedUrl = "https://example.com/feed.xml",
        description = null,
        genres = "",
        episodeCount = 0
    )

    private fun appleEpisode(guid: String) = ItunesEpisode(
        wrapperType = "podcastEpisode",
        episodeGuid = guid,
        episodeUrl = "https://example.com/$guid.m4a",
        trackName = "Apple $guid"
    )

    private fun episode(
        guid: String,
        lastPlayedAt: Long
    ) = EpisodeEntity(
        guid = guid,
        podcastId = 1L,
        title = "Episode $guid",
        description = null,
        audioUrl = "https://example.com/$guid.mp3",
        artworkUrl = null,
        publishedAt = 0L,
        durationSeconds = 60,
        fileSizeBytes = 1_024L,
        lastPlayedAt = lastPlayedAt
    )
}

private const val BLOCKED_PAGE = "<!doctype html>\n<html><body>403</body></html>"

private class FakeEpisodeLookupApi : PodcastApiService {
    var episodes: List<ItunesEpisode> = emptyList()
    var failure: IOException? = null
    var lookupCalls = 0

    override suspend fun lookupEpisodes(
        podcastId: Long,
        media: String,
        entity: String,
        limit: Int
    ): ItunesEpisodeResponse {
        lookupCalls += 1
        failure?.let { throw it }
        return ItunesEpisodeResponse(episodes)
    }

    override suspend fun search(term: String, media: String, limit: Int): ItunesSearchResponse =
        throw UnsupportedOperationException("Not used in these tests")

    override suspend fun lookup(id: Long): ItunesSearchResponse =
        throw UnsupportedOperationException("Not used in these tests")

    override suspend fun searchByCategory(
        category: String,
        media: String,
        entity: String,
        limit: Int
    ): ItunesSearchResponse = throw UnsupportedOperationException("Not used in these tests")
}
