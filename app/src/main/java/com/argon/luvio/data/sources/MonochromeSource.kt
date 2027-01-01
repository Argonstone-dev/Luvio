package com.argon.luvio.data.sources

import com.argon.luvio.BuildConfig
import com.argon.luvio.data.Http
import com.argon.luvio.data.TrackLog
import com.argon.luvio.data.model.Song
import com.argon.luvio.data.sources.module.SharedCalls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeUnit

private const val TAG = "Luvio"

/**
 * Lossless FLAC from Monochrome's Conductor v2 API.
 *
 * `/catalog/search/tracks` answers a title-and-artist query and `/v2/play/{id}`
 * hands out a short-lived audio link. The shipped server asks for a session,
 * see [MonochromeSession]. The file's head is read before it is offered, so
 * anything that isn't FLAC is never played under a lossless label.
 *
 * Protocol adapted from Mochy Music's MonochromeModule (GPL-3.0).
 *
 * [SourceConfig.baseUrl] is blank for the shipped instance and falls back to
 * [DEFAULT_BASE]; it exists so a test can point this at a local server.
 */
class MonochromeSource(
    override val config: SourceConfig,
    private val gate: MonochromeGate = MonochromeGate.shared,
    /** What a row with no artist is shown as; the registry passes the app's own words. */
    private val unknownArtist: () -> String = { DEFAULT_UNKNOWN_ARTIST },
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.MONOCHROME
    override val displayName: String get() = config.label.ifBlank { SourceKind.MONOCHROME.label }

    private val base: String get() = config.baseUrl.ifBlank { DEFAULT_BASE }.trimEnd('/')

    /**
     * Where shared calls run — not the caller's scope, for the reason
     * [SharedCalls] gives: the resolver cancels every source still running
     * the moment one answers, and the request it would tear down has usually
     * reached the server already.
     */
    private val calls = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The same query is asked several times per track — the live resolve, the
     * read-ahead before it, a re-open after a seek — and a catalogue's answer
     * does not change in minutes.
     */
    private val searches = SharedCalls<List<MonochromeRow>>(SEARCH_TTL_MS, calls, log = ::logReuse)

    /**
     * What a track id's file turned out to be, kept so a seek or a second look
     * doesn't read its header again. A failure to ask is not kept, see
     * [SharedCalls.get]; a miss (not FLAC) is, but only briefly, because the
     * same endpoint was measured answering AAC for a file it served as FLAC a
     * minute later, and a day of believing it would pin the track to lossy.
     */
    private val probes = SharedCalls<Probe?>(
        ttlMs = PROBE_TTL_MS,
        scope = calls,
        log = ::logReuse,
        isMiss = { it == null },
        missTtlMs = MISS_TTL_MS,
    )

    /**
     * Each row's length, by track id, from the searches that issued the ids.
     * Paired with the file's size it gives the stream's real bitrate — see
     * [bitrateKbps].
     */
    private val durations: MutableMap<String, Int> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Int>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>) = size > MAX_DURATIONS
        },
    )

    private fun logReuse(line: String) = TrackLog.d(TAG, line)

    init {
        // An instance at another address is gated like the shipped one.
        base.toHttpUrlOrNull()?.host?.let(gate::watch)
    }

    override fun isResting(): Boolean = gate.isResting()

    override fun noteTurnedAway() = gate.noteTurnedAway()

    override suspend fun health(): SourceHealth = withContext(Dispatchers.IO) {
        attempt { fetchJson(searchUrl("test", 1), TEST_CHECK_WAIT_MS, force = true) }.fold(
            onSuccess = { SourceHealth.Ok() },
            onFailure = { SourceHealth.Unreachable(it.message ?: it.javaClass.simpleName) },
        )
    }

    /**
     * Rows for [query], as [Song]s tagged with this source's id. [waitForAll]
     * and [request] are moot: one endpoint, and every row is the same tier
     * until its file is opened.
     *
     * Never throws. A server that is down or slow is a source with nothing to
     * offer this time, which is how [SourceResolver] already treats an empty
     * answer.
     */
    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> {
        if (query.isBlank()) return emptyList()
        val url = searchUrl(query, SEARCH_LIMIT) ?: return emptyList()
        // A search for a song the listener is skipping past is not made at all.
                val rows = searches.get(
            key = url,
            describe = { "▶ Monochrome search \"$query\"" },
        ) {
            attempt { rowsOf(fetchJson(url), unknownArtist()) }
        }.getOrElse {
            TrackLog.w(TAG, "Monochrome search failed for \"$query\": ${it.message}")
            return emptyList()
        }
        TrackLog.d(TAG, "  ✓ Monochrome returned ${rows.size} rows for \"$query\"")
        rows.forEach { row -> row.durationSec?.let { durations[row.id] = it } }
        return rows.take(limit).map { it.toSong() }
    }

    /**
     * The FLAC for [trackId], or null when there isn't one to give.
     *
     * Null for a [StreamRequest.Capped] request, which a FLAC cannot honour —
     * though [AudioQuality.permits][com.argon.luvio.data.settings.permits]
     * normally keeps such a request from reaching here at all.
     */
    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        if (request is StreamRequest.Capped) return null
        if (!TRACK_ID.matches(trackId)) {
            TrackLog.w(TAG, "Monochrome: refusing malformed track id '$trackId'")
            return null
        }
                val probe = probes.get(
            key = trackId,
            describe = { "▶ Monochrome probe $trackId" },
        ) {
            attempt { probe(trackId) }
        }.getOrElse {
            TrackLog.w(TAG, "Monochrome: couldn't open $trackId: ${it.message}")
            // Said about the server, so said up: the resolver's next row would
            // only draw the same refusal. See [SourceThrottled].
            return null
        } ?: return null
        val format = StreamFormat(
            codec = "flac",
            // Stated, not guessed: the file's own size over the catalogue's
            // length. A lossless stream with no bitrate shows none at all —
            // see NerdStats.sourceBitrate — and this one has a true figure.
            kbps = bitrateKbps(probe.totalBytes, durations[trackId]),
            sampleRateHz = probe.info?.sampleRateHz,
            bitDepth = probe.info?.bitDepth,
        )
        TrackLog.d(TAG, "  ✓ Monochrome $trackId is ${format.summary}, ${format.kbps ?: "?"} kbps")
        // Played exactly as issued: the link is short-lived and opaque.
        return SourceStream(url = probe.url, format = format, expiresAtMs = probe.expiresAtMs)
    }

    /**
     * A 429 — the server's, or [MonochromeGate]'s on its behalf while the
     * circuit is open. Either way nothing about the track.
     */
    private class Throttled : SourceThrottled("HTTP 429")

    /**
     * Opens at most [MAX_PARALLEL_PROBES] files at once. A song opens up to
     * three candidates and the next track is warmed alongside.
     */
    private val probeGate = Semaphore(MAX_PARALLEL_PROBES)

    /**
     * [probeOnce], asked once. A refusal is not waited out or asked again
     * here: [MonochromeGate] holds every caller back until the server has had
     * time to recover, the live resolve has the next source to fall back to,
     * and [QualityUpgrade][com.argon.luvio.playback.QualityUpgrade] comes
     * back for the lossless copy once the circuit closes.
     */
    private suspend fun probe(trackId: String): Probe? =
        probeGate.withPermit { probeOnce(trackId) }

    /**
     * Asks `/v2/play` for a short-lived audio link and reads the head of the
     * file behind it, reporting how it went and failing over with
     * `failed={rid}`. Null when there's no FLAC to give; throws when the server
     * can't be asked, so that isn't remembered.
     */
    private suspend fun probeOnce(trackId: String): Probe? {
        val gated = needsSession()
        var session = if (gated) checkedSession(CHECK_WAIT_MS) else ""
        var renewed = false
        var failedRid: String? = null
        var attempts = 0
        var failure: String? = null
        var sawNonFlac = false
        while (attempts < MAX_PLAY_ATTEMPTS) {
            val playUrl = "$base/v2/play/${URLEncoder.encode(trackId, "UTF-8")}".toHttpUrlOrNull()
                ?.newBuilder()
                ?.addQueryParameter("q", "lossless")
                ?.apply {
                    failedRid?.let { addQueryParameter("failed", it) }
                    if (session.isNotEmpty()) addQueryParameter("s", session)
                }
                ?.build() ?: throw IOException("Bad Monochrome URL")
            val answer = probeClient.newCall(
                Request.Builder().url(playUrl)
                    .header("Accept", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .build(),
            ).execute().use { response ->
                when {
                    response.code == 401 && gated && !renewed -> null
                    response.code == 404 -> return null
                    response.code == 429 -> throw Throttled()
                    !response.isSuccessful -> throw IOException("HTTP ${response.code}")
                    else -> response.body.string()
                }
            }
            if (answer == null) {
                renewed = true
                MonochromeSession.forget()
                session = checkedSession(CHECK_WAIT_MS)
                continue
            }
            val play = json.decodeFromString<MonochromePlay>(answer)
            val audioUrl = play.url?.let { playUrl.resolve(it) }?.toString()
                ?: throw IOException("Monochrome gave no stream link")
            val startedAt = System.currentTimeMillis()
            val head = attempt { readHead(audioUrl) }
            val elapsed = System.currentTimeMillis() - startedAt
            val probe = head.getOrNull()
            play.rid?.let { report(it, ok = probe != null, ms = elapsed, lossless = probe != null) }
            if (probe != null) return probe.copy(url = audioUrl, expiresAtMs = play.exp?.let { (it - EXPIRY_MARGIN_S) * 1000 })
            head.exceptionOrNull()?.let {
                if (it is Throttled) throw it
                failure = it.message
            } ?: run { sawNonFlac = true }
            failedRid = play.rid ?: break
            attempts++
        }
        if (!sawNonFlac && failure != null) throw IOException(failure)
        TrackLog.w(TAG, "Monochrome: $trackId isn't FLAC; passing")
        return null
    }

    /** The head of the file at [url], or null when it isn't FLAC. */
    private fun readHead(url: String): Probe? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Range", "bytes=0-${HEAD_BYTES - 1}")
            .build()
        probeClient.newCall(request).execute().use { response ->
            if (response.code == 429) throw Throttled()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val source = response.body.source()
            source.request(HEAD_BYTES.toLong())
            val head = source.buffer.readByteArray(minOf(HEAD_BYTES.toLong(), source.buffer.size))
            if (!isFlac(head)) return null
            return Probe(
                info = flacInfo(head),
                totalBytes = totalBytes(response.code, response.header("Content-Range"), response.header("Content-Length")),
            )
        }
    }

    /** Sent off the playback path, so reporting never holds up audio. */
    private fun report(rid: String, ok: Boolean, ms: Long, lossless: Boolean) {
        calls.launch {
            attempt {
                val body = """{"ok":$ok,"ms":$ms,"lossless":$lossless}""".toRequestBody("text/plain".toMediaType())
                val url = "$base/v2/report".toHttpUrlOrNull()?.newBuilder()?.addPathSegment(rid)?.build()
                    ?: return@attempt
                probeClient.newCall(
                    Request.Builder().url(url).header("User-Agent", USER_AGENT).post(body).build(),
                ).execute().close()
            }
        }
    }

    private fun needsSession() = base.toHttpUrlOrNull()?.host == MonochromeGate.DEFAULT_HOST

    private suspend fun checkedSession(waitMs: Long, force: Boolean = false): String =
        MonochromeSession.get(waitMs, force) ?: throw IOException("Monochrome's quick check hasn't passed yet")

    /** What the head of a FLAC said: its STREAMINFO, and the whole file's size. */
    private data class Probe(
        val info: FlacInfo?,
        val totalBytes: Long?,
        val url: String = "",
        val expiresAtMs: Long? = null,
    )

    private suspend fun fetchJson(url: String?, waitMs: Long = CHECK_WAIT_MS, force: Boolean = false): String {
        requireNotNull(url) { "Not a URL Monochrome can be asked at" }
        var session: String? = null
        // Bare first; a 401 earns a session, and a second one a fresh session.
        repeat(3) { attempt ->
            val target = url.toHttpUrlOrNull()!!.newBuilder()
                .apply { session?.takeIf { it.isNotEmpty() }?.let { addQueryParameter("s", it) } }
                .build()
            val request = Request.Builder()
                .url(target)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .build()
            val answer = searchClient.newCall(request).execute().use { response ->
                if (response.code == 401 && needsSession() && attempt < 2) return@use null
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                // Bounded: a body that outgrows the cap is not a search answer.
                val source = response.body.source()
                if (source.request(MAX_JSON_BYTES + 1)) throw IOException("Answer larger than $MAX_JSON_BYTES bytes")
                source.readUtf8()
            }
            if (answer != null) return answer
            if (attempt == 1) MonochromeSession.forget()
            session = checkedSession(waitMs, force)
        }
        throw IOException("HTTP 401")
    }

    private fun searchUrl(query: String, limit: Int): String? =
        "$base/catalog/search/tracks".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("q", query)
            ?.addQueryParameter("limit", limit.toString())
            ?.build()
            ?.toString()

    private fun MonochromeRow.toSong() = Song(
        videoId = SourceRegistry.trackKey(config.id, id),
        title = title,
        artist = artist,
        albumName = album,
        thumbnailUrl = artwork,
        durationText = durationSec?.let { String.format(Locale.ROOT, "%d:%02d", it / 60, it % 60) },
        // Every row is offered as lossless and checked when opened — the
        // search answer says nothing about which file is behind it.
        sourceQuality = ModuleSource.LOSSLESS,
        isExplicit = explicit,
    )

    internal companion object {
        const val DEFAULT_BASE = "https://conductor.monochrome.st"

        /** The artist shown for a row that names none, until the app's own words are known (tests, and before [SourceRegistry.init]). */
        const val DEFAULT_UNKNOWN_ARTIST = "Unknown Artist"

        /** How many rows to ask for: the resolver opens the best three at most. */
        const val SEARCH_LIMIT = 15

        /** `fLaC`, then the STREAMINFO block's header and body. */
        const val HEAD_BYTES = 42

        const val SEARCH_TTL_MS = 10 * 60 * 1000L

        /** Short: a probe holds a link that expires within minutes. */
        const val PROBE_TTL_MS = 2 * 60 * 1000L

        /** How long "not FLAC" is believed; see [probes]. */
        const val MISS_TTL_MS = 5 * 60 * 1000L

        const val MAX_PLAY_ATTEMPTS = 3
        const val CHECK_WAIT_MS = 6_000L
        const val TEST_CHECK_WAIT_MS = 60_000L
        const val EXPIRY_MARGIN_S = 30L

        /** Files opened at once; see [probeGate]. */
        const val MAX_PARALLEL_PROBES = 2

        /** More than a queue's worth of track lengths, so a long session doesn't grow [durations] for ever. */
        const val MAX_DURATIONS = 512

        /** A search answer is kilobytes; this is for the one that isn't. */
        const val MAX_JSON_BYTES = 2L * 1024 * 1024

        private val PLAIN_HTTP = Regex("^http://")

        private val USER_AGENT = "Luvio/v${BuildConfig.VERSION_NAME}"

        /** The ids the catalogue issues, such as `x:CvYk…`. Kept loose, but never a path. */
        private val TRACK_ID = Regex("""[A-Za-z0-9_:-]{1,128}""")

        /**
         * Short, because the live resolve waits on these before audio starts
         * and the next source is always there to fall back to.
         */
        private val searchClient: OkHttpClient by lazy {
            Http.client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
        }
        private val probeClient: OkHttpClient by lazy {
            Http.client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
        }

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            explicitNulls = false
            coerceInputValues = true
        }

        /**
         * The playable rows in a search answer, in the server's order.
         *
         * A row with no id or title can't be matched or opened, and one marked
         * `playable: false` would only be a miss later.
         */
        fun rowsOf(body: String, unknownArtist: String = DEFAULT_UNKNOWN_ARTIST): List<MonochromeRow> =
            json.decodeFromString<MonochromeSearch>(body).tracks.mapNotNull { track ->
                if (track.playable == false) return@mapNotNull null
                val id = (track.trackId ?: track.id)?.takeIf { TRACK_ID.matches(it) } ?: return@mapNotNull null
                val title = track.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                MonochromeRow(
                    id = id,
                    title = title,
                    artist = track.artistNames.filter { it.isNotBlank() }.joinToString(", ")
                        .ifBlank { unknownArtist },
                    album = (track.albumTitle ?: track.releaseTitle)?.takeIf { it.isNotBlank() },
                    // Milliseconds now; seconds in older answers. No track is
                    // under ten seconds long in ms or over ten thousand in s.
                    durationSec = track.duration?.takeIf { it > 0 }
                        ?.let { if (it > 10_000) (it / 1000).toInt() else it.toInt() },
                    artwork = track.artwork?.replace(PLAIN_HTTP, "https://"),
                    explicit = track.explicit,
                )
            }.distinctBy { it.id }

        /**
         * The whole file's size from a probe's answer: the total after the
         * slash of a `206`'s `Content-Range` (`bytes 0-41/51478920`), or a
         * `200`'s `Content-Length` when the server ignored the range. Null
         * when neither says, or the total is the `*` of an unknown length.
         */
        fun totalBytes(code: Int, contentRange: String?, contentLength: String?): Long? {
            val total = if (code == 206) {
                contentRange?.substringAfterLast('/', "")?.trim()?.toLongOrNull()
            } else {
                contentLength?.trim()?.toLongOrNull()
            }
            return total?.takeIf { it > 0 }
        }

        /**
         * The stream's average bitrate, container and all — a FLAC has no
         * other figure to state. Null when either half isn't known.
         */
        fun bitrateKbps(totalBytes: Long?, durationSec: Int?): Int? {
            if (totalBytes == null || durationSec == null || durationSec <= 0) return null
            return (totalBytes * 8 / (durationSec * 1000L)).toInt().takeIf { it > 0 }
        }

        fun isFlac(head: ByteArray): Boolean =
            head.size >= 4 && head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte() &&
                head[2] == 'a'.code.toByte() && head[3] == 'C'.code.toByte()

        /**
         * The bit depth and sample rate from a FLAC's head, or null when the
         * bytes don't hold a readable STREAMINFO.
         *
         * After `fLaC` comes a 4-byte block header (type 0 = STREAMINFO,
         * length 34), then: min/max block size (4 bytes), min/max frame size
         * (6), and then 20 bits of sample rate, 3 of channels − 1 and 5 of
         * bits per sample − 1. Nothing is assumed when they're missing: a
         * format left blank is honest, where a guessed 16/44.1 would be shown
         * to the listener as a fact.
         */
        fun flacInfo(head: ByteArray): FlacInfo? {
            if (!isFlac(head) || head.size < 26) return null
            val b = { i: Int -> head[i].toInt() and 0xff }
            if ((b(4) and 0x7f) != 0) return null
            val rate = (b(18) shl 12) or (b(19) shl 4) or (b(20) shr 4)
            val bits = (((b(20) and 0x01) shl 4) or (b(21) shr 4)) + 1
            if (rate !in 1..655_350 || bits !in 4..32) return null
            // 36 bits of total samples follow; zero means the encoder did not say.
            val totalSamples = ((b(21) and 0x0f).toLong() shl 32) or (b(22).toLong() shl 24) or
                (b(23).toLong() shl 16) or (b(24).toLong() shl 8) or b(25).toLong()
            return FlacInfo(bitDepth = bits, sampleRateHz = rate, totalSamples = totalSamples.takeIf { it > 0 })
        }
    }
}

/**
 * [runCatching] for code that may be cancelled: a cancellation is not a
 * failure to report but the caller going away, and wrapping it would let a
 * cancelled coroutine carry on as if it had merely been refused.
 */
private inline fun <T> attempt(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

/** What a FLAC's STREAMINFO states. */
internal data class FlacInfo(val bitDepth: Int, val sampleRateHz: Int, val totalSamples: Long? = null) {
    /** The file's length to the millisecond, when STREAMINFO counted its samples. */
    val durationMs: Long? get() = totalSamples?.let { it * 1000L / sampleRateHz }
}

/** One search row, reduced to what matching and opening need. */
internal data class MonochromeRow(
    val id: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationSec: Int?,
    val artwork: String?,
    val explicit: Boolean?,
)

/** What `/v2/play/{id}` answers: a link, its report id and its expiry in unix seconds. */
@Serializable
internal data class MonochromePlay(val url: String? = null, val rid: String? = null, val exp: Long? = null)

@Serializable
internal data class MonochromeSearch(val tracks: List<MonochromeTrack> = emptyList())

/** A row as `/catalog/search/tracks` sends it; every field optional, since the server owes us nothing. */
@Serializable
internal data class MonochromeTrack(
    val id: String? = null,
    val trackId: String? = null,
    val title: String? = null,
    val artistNames: List<String> = emptyList(),
    val albumTitle: String? = null,
    val releaseTitle: String? = null,
    val duration: Long? = null,
    val explicit: Boolean? = null,
    val playable: Boolean? = null,
    val artwork: String? = null,
)
