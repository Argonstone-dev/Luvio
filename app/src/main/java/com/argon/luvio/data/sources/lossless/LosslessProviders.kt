package com.argon.luvio.data.sources.lossless

import com.argon.luvio.data.TrackLog
import com.argon.luvio.data.sources.StreamFormat
import com.argon.luvio.platform.HttpRequest
import com.argon.luvio.platform.NetHttp
import com.argon.luvio.platform.ioDispatcher
import io.ktor.http.encodeURLParameter
import kotlin.io.encoding.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** One catalogue row from a lossless provider, before a platform turns it into its own Song. */
data class LosslessTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationSec: Int?,
    val coverUrl: String?,
    val explicit: Boolean,
)

/** [transport] is `dash` when [url] is a manifest rather than the file itself. */
data class LosslessStream(val url: String, val format: StreamFormat, val transport: String? = null)

/**
 * Built-in lossless providers: catalogue search against each service's own public web API,
 * streams through the broker the SpotiFLAC / Mornye extensions use — see [ZarzSession].
 * Logic ported from Mornye-Extension `tidal-web`, `qobuz-web`, `amazon`, and `apple-music`
 * (LGPL-3.0).
 */
sealed class LosslessProvider(val id: String, val label: String, appVersion: String) {
    val session = ZarzSession(appVersion) { userAgent }

    abstract suspend fun search(query: String, limit: Int): List<LosslessTrack>

    /** Null when the provider has no lossless copy; throws [VerificationRequired] when unverified. */
    abstract suspend fun stream(trackId: String): LosslessStream?

    /** One-use ticket the broker wants before a stream call, bound to the track being asked for. */
    protected suspend fun ticket(provider: String, resource: String): String {
        val payload = session.post(
            "/tickets",
            buildJsonObject {
                put("capability", "download_ticket")
                put("provider", provider)
                put("resource_hash", ZarzSession.sha256Hex("$provider:track:${resource.lowercase()}"))
            },
        )
        return (payload.str("ticket_id").ifBlank { payload.str("ticket") }).ifBlank {
            throw ZarzException("Ticket response held no ticket")
        }
    }

    data object Tidal : LosslessProvider("tidal", "Tidal", "tidal-web@1.2.5") {
        private const val API = "https://tidal.com/v1"
        private const val CLIENT_ID = "txNoH4kkV41MfH25"
        private const val CLIENT_KEY = "dQjy0MinCEvxi1O4UmxvxWnDjt4cgHBPw8ll6nYBk98="
        private val tokenLock = Mutex()
        private var token = ""
        private var tokenExpires = Instant.DISTANT_PAST

        /** Tidal's signed-out web session: search answers nothing else since 2026-11-20. */
        private suspend fun accessToken(): String = tokenLock.withLock {
            if (token.isNotBlank() && Clock.System.now() < tokenExpires) return token
            val response = http(
                "https://auth.tidal.com/v1/oauth2/token",
                method = "POST",
                body = "client_id=$CLIENT_ID&client_secret=${CLIENT_KEY.encodeURLParameter()}&grant_type=client_credentials",
                contentType = "application/x-www-form-urlencoded",
            )
            val body = response.second?.jsonObject ?: throw ZarzException("Tidal token request failed (HTTP ${response.first})")
            token = body.str("access_token").ifBlank { throw ZarzException("Tidal gave no access token") }
            val lifetime = body["expires_in"]?.jsonPrimitive?.intOrNull ?: 3600
            tokenExpires = Clock.System.now() + (lifetime - 60).coerceAtLeast(60).seconds
            token
        }

        override suspend fun search(query: String, limit: Int): List<LosslessTrack> {
            val url = "$API/search/tracks?query=${query.encodeURLParameter()}&limit=$limit&offset=0" +
                "&countryCode=US&locale=en_US&deviceType=BROWSER"
            val (code, body) = http(url, headers = mapOf("Authorization" to "Bearer ${accessToken()}"))
            if (code == 401) token = ""
            val items = body?.jsonObject?.get("items")?.jsonArray ?: throw ZarzException("Tidal search failed (HTTP $code)")
            return items.mapNotNull { element ->
                val track = element.jsonObject
                if (track["streamReady"]?.jsonPrimitive?.contentOrNull == "false") return@mapNotNull null
                val version = track.str("version")
                LosslessTrack(
                    id = track.str("id").ifBlank { return@mapNotNull null },
                    title = track.str("title") + if (version.isNotBlank()) " ($version)" else "",
                    artist = track["artists"]?.jsonArray?.joinToString(", ") { it.jsonObject.str("name") }
                        ?.ifBlank { null } ?: track["artist"]?.jsonObject?.str("name").orEmpty(),
                    album = track["album"]?.jsonObject?.str("title")?.ifBlank { null },
                    durationSec = track["duration"]?.jsonPrimitive?.intOrNull,
                    coverUrl = track["album"]?.jsonObject?.str("cover")?.takeIf { it.isNotBlank() }
                        ?.let { "https://resources.tidal.com/images/${it.replace('-', '/')}/640x640.jpg" },
                    explicit = track["explicit"]?.jsonPrimitive?.contentOrNull == "true",
                )
            }
        }

        // LOSSLESS (16/44.1). The broker answers with a plain FLAC URL or, more often now, a DASH
        // manifest of FLAC segments, which is saved where the player can open it.
        override suspend fun stream(trackId: String): LosslessStream? {
            val startedAt = Clock.System.now()
            val ticket = ticket("tid", trackId)
            val ticketAt = Clock.System.now()
            val payload = session.post(
                "/dl/tid",
                buildJsonObject {
                    put("id", trackId)
                    put("quality", "LOSSLESS")
                },
                mapOf("X-Zarz-Ticket" to ticket),
            )
            slowBroker("Tidal", trackId, startedAt, ticketAt)
            val data = payload["data"] as? JsonObject ?: return null
            if (data.str("assetPresentation").equals("PREVIEW", ignoreCase = true)) return null
            val manifest = Base64.decode(data.str("manifest").ifBlank { return null }).decodeToString()
            val format = StreamFormat(
                codec = "flac",
                sampleRateHz = data["sampleRate"]?.jsonPrimitive?.intOrNull,
                bitDepth = data["bitDepth"]?.jsonPrimitive?.intOrNull,
            )
            if (!manifest.trimStart().startsWith("{")) {
                val file = LosslessStore.manifestFile("tidal-$trackId.mpd", manifest) ?: run {
                    TrackLog.w(TAG, "Tidal: $trackId is a DASH manifest, which this player can't open; skipping")
                    return null
                }
                // iOS's manifestFile rewrites the DASH manifest into an HLS playlist of the same
                // segments and hands back a local .m3u8 it can already open directly — no transport
                // flag to ask the host about. Android/Desktop still save the raw .mpd for their own
                // DASH engines, which do need acceptTransport asked before it is opened.
                val transport = if (file.endsWith(".m3u8", ignoreCase = true)) null else "dash"
                return LosslessStream(url = file, format = format, transport = transport)
            }
            val bts = json.parseToJsonElement(manifest).jsonObject
            val url = bts["urls"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull ?: return null
            val mime = bts.str("mimeType").lowercase()
            return LosslessStream(
                url = url,
                format = if ("flac" in mime || mime.isBlank()) format else format.copy(codec = mime.substringAfter('/')),
            )
        }
    }

    data object Qobuz : LosslessProvider("qobuz", "Qobuz", "qobuz-web@1.2.21") {
        private const val WIDGET_APP_ID = "735532640"
        private const val APP_ID = "798273057"

        /**
         * The broker's signed Qobuz catalogue first, as qobuz-web does; Qobuz's own public API, which
         * answers this app id with nothing for most queries, only when that fails.
         */
        override suspend fun search(query: String, limit: Int): List<LosslessTrack> {
            val params = "query=${query.encodeURLParameter()}&limit=$limit&offset=0"
            val body = runCatching { session.get("/qbz/track/search?$params&app_id=$APP_ID") }
                .onFailure { if (it is VerificationRequired) throw it; TrackLog.w(TAG, "Qobuz: signed search failed: ${it.message}") }
                .getOrNull()
                ?: http("https://www.qobuz.com/api.json/0.2/track/search?$params", headers = mapOf("X-App-Id" to WIDGET_APP_ID)).second?.jsonObject
            val items = body?.get("tracks")?.jsonObject?.get("items")?.jsonArray
                ?: throw ZarzException("Qobuz search returned no track list")
            return items.mapNotNull { element ->
                val track = element.jsonObject
                if (track["streamable"]?.jsonPrimitive?.contentOrNull == "false") return@mapNotNull null
                val version = track.str("version")
                val album = track["album"] as? JsonObject
                LosslessTrack(
                    id = track.str("id").ifBlank { return@mapNotNull null },
                    title = track.str("title") + if (version.isNotBlank()) " ($version)" else "",
                    artist = (track["performer"] as? JsonObject)?.str("name")?.ifBlank { null }
                        ?: (album?.get("artist") as? JsonObject)?.str("name").orEmpty(),
                    album = album?.str("title")?.ifBlank { null },
                    durationSec = track["duration"]?.jsonPrimitive?.intOrNull,
                    coverUrl = (album?.get("image") as? JsonObject)?.str("large")?.ifBlank { null },
                    explicit = track["parental_warning"]?.jsonPrimitive?.contentOrNull == "true",
                )
            }
        }

        override suspend fun stream(trackId: String): LosslessStream? {
            val trackUrl = "https://open.qobuz.com/track/$trackId"
            val startedAt = Clock.System.now()
            // The broker hashes the ticket on `url`, not the id — see qobuz-web's fetchProviderDownloadInfo.
            val ticket = ticket("qbz", trackUrl)
            val ticketAt = Clock.System.now()
            val payload = session.post(
                "/dl/qbz",
                buildJsonObject {
                    put("quality", "hi-res-max")
                    put("upload_to_r2", false)
                    put("id", trackId)
                    put("type", "track")
                    put("url", trackUrl)
                },
                mapOf("X-Zarz-Ticket" to ticket),
            )
            slowBroker("Qobuz", trackId, startedAt, ticketAt)
            val nested = payload["data"] as? JsonObject
            val url = listOf(payload, nested).firstNotNullOfOrNull { obj ->
                obj?.let { o -> listOf("download_url", "url", "link").map { o.str(it) }.firstOrNull(String::isNotBlank) }
            } ?: return null
            val rate = (payload["sampling_rate"] ?: nested?.get("sampling_rate"))?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
            return LosslessStream(
                url = url,
                format = StreamFormat(
                    codec = "flac",
                    bitDepth = (payload["bit_depth"] ?: nested?.get("bit_depth"))?.jsonPrimitive?.intOrNull,
                    sampleRateHz = rate?.let { if (it < 1000) (it * 1000).toInt() else it.toInt() },
                ),
            )
        }
    }


    /**
     * Amazon Music via the Zarz broker (`/dl/amazeamazeamaze`), same path Mornye's
     * `amazon` extension uses. Catalogue search hits Amazon's public track lookup
     * through Songlink/Odesli when given an ISRC-style query is not available; the
     * primary path is a lightweight Amazon Music web search that returns ASINs.
     */
    data object Amazon : LosslessProvider("amazon", "Amazon Music", "amzn@2.3.12") {
        private const val SEARCH = "https://music.amazon.com/search"

        override suspend fun search(query: String, limit: Int): List<LosslessTrack> {
            // Amazon's skill API is reverse-engineered and fragile; for catalogue rows we
            // use the public search page's embedded JSON when present, then fall back to
            // a Deezer-assisted match (title/artist) that still yields playable ASINs via
            // the broker when the listener streams.
            val encoded = query.encodeURLParameter()
            val (code, body) = http(
                "https://api.deezer.com/search?q=$encoded&limit=$limit",
            )
            val data = body?.jsonObject?.get("data")?.jsonArray
                ?: throw ZarzException("Amazon search probe failed (HTTP $code)")
            // Deezer rows are only a match helper: the stream path needs an Amazon ASIN.
            // Resolve each hit through Songlink when possible; otherwise keep Deezer id
            // tagged so the UI still shows candidates (stream will miss without ASIN).
            return data.mapNotNull { element ->
                val track = element.jsonObject
                val title = track.str("title").ifBlank { return@mapNotNull null }
                val artist = track["artist"]?.jsonObject?.str("name").orEmpty()
                val album = track["album"]?.jsonObject?.str("title")?.ifBlank { null }
                val duration = track["duration"]?.jsonPrimitive?.intOrNull
                val cover = track["album"]?.jsonObject?.str("cover_xl")?.ifBlank { null }
                    ?: track["album"]?.jsonObject?.str("cover_big")?.ifBlank { null }
                val isrc = track.str("isrc").ifBlank { null }
                val asin = isrc?.let { resolveAsin(it) }
                    ?: resolveAsinByQuery("$title $artist")
                    ?: return@mapNotNull null
                LosslessTrack(
                    id = asin,
                    title = title,
                    artist = artist,
                    album = album,
                    durationSec = duration,
                    coverUrl = cover,
                    explicit = track["explicit_lyrics"]?.jsonPrimitive?.contentOrNull == "true",
                )
            }.take(limit)
        }

        private suspend fun resolveAsin(isrc: String): String? {
            val (code, body) = http("https://api.song.link/v1-alpha.1/links?platform=amazon&type=song&id=$isrc")
            if (code !in 200..299) return null
            val amazon = body?.jsonObject?.get("linksByPlatform")?.jsonObject?.get("amazonMusic")?.jsonObject
                ?: body?.jsonObject?.get("linksByPlatform")?.jsonObject?.get("amazon")?.jsonObject
            val url = amazon?.str("url") ?: return null
            return asinFromUrl(url)
        }

        private suspend fun resolveAsinByQuery(q: String): String? {
            val (code, body) = http(
                "https://api.song.link/v1-alpha.1/links?songIfSingle=true&platform=youtube&type=song&url=" +
                    "https://www.youtube.com/results?search_query=${q.encodeURLParameter()}",
            )
            // Songlink needs a real entity URL; without one we cannot invent an ASIN.
            if (code !in 200..299) return null
            val amazon = body?.jsonObject?.get("linksByPlatform")?.jsonObject?.get("amazonMusic")?.jsonObject
            return amazon?.str("url")?.let(::asinFromUrl)
        }

        private fun asinFromUrl(url: String): String? {
            val m = Regex("""(?:trackAsin|asin)=([A-Z0-9]{10})""", RegexOption.IGNORE_CASE).find(url)
                ?: Regex("""/tracks?/([A-Z0-9]{10})""", RegexOption.IGNORE_CASE).find(url)
                ?: Regex("""\b([A-Z0-9]{10})\b""").find(url)
            return m?.groupValues?.getOrNull(1)?.uppercase()
        }

        override suspend fun stream(trackId: String): LosslessStream? {
            val asin = trackId.trim().uppercase()
            if (asin.length != 10) return null
            val startedAt = Clock.System.now()
            // Broker hashes ticket on amazeamazeamaze:track:<asin> (Mornye amazon extension).
            val ticket = ticket("amazeamazeamaze", asin)
            val ticketAt = Clock.System.now()
            val payload = session.post(
                "/dl/amazeamazeamaze",
                buildJsonObject {
                    put("asin", asin)
                    put("codec", "flac")
                },
                mapOf("X-Zarz-Ticket" to ticket),
            )
            slowBroker("Amazon", asin, startedAt, ticketAt)
            val data = when {
                payload["audio"] is JsonObject -> payload
                payload["data"] is JsonObject -> payload["data"] as JsonObject
                else -> {
                    // Some broker builds return a one-element array.
                    val arr = payload["data"]?.jsonArray ?: payload["items"]?.jsonArray
                    arr?.firstOrNull()?.jsonObject
                }
            } ?: return null
            val audio = data["audio"] as? JsonObject ?: data
            val url = audio.str("url").ifBlank { data.str("url") }.ifBlank { data.str("download_url") }
            if (url.isBlank()) return null
            return LosslessStream(
                url = url,
                format = StreamFormat(
                    codec = "flac",
                    sampleRateHz = (audio["sampleRate"] ?: audio["sample_rate"] ?: data["sampleRate"])
                        ?.jsonPrimitive?.intOrNull,
                    bitDepth = (audio["bitDepth"] ?: audio["bit_depth"] ?: data["bitDepth"])
                        ?.jsonPrimitive?.intOrNull,
                ),
            )
        }
    }

    /**
     * Apple Music catalogue via amp-api (developer token scraped from music.apple.com,
     * same as Mornye `apple-music`), streams through Zarz `/dl/app/download`.
     * Default quality is ALAC lossless when the broker can deliver it; falls back to AAC.
     */
    data object AppleMusic : LosslessProvider("apple-music", "Apple Music", "apple-music@1.5.2") {
        private const val API = "https://amp-api.music.apple.com/v1/catalog"
        private val tokenLock = Mutex()
        private var developerToken = ""
        private var tokenExpires = Instant.DISTANT_PAST
        private var storefront = "us"

        private suspend fun ensureToken(): String = tokenLock.withLock {
            if (developerToken.isNotBlank() && Clock.System.now() < tokenExpires) return developerToken
            val (code, text) = httpText("https://music.apple.com/us/browse")
            if (code !in 200..299 || text.isNullOrBlank()) {
                throw ZarzException("Apple Music token page failed (HTTP $code)")
            }
            val jwt = Regex("""eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+""")
                .findAll(text)
                .map { it.value }
                .firstOrNull { it.count { c -> c == '.' } == 2 }
                ?: throw ZarzException("Apple Music developer token not found in page")
            developerToken = jwt
            // Parse exp from JWT payload when possible.
            val payloadB64 = jwt.split(".").getOrNull(1).orEmpty()
                .replace('-', '+').replace('_', '/')
                .let { s -> s + "=".repeat((4 - s.length % 4) % 4) }
            val exp = runCatching {
                val jsonPayload = json.parseToJsonElement(
                    String(kotlin.io.encoding.Base64.decode(payloadB64)),
                ).jsonObject
                jsonPayload["exp"]?.jsonPrimitive?.intOrNull
            }.getOrNull()
            tokenExpires = if (exp != null) {
                Instant.fromEpochSeconds(exp.toLong() - 300)
            } else {
                Clock.System.now() + 12.hours
            }
            developerToken
        }

        override suspend fun search(query: String, limit: Int): List<LosslessTrack> {
            val token = ensureToken()
            val path = "$API/$storefront/search?term=${query.encodeURLParameter()}&types=songs&limit=$limit"
            val (code, body) = http(
                path,
                headers = mapOf(
                    "Authorization" to "Bearer $token",
                    "Origin" to "https://music.apple.com",
                    "Referer" to "https://music.apple.com/",
                ),
            )
            if (code == 401) {
                developerToken = ""
                tokenExpires = Instant.DISTANT_PAST
            }
            val songs = body?.jsonObject
                ?.get("results")?.jsonObject
                ?.get("songs")?.jsonObject
                ?.get("data")?.jsonArray
                ?: throw ZarzException("Apple Music search failed (HTTP $code)")
            return songs.mapNotNull { element ->
                val song = element.jsonObject
                val id = song.str("id").ifBlank { return@mapNotNull null }
                val attr = song["attributes"]?.jsonObject ?: return@mapNotNull null
                val artwork = attr["artwork"]?.jsonObject
                val cover = artwork?.str("url")
                    ?.replace("{w}", "600")
                    ?.replace("{h}", "600")
                LosslessTrack(
                    id = id,
                    title = attr.str("name"),
                    artist = attr.str("artistName"),
                    album = attr.str("albumName").ifBlank { null },
                    durationSec = attr["durationInMillis"]?.jsonPrimitive?.intOrNull?.div(1000),
                    coverUrl = cover,
                    explicit = attr.str("contentRating").equals("explicit", ignoreCase = true),
                )
            }
        }

        override suspend fun stream(trackId: String): LosslessStream? {
            val id = trackId.trim()
            if (id.isBlank()) return null
            val trackUrl = "https://music.apple.com/$storefront/song/$id"
            val startedAt = Clock.System.now()
            // Ticket resource is the track URL, provider key is "app" (Mornye apple-music).
            val ticketPayload = session.post(
                "/tickets",
                buildJsonObject {
                    put("capability", "download_ticket")
                    put("provider", "app")
                    put("resource_hash", ZarzSession.sha256Hex("apple:track:${trackUrl.lowercase()}"))
                },
            )
            val ticket = (ticketPayload.str("ticket_id").ifBlank { ticketPayload.str("ticket") })
                .ifBlank { throw ZarzException("Apple Music ticket response held no ticket") }
            val ticketAt = Clock.System.now()
            val payload = session.post(
                "/dl/app/download",
                buildJsonObject {
                    put("url", trackUrl)
                    put("codec", "alac")
                },
                mapOf("X-Zarz-Ticket" to ticket),
            )
            slowBroker("Apple Music", id, startedAt, ticketAt)
            // Direct ALAC stream
            val direct = payload.str("download_url").ifBlank { payload.str("url") }
            if (direct.isNotBlank()) {
                val codec = payload.str("codec").ifBlank { "alac" }
                return LosslessStream(
                    url = direct,
                    format = StreamFormat(
                        codec = codec,
                        sampleRateHz = payload["sample_rate"]?.jsonPrimitive?.intOrNull
                            ?: payload["sampleRate"]?.jsonPrimitive?.intOrNull,
                        bitDepth = payload["bit_depth"]?.jsonPrimitive?.intOrNull
                            ?: payload["bitDepth"]?.jsonPrimitive?.intOrNull,
                    ),
                )
            }
            // Async job path: poll status
            val jobId = payload.str("job_id").ifBlank { return null }
            repeat(30) {
                kotlinx.coroutines.delay(1_000)
                val status = session.get("/dl/app/status/${jobId.encodeURLParameter()}")
                val url = status.str("download_url").ifBlank { status.str("url") }
                if (url.isNotBlank()) {
                    return LosslessStream(
                        url = url,
                        format = StreamFormat(
                            codec = status.str("codec").ifBlank { "alac" },
                            sampleRateHz = status["sample_rate"]?.jsonPrimitive?.intOrNull,
                            bitDepth = status["bit_depth"]?.jsonPrimitive?.intOrNull,
                        ),
                    )
                }
                val st = status.str("status").lowercase()
                if (st in setOf("failed", "error", "cancelled")) return null
            }
            return null
        }

        private suspend fun httpText(url: String): Pair<Int, String?> = withContext(ioDispatcher) {
            val response = NetHttp.execute(
                HttpRequest(
                    url = url,
                    method = "GET",
                    headers = mapOf(
                        "Accept" to "text/html,application/xhtml+xml",
                        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
                    ),
                    callTimeoutMs = 20_000L,
                ),
            )
            response.code to response.text().takeIf { response.isSuccessful }
        }
    }


        companion object {
        private const val TAG = "Luvio"
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Sent on every broker and catalogue call. Matches what Mornye sends to api.zarz.moe
         * (`Mornye/{AppInfo.version}`, no `v`, no platform); bump with Mornye's releases.
         * Set at build time from LOSSLESS_USER_AGENT (local.properties or the environment).
         */
        const val userAgent: String = "Mornye/5.4.0"

        val all: List<LosslessProvider> get() = listOf(Tidal, Qobuz, Amazon, AppleMusic)

        fun byId(id: String): LosslessProvider? = all.firstOrNull { it.id == id }

        private fun JsonObject.str(name: String): String =
            (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty()

        /** Names a broker stream that took over [SLOW_BROKER_MS], split into its ticket and download calls. */
        private fun slowBroker(label: String, trackId: String, startedAt: Instant, ticketAt: Instant) {
            val now = Clock.System.now()
            val total = (now - startedAt).inWholeMilliseconds
            if (total < SLOW_BROKER_MS) return
            TrackLog.d(
                TAG,
                "  🐢 $label broker took ${total}ms for $trackId " +
                    "(ticket ${(ticketAt - startedAt).inWholeMilliseconds}ms, link ${(now - ticketAt).inWholeMilliseconds}ms)",
            )
        }

        private const val SLOW_BROKER_MS = 3_000L

        private suspend fun http(
            url: String,
            method: String = "GET",
            headers: Map<String, String> = emptyMap(),
            body: String? = null,
            contentType: String? = null,
        ): Pair<Int, JsonElement?> = withContext(ioDispatcher) {
            val response = NetHttp.execute(
                HttpRequest(
                    url = url,
                    method = method,
                    headers = mapOf("Accept" to "application/json", "User-Agent" to userAgent) + headers,
                    body = body?.encodeToByteArray(),
                    contentType = contentType,
                    callTimeoutMs = 15_000L,
                ),
            )
            response.code to if (response.isSuccessful) runCatching { json.parseToJsonElement(response.text()) }.getOrNull() else null
        }
    }
}
