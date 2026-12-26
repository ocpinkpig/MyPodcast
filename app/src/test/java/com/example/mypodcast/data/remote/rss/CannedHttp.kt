package com.example.mypodcast.data.remote.rss

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** An OkHttpClient that answers every request with the same response, without a network. */
fun cannedClient(code: Int = 200, body: String): OkHttpClient = OkHttpClient.Builder()
    .addInterceptor { chain ->
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("canned")
            .body(body.toResponseBody())
            .build()
    }
    .build()

fun rss(vararg guids: String): String = buildString {
    append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><rss version=\"2.0\"><channel><title>Show</title>")
    guids.forEach { guid ->
        append("<item><guid>$guid</guid><title>RSS $guid</title>")
        append("<enclosure url=\"https://example.com/$guid.mp3\" length=\"10\"/></item>")
    }
    append("</channel></rss>")
}
