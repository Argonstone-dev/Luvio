package com.argon.luvio

import com.argon.luvio.data.sources.MonochromeSource
import com.argon.luvio.data.sources.SourceConfig
import com.argon.luvio.data.sources.SourceKind
import com.argon.luvio.data.sources.StreamRequest
import com.argon.luvio.data.sources.SourceRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MonochromeSourceTest {

    private lateinit var server: MockWebServer
    private val seen = mutableListOf<RecordedRequest>()
    private var firstAudioUnavailable = false

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(seen) { seen += request }
                return when {
                    request.requestUrl?.encodedPath == "/catalog/search/tracks" ->
                        json("""{"tracks":[{"trackId":"x:track_1","title":"Test song","artistNames":["Artist"],"duration":120000}]}""")
                    request.requestUrl?.encodedPath?.startsWith("/v2/play/") == true -> {
                        val retry = request.requestUrl?.queryParameter("failed") == "rid-1"
                        json("""{"url":"/a/${if (retry) "good" else "first"}","rid":"${if (retry) "rid-2" else "rid-1"}"}""")
                    }
                    request.requestUrl?.encodedPath == "/a/first" && firstAudioUnavailable ->
                        MockResponse().setResponseCode(410)
                    request.requestUrl?.encodedPath?.startsWith("/a/") == true ->
                        MockResponse()
                            .setResponseCode(206)
                            .setHeader("Content-Range", "bytes 0-41/1000")
                            .setHeader("Content-Type", "audio/flac")
                            .setBody(Buffer().write(FLAC_HEAD))
                    request.requestUrl?.encodedPath?.startsWith("/v2/report/") == true ->
                        MockResponse().setResponseCode(204)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `search uses conductor catalogue and accepts colon-bearing ids`() = runBlocking {
        val source = source()

        val songs = source.search("Test song Artist", 10, false, null, null)

        assertEquals(1, songs.size)
        assertEquals("Test song", songs.single().title)
        assertEquals(
            source.configId to "x:track_1",
            SourceRegistry.parseTrackKey(songs.single().videoId),
        )
        val request = seen.single()
        assertEquals("/catalog/search/tracks", request.requestUrl?.encodedPath)
        assertEquals("Test song Artist", request.requestUrl?.queryParameter("q"))
        assertEquals("15", request.requestUrl?.queryParameter("limit"))
        assertTrue(request.getHeader("User-Agent").orEmpty().startsWith("Luvio/"))
    }

    @Test
    fun `play retries another node with failed rid and reports both outcomes`() = runBlocking {
        firstAudioUnavailable = true
        val source = source()

        val stream = source.stream("x:track_1", StreamRequest.Lossless)

        assertNotNull(stream)
        assertTrue(stream!!.url.startsWith(server.url("/a/good").toString()))
        assertTrue(stream.headers["User-Agent"].orEmpty().startsWith("Luvio/"))
        val playRequests = seen.filter { it.requestUrl?.encodedPath?.startsWith("/v2/play/") == true }
        assertEquals(2, playRequests.size)
        assertEquals("x:track_1", playRequests.first().requestUrl?.encodedPath?.substringAfterLast('/')?.let {
            java.net.URLDecoder.decode(it, Charsets.UTF_8.name())
        })
        assertEquals("rid-1", playRequests.last().requestUrl?.queryParameter("failed"))
        assertEquals("lossless", playRequests.last().requestUrl?.queryParameter("q"))

        val reports = seen.filter { it.requestUrl?.encodedPath?.startsWith("/v2/report/") == true }
        assertEquals(2, reports.size)
        assertTrue(reports.first().body.readUtf8().contains("\"ok\":false"))
        assertTrue(reports.last().body.readUtf8().contains("\"lossless\":true"))
        assertFalse(seen.any { it.requestUrl?.encodedPath?.startsWith("/track/") == true })
    }

    private fun source() = MonochromeSource(
        SourceConfig(
            kind = SourceKind.MONOCHROME,
            baseUrl = server.url("/").toString().trimEnd('/'),
        ),
    )

    private fun json(body: String) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private companion object {
        val FLAC_HEAD = byteArrayOf(
            0x66, 0x4c, 0x61, 0x43, 0x00, 0x00, 0x00, 0x22, 0x04, 0x80.toByte(),
            0x04, 0x80.toByte(), 0x00, 0x00, 0x0e, 0x00, 0x11, 0x2d, 0x0a,
            0xc4.toByte(), 0x42, 0xf0.toByte(), 0x00, 0x74, 0xf3.toByte(), 0xbf.toByte(),
            0xdc.toByte(), 0xee.toByte(), 0xc0.toByte(), 0x89.toByte(), 0xf2.toByte(),
            0x89.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        )
    }
}
