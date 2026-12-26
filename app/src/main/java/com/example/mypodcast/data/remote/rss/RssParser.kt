package com.example.mypodcast.data.remote.rss

import android.util.Xml
import com.example.mypodcast.data.remote.rss.model.RssFeed
import com.example.mypodcast.data.remote.rss.model.RssEpisode
import com.example.mypodcast.data.remote.transcript.TranscriptRef
import com.example.mypodcast.data.remote.transcript.selectBestTranscript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.text.SimpleDateFormat
import java.util.Locale
import javax.inject.Inject

class RssParser @Inject constructor(private val okHttpClient: OkHttpClient) {

    private val dateFormats = listOf(
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.ENGLISH),
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.ENGLISH),
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.ENGLISH)
    )

    /**
     * @throws FeedUnavailableException if the URL answers with something other than a feed.
     * The status code alone can't tell: some hosts redirect blocked clients to an HTML
     * error page that is itself served with a 200, so the root element is checked too.
     */
    suspend fun parse(feedUrl: String): RssFeed = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(feedUrl).build()
        val responseBody = okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw FeedUnavailableException("Feed returned HTTP ${response.code}")
            }
            response.body?.string() ?: ""
        }

        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(responseBody.reader())

        var feedTitle = ""
        var feedImage: String? = null
        var feedLanguage: String? = null
        val feedDescriptionBuf = StringBuilder()
        val feedItunesSummaryBuf = StringBuilder()
        val episodes = mutableListOf<RssEpisode>()

        var seenFeedRoot = false
        var inItem = false
        var inImage = false
        var currentTag: String? = null

        var guid = ""
        var title = ""
        val descriptionBuf = StringBuilder()
        val contentEncodedBuf = StringBuilder()
        val itunesSummaryBuf = StringBuilder()
        var audioUrl = ""
        var artworkUrl: String? = null
        var publishedAt = 0L
        var durationSeconds = 0
        var fileSizeBytes = 0L
        val transcriptRefs = mutableListOf<TranscriptRef>()

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name
                    if (!seenFeedRoot) {
                        if (tag !in FEED_ROOT_TAGS) {
                            throw FeedUnavailableException("Expected a feed but got <$tag>")
                        }
                        seenFeedRoot = true
                    }
                    currentTag = tag
                    when {
                        tag == "item" -> {
                            inItem = true
                            guid = ""; title = ""
                            descriptionBuf.clear(); contentEncodedBuf.clear(); itunesSummaryBuf.clear()
                            audioUrl = ""; artworkUrl = null
                            publishedAt = 0L; durationSeconds = 0; fileSizeBytes = 0L
                            transcriptRefs.clear()
                        }
                        tag == "podcast:transcript" && inItem -> {
                            val url = parser.getAttributeValue(null, "url")
                            if (!url.isNullOrBlank()) {
                                transcriptRefs.add(
                                    TranscriptRef(
                                        url = url,
                                        type = parser.getAttributeValue(null, "type"),
                                        language = parser.getAttributeValue(null, "language")
                                    )
                                )
                            }
                        }
                        tag == "image" && !inItem -> inImage = true
                        tag == "enclosure" && inItem -> {
                            audioUrl = parser.getAttributeValue(null, "url") ?: ""
                            fileSizeBytes = parser.getAttributeValue(null, "length")?.toLongOrNull() ?: 0L
                        }
                        tag == "itunes:image" -> {
                            val href = parser.getAttributeValue(null, "href")
                            if (href != null) {
                                if (inItem) artworkUrl = href else feedImage = href
                            }
                        }
                    }
                }

                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    val raw = parser.text ?: ""
                    if (raw.isEmpty()) {
                        // skip
                    } else {
                        val trimmed = raw.trim()
                        when (currentTag) {
                            "title" -> if (trimmed.isNotEmpty()) when {
                                inItem -> if (title.isEmpty()) title = trimmed
                                inImage -> { /* skip image title */ }
                                else -> if (feedTitle.isEmpty()) feedTitle = trimmed
                            }
                            "guid" -> if (inItem && trimmed.isNotEmpty()) guid = trimmed
                            "description" -> if (inItem) descriptionBuf.append(raw) else if (!inImage) feedDescriptionBuf.append(raw)
                            "content:encoded" -> if (inItem) contentEncodedBuf.append(raw)
                            "itunes:summary" -> if (inItem) itunesSummaryBuf.append(raw) else feedItunesSummaryBuf.append(raw)
                            "pubDate" -> if (inItem && trimmed.isNotEmpty()) publishedAt = parseDate(trimmed)
                            "itunes:duration" -> if (inItem && trimmed.isNotEmpty()) durationSeconds = parseDuration(trimmed)
                            "url" -> if (inImage && trimmed.isNotEmpty()) feedImage = trimmed
                            "language" -> if (!inItem && trimmed.isNotEmpty() && feedLanguage == null) {
                                feedLanguage = trimmed
                            }
                        }
                    }
                }

                XmlPullParser.END_TAG -> {
                    val tag = parser.name
                    when {
                        tag == "item" -> {
                            if (audioUrl.isNotBlank()) {
                                val description = sequenceOf(
                                    contentEncodedBuf.toString().trim(),
                                    descriptionBuf.toString().trim(),
                                    itunesSummaryBuf.toString().trim()
                                ).firstOrNull { it.isNotEmpty() }
                                val transcript = selectBestTranscript(transcriptRefs)
                                episodes.add(
                                    RssEpisode(
                                        guid = guid.ifBlank { audioUrl },
                                        title = title,
                                        description = description,
                                        audioUrl = audioUrl,
                                        artworkUrl = artworkUrl,
                                        publishedAt = publishedAt,
                                        durationSeconds = durationSeconds,
                                        fileSizeBytes = fileSizeBytes,
                                        transcriptUrl = transcript?.url,
                                        transcriptType = transcript?.type
                                    )
                                )
                            }
                            inItem = false
                        }
                        tag == "image" && !inItem -> inImage = false
                    }
                    currentTag = null
                }
            }

            eventType = try {
                parser.next()
            } catch (e: XmlPullParserException) {
                // Markup that breaks before any root element was never a feed.
                if (seenFeedRoot) throw e
                throw FeedUnavailableException("Response is not a feed", e)
            }
        }
        if (!seenFeedRoot) throw FeedUnavailableException("Feed response was empty")

        val feedDescription = sequenceOf(
            feedDescriptionBuf.toString().trim(),
            feedItunesSummaryBuf.toString().trim()
        ).firstOrNull { it.isNotEmpty() }

        RssFeed(
            title = feedTitle,
            imageUrl = feedImage,
            description = feedDescription,
            language = feedLanguage,
            episodes = episodes
        )
    }

    private fun parseDate(raw: String): Long {
        for (fmt in dateFormats) {
            try { return fmt.parse(raw)?.time ?: 0L } catch (_: Exception) {}
        }
        return 0L
    }

    private fun parseDuration(raw: String): Int {
        val parts = raw.split(":").map { it.toIntOrNull() ?: 0 }
        return when (parts.size) {
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            2 -> parts[0] * 60 + parts[1]
            1 -> parts[0]
            else -> 0
        }
    }

    private companion object {
        val FEED_ROOT_TAGS = setOf("rss", "feed", "rdf:RDF")
    }
}
