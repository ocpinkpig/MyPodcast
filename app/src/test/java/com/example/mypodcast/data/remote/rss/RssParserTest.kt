package com.example.mypodcast.data.remote.rss

import junit.framework.TestCase.assertEquals
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RssParserTest {
    @Test
    fun parse_readsEpisodesFromAnRssFeed() = runTest {
        val feed = RssParser(cannedClient(body = rss("a", "b"))).parse(FEED_URL)

        assertEquals(listOf("a", "b"), feed.episodes.map { it.guid })
    }

    @Test
    fun parse_reportsUnavailableWhenAnErrorPageIsServedWithStatus200() = assertUnavailable(
        body = "<!doctype html>\n<html><head><title>403</title></head><body>Blocked</body></html>"
    )

    @Test
    fun parse_reportsUnavailableForWellFormedNonFeedMarkup() = assertUnavailable(
        body = "<html><head><title>403</title></head><body>Blocked</body></html>"
    )

    @Test
    fun parse_reportsUnavailableForAnEmptyBody() = assertUnavailable(body = "")

    @Test
    fun parse_reportsUnavailableForAnHttpError() = assertUnavailable(code = 403, body = rss("a"))

    private fun assertUnavailable(code: Int = 200, body: String) {
        assertThrows(FeedUnavailableException::class.java) {
            runTest { RssParser(cannedClient(code, body)).parse(FEED_URL) }
        }
    }

    private companion object {
        const val FEED_URL = "https://example.com/feed.xml"
    }
}
