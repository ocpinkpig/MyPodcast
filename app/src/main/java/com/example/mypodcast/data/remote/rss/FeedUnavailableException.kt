package com.example.mypodcast.data.remote.rss

import java.io.IOException

/** The feed URL answered, but not with a podcast feed (blocked, removed, or an error page). */
class FeedUnavailableException(message: String, cause: Throwable? = null) : IOException(message, cause)
