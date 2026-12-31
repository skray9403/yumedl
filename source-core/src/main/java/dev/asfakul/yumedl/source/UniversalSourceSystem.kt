package dev.asfakul.yumedl.source

import dev.asfakul.yumedl.network.readAtMost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID

enum class UniversalSourceKind(val label: String, val badge: String) {
    STREMIO_ADDON("Stremio Add-on", "STRM"),
    CLOUDSTREAM_REPO("CloudStream Repo", "CS3"),
    JELLYFIN("Jellyfin Server", "JF"),
    EMBY("Emby Server", "EMBY"),
    WEBDAV("WebDAV Server", "DAV"),
    PEERTUBE_INSTANCE("PeerTube Instance", "PT"),
    INTERNET_ARCHIVE("Internet Archive", "IA"),
    RSS_FEED("RSS / Atom Feed", "RSS"),
    M3U_PLAYLIST("M3U Playlist", "M3U"),
    HTTP_AUTOINDEX("HTTP Directory", "DIR"),
    DIRECT_MEDIA("Direct Media URL", "URL"),
    DIRECT_HLS("Direct HLS Stream", "HLS"),
}

@Serializable
data class SavedSource(
    val id: String = UUID.randomUUID().toString(),
    val displayName: String,
    val kind: String,
    val baseUrl: String,
    val isLan: Boolean = false,
    val enabled: Boolean = true,
    val description: String = "",
    val extraJson: String = "",
) {
    fun kindEnum(): UniversalSourceKind =
        runCatching { UniversalSourceKind.valueOf(kind) }.getOrDefault(UniversalSourceKind.DIRECT_MEDIA)
}

@Serializable
data class StremioCatalogRef(
    val type: String,
    val id: String,
    val name: String,
    val searchable: Boolean = false,
)

@Serializable
data class StremioManifestMeta(
    val addonId: String,
    val version: String,
    val hasStreamResource: Boolean,
    val hasCatalogResource: Boolean,
    val types: List<String> = emptyList(),
    val idPrefixes: List<String> = emptyList(),
    val catalogs: List<StremioCatalogRef> = emptyList(),
)

@Serializable
data class CloudStreamPluginRef(
    val name: String,
    val internalName: String,
    val url: String,
    val description: String = "",
    val language: String = "",
    val tvTypes: List<String> = emptyList(),
)

@Serializable
data class CloudStreamRepoMeta(
    val pluginLists: List<String> = emptyList(),
    val plugins: List<CloudStreamPluginRef> = emptyList(),
)

@Serializable
data class JellyfinMeta(
    val userId: String,
    val username: String = "",
)

sealed interface UniversalAddOutcome {
    data class SourceAdded(val source: SavedSource, val summary: String) : UniversalAddOutcome
    data class DirectCandidates(val candidates: List<DownloadCandidate>, val summary: String) : UniversalAddOutcome
    data class NeedsSignIn(
        val kind: UniversalSourceKind,
        val normalizedUrl: String,
        val suggestedName: String,
        val isLan: Boolean,
    ) : UniversalAddOutcome
    data class Error(val message: String) : UniversalAddOutcome
}

data class UniversalHint(
    val normalizedUrl: String,
    val kind: UniversalSourceKind?,
    val isLan: Boolean,
    val shortCode: String? = null,
)

class SourceStore(private val file: File) {
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val _sources = MutableStateFlow<List<SavedSource>>(emptyList())
    val sources: StateFlow<List<SavedSource>> = _sources.asStateFlow()

    init {
        load()
    }

    fun load() = synchronized(lock) {
        if (!file.exists()) {
            _sources.value = emptyList()
            return@synchronized
        }
        val parsed = runCatching {
            json.decodeFromString(ListSerializer(SavedSource.serializer()), file.readText())
        }.getOrDefault(emptyList())
        _sources.value = parsed
    }

    fun upsert(source: SavedSource): SavedSource = synchronized(lock) {
        val current = _sources.value
        val next = current.filterNot {
            it.id == source.id || (it.baseUrl.equals(source.baseUrl, ignoreCase = true) && it.kind == source.kind)
        } + source
        persistLocked(next)
        source
    }

    fun toggleEnabled(id: String) = synchronized(lock) {
        val next = _sources.value.map { if (it.id == id) it.copy(enabled = !it.enabled) else it }
        persistLocked(next)
    }

    fun remove(id: String) = synchronized(lock) {
        val next = _sources.value.filterNot { it.id == id }
        persistLocked(next)
    }

    private fun persistLocked(list: List<SavedSource>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.encodeToString(ListSerializer(SavedSource.serializer()), list))
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText())
            tmp.delete()
        }
        _sources.value = list
    }
}

object UniversalSourceSystem {
    const val MAX_PROBE_BYTES = 2 * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val SHORT_CODE_REGEX = Regex("^[A-Za-z0-9!_-]{2,48}$")
    private val IA_DETAILS_REGEX = Regex("""archive\.org/(?:details|metadata|download)/([^/?#]+)""", RegexOption.IGNORE_CASE)
    private val PEERTUBE_VIDEO_REGEX = Regex("""^https?://([^/]+)/(?:w|videos/watch)/([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
    private val MEDIA_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "avi", "mp3", "m4a", "flac", "ogg", "opus", "wav", "zip", "ts")

    fun isLanHost(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        return host == "localhost" ||
            host == "127.0.0.1" ||
            host.startsWith("192.168.") ||
            host.startsWith("10.") ||
            host.matches(Regex("""^172\.(1[6-9]|2\d|3[0-1])\..*""")) ||
            host.endsWith(".local") ||
            host.endsWith(".lan") ||
            host.endsWith(".home.arpa")
    }

    fun normalizeStremioUrl(raw: String): String {
        val trimmed = raw.trim().replaceFirst(Regex("^stremio://", RegexOption.IGNORE_CASE), "https://")
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "https://$trimmed"
        return if (withScheme.endsWith("/manifest.json", ignoreCase = true)) {
            withScheme
        } else {
            "${withScheme.trimEnd('/')}/manifest.json"
        }
    }

    fun normalizeCloudStreamRepoUrl(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("cloudstreamrepo://", ignoreCase = true) ->
                "https://" + trimmed.substringAfter("://")
            trimmed.startsWith("https://cs.repo/", ignoreCase = true) ->
                "https://" + trimmed.substringAfter("https://cs.repo/")
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            else -> "https://$trimmed"
        }
    }

    fun hint(raw: String): UniversalHint {
        val s = raw.trim().trim('"', '\'', '<', '>')
        val lower = s.lowercase()
        return when {
            lower.startsWith("stremio://") || lower.endsWith("/manifest.json") -> {
                val u = normalizeStremioUrl(s)
                UniversalHint(u, UniversalSourceKind.STREMIO_ADDON, isLanHost(u))
            }
            lower.startsWith("cloudstreamrepo://") || lower.startsWith("https://cs.repo/") ||
                lower.endsWith("/repo.json") || lower.endsWith("/plugins.json") -> {
                val u = normalizeCloudStreamRepoUrl(s)
                UniversalHint(u, UniversalSourceKind.CLOUDSTREAM_REPO, isLanHost(u))
            }
            !s.contains('.') && !s.contains('/') && !s.contains(' ') && SHORT_CODE_REGEX.matches(s) -> {
                UniversalHint("https://cutt.ly/$s", UniversalSourceKind.CLOUDSTREAM_REPO, isLan = false, shortCode = s)
            }
            else -> {
                val defaultScheme = if (isLanHost("http://$s")) "http://" else "https://"
                val u = if (lower.startsWith("http://") || lower.startsWith("https://")) s else "$defaultScheme$s"
                val lan = isLanHost(u)
                val path = u.substringBefore('?').substringBefore('#').lowercase()
                val ext = path.substringAfterLast('.', "")
                val kind = when {
                    path.endsWith(".m3u8") -> UniversalSourceKind.DIRECT_HLS
                    path.endsWith(".m3u") -> UniversalSourceKind.M3U_PLAYLIST
                    path.endsWith(".xml") || path.endsWith(".rss") || path.endsWith(".atom") -> UniversalSourceKind.RSS_FEED
                    ext in MEDIA_EXTENSIONS -> UniversalSourceKind.DIRECT_MEDIA
                    u.contains("archive.org", ignoreCase = true) -> UniversalSourceKind.INTERNET_ARCHIVE
                    PEERTUBE_VIDEO_REGEX.containsMatchIn(u) -> UniversalSourceKind.PEERTUBE_INSTANCE
                    else -> null
                }
                UniversalHint(u, kind, lan)
            }
        }
    }

    suspend fun addOrResolve(
        rawInput: String,
        remoteClient: OkHttpClient,
        lanClient: OkHttpClient,
    ): UniversalAddOutcome = withContext(Dispatchers.IO) {
        val h = hint(rawInput)
        val url = h.normalizedUrl
        val client = if (h.isLan) lanClient else remoteClient

        if (h.kind == UniversalSourceKind.DIRECT_MEDIA || h.kind == UniversalSourceKind.DIRECT_HLS) {
            val filename = extractFilenameFromUrl(url)
            val protocol = if (h.kind == UniversalSourceKind.DIRECT_HLS) StreamProtocol.HLS else StreamProtocol.HTTP_PROGRESSIVE
            val candidate = DownloadCandidate(
                id = "direct:${url.hashCode()}",
                title = filename,
                sourceId = "direct_url",
                sourceLabel = URI(url).host ?: "Direct URL",
                category = SourceCategory.OPEN_FEDERATED,
                isLan = h.isLan,
                tracks = listOf(
                    StreamTrack(
                        label = if (protocol == StreamProtocol.HLS) "HLS Stream" else "Direct Download ($filename)",
                        url = url,
                        protocol = protocol,
                    ),
                ),
            )
            return@withContext UniversalAddOutcome.DirectCandidates(listOf(candidate), "Resolved direct link")
        }

        val iaMatch = IA_DETAILS_REGEX.find(url)
        if (iaMatch != null) {
            val identifier = iaMatch.groupValues[1]
            return@withContext runCatching {
                val body = httpGetText(client, "https://archive.org/metadata/$identifier")
                val cand = InternetArchiveParser.parseMetadata(identifier, body)
                if (cand.tracks.isEmpty()) {
                    UniversalAddOutcome.Error("Internet Archive item '$identifier' has no downloadable media files.")
                } else {
                    UniversalAddOutcome.DirectCandidates(listOf(cand), "Internet Archive · ${cand.tracks.size} files")
                }
            }.getOrElse { UniversalAddOutcome.Error("Internet Archive error: ${it.message}") }
        }
        if (h.kind == UniversalSourceKind.INTERNET_ARCHIVE) {
            val src = SavedSource(
                displayName = "Internet Archive",
                kind = UniversalSourceKind.INTERNET_ARCHIVE.name,
                baseUrl = "https://archive.org",
                description = "Public domain films, audio, and live archives (SHA-1/MD5 verified)",
            )
            return@withContext UniversalAddOutcome.SourceAdded(src, "Added Internet Archive source")
        }

        val ptMatch = PEERTUBE_VIDEO_REGEX.find(url)
        if (ptMatch != null) {
            val host = ptMatch.groupValues[1]
            val uuid = ptMatch.groupValues[2]
            return@withContext runCatching {
                val body = httpGetText(client, "https://$host/api/v1/videos/$uuid")
                val cand = PeerTubeParser.parseVideo(host, body)
                UniversalAddOutcome.DirectCandidates(listOf(cand), "PeerTube · ${cand.tracks.size} tracks")
            }.getOrElse { UniversalAddOutcome.Error("PeerTube error: ${it.message}") }
        }

        if (h.kind == UniversalSourceKind.STREMIO_ADDON) {
            return@withContext probeStremioAddon(client, url, h.isLan)
        }

        if (h.kind == UniversalSourceKind.CLOUDSTREAM_REPO) {
            return@withContext probeCloudStreamRepo(client, url, h.isLan)
        }

        val probe = runCatching { httpProbe(client, url) }.getOrNull()
        if (probe != null) {
            val ct = probe.contentType.lowercase()
            val body = probe.bodyText
            val trimmed = body.trimStart()

            if (ct.startsWith("video/") || ct.startsWith("audio/")) {
                val name = extractFilenameFromUrl(probe.finalUrl)
                val cand = DownloadCandidate(
                    id = "direct:${probe.finalUrl.hashCode()}",
                    title = name,
                    sourceId = "direct_url",
                    sourceLabel = URI(probe.finalUrl).host ?: "Direct Media",
                    category = SourceCategory.OPEN_FEDERATED,
                    isLan = h.isLan,
                    tracks = listOf(
                        StreamTrack(
                            label = "Direct ($ct)",
                            url = probe.finalUrl,
                            protocol = StreamProtocol.HTTP_PROGRESSIVE,
                        ),
                    ),
                )
                return@withContext UniversalAddOutcome.DirectCandidates(listOf(cand), "Resolved direct media")
            }

            if (trimmed.startsWith("#EXTM3U") || ct.contains("mpegurl")) {
                if (trimmed.contains("#EXT-X-TARGETDURATION") || trimmed.contains("#EXT-X-STREAM-INF")) {
                    val cand = DownloadCandidate(
                        id = "hls:${probe.finalUrl.hashCode()}",
                        title = extractFilenameFromUrl(probe.finalUrl),
                        sourceId = "direct_hls",
                        sourceLabel = URI(probe.finalUrl).host ?: "HLS Stream",
                        category = SourceCategory.OPEN_FEDERATED,
                        isLan = h.isLan,
                        tracks = listOf(StreamTrack("HLS Stream", probe.finalUrl, StreamProtocol.HLS)),
                    )
                    return@withContext UniversalAddOutcome.DirectCandidates(listOf(cand), "Resolved HLS stream")
                }
                val parsed = M3uParser.parse(body)
                val count = (parsed as? M3uParseResult.VodCatalog)?.entries?.size ?: 0
                val src = SavedSource(
                    displayName = extractFilenameFromUrl(probe.finalUrl),
                    kind = UniversalSourceKind.M3U_PLAYLIST.name,
                    baseUrl = probe.finalUrl,
                    isLan = h.isLan,
                    description = "$count entries",
                )
                return@withContext UniversalAddOutcome.SourceAdded(src, "Added M3U playlist ($count entries)")
            }

            if (trimmed.startsWith("<?xml") || trimmed.contains("<rss", ignoreCase = true) || trimmed.contains("<feed", ignoreCase = true)) {
                val items = runCatching { RssAtomFeedParser.parse(probe.finalUrl, body) }.getOrDefault(emptyList())
                val src = SavedSource(
                    displayName = URI(probe.finalUrl).host ?: "RSS Feed",
                    kind = UniversalSourceKind.RSS_FEED.name,
                    baseUrl = probe.finalUrl,
                    isLan = h.isLan,
                    description = "${items.size} media enclosures",
                )
                return@withContext UniversalAddOutcome.SourceAdded(src, "Added RSS/Atom feed (${items.size} items)")
            }

            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                if (trimmed.contains("\"catalogs\"") || trimmed.contains("\"resources\"")) {
                    return@withContext parseStremioManifestOutcome(probe.finalUrl, body, h.isLan)
                }
                if (trimmed.contains("\"pluginLists\"") || trimmed.contains("\"internalName\"")) {
                    return@withContext parseCloudStreamRepoOutcome(client, probe.finalUrl, body, h.isLan)
                }
            }

            if (trimmed.contains("Index of", ignoreCase = true) || body.contains("<a href=", ignoreCase = true)) {
                val httpUrl = probe.finalUrl.toHttpUrlOrNull()
                val files = if (httpUrl != null) HttpAutoindexParser.extractMediaLinks(httpUrl, body) else emptyList()
                if (files.isNotEmpty()) {
                    val src = SavedSource(
                        displayName = "Directory · ${URI(probe.finalUrl).host ?: probe.finalUrl}",
                        kind = UniversalSourceKind.HTTP_AUTOINDEX.name,
                        baseUrl = probe.finalUrl,
                        isLan = h.isLan,
                        description = "${files.size} media files",
                    )
                    return@withContext UniversalAddOutcome.SourceAdded(src, "Added HTTP directory (${files.size} files)")
                }
            }
        }

        val base = url.trimEnd('/')
        val jfInfo = runCatching { httpGetText(client, "$base/System/Info/Public") }.getOrNull()
        if (jfInfo != null && jfInfo.contains("ServerName", ignoreCase = true)) {
            val obj = runCatching { json.parseToJsonElement(jfInfo).jsonObject }.getOrNull()
            val serverName = obj?.get("ServerName")?.jsonPrimitive?.contentOrNull ?: "Home Server"
            val product = obj?.get("ProductName")?.jsonPrimitive?.contentOrNull ?: ""
            val kind = if (product.contains("Emby", ignoreCase = true)) UniversalSourceKind.EMBY else UniversalSourceKind.JELLYFIN
            return@withContext UniversalAddOutcome.NeedsSignIn(kind, base, serverName, h.isLan)
        }

        val stremioTry = runCatching { httpGetText(client, "$base/manifest.json") }.getOrNull()
        if (stremioTry != null && (stremioTry.contains("\"resources\"") || stremioTry.contains("\"catalogs\""))) {
            return@withContext parseStremioManifestOutcome("$base/manifest.json", stremioTry, h.isLan)
        }

        val ptConfig = runCatching { httpGetText(client, "$base/api/v1/config") }.getOrNull()
        if (ptConfig != null && ptConfig.contains("\"instance\"")) {
            val obj = runCatching { json.parseToJsonElement(ptConfig).jsonObject }.getOrNull()
            val instName = obj?.get("instance")?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull
                ?: URI(base).host
                ?: "PeerTube"
            val src = SavedSource(
                displayName = "PeerTube · $instName",
                kind = UniversalSourceKind.PEERTUBE_INSTANCE.name,
                baseUrl = base,
                isLan = h.isLan,
                description = "Federated PeerTube instance",
            )
            return@withContext UniversalAddOutcome.SourceAdded(src, "Added PeerTube instance ($instName)")
        }

        UniversalAddOutcome.Error("Couldn't detect a supported source or media link at $url")
    }

    suspend fun signInJellyfin(
        client: OkHttpClient,
        kind: UniversalSourceKind,
        baseUrl: String,
        displayName: String,
        username: String,
        password: String,
        deviceId: String,
        isLan: Boolean,
    ): Pair<SavedSource, String> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trimEnd('/')
        val authHeader = """MediaBrowser Client="YumeDL", Device="Android", DeviceId="$deviceId", Version="1.0.0""""
        val payload = """{"Username":${JsonPrimitive(username)},"Pw":${JsonPrimitive(password)}}"""
        val req = Request.Builder()
            .url("$cleanBase/Users/AuthenticateByName")
            .header("X-Emby-Authorization", authHeader)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Sign-in failed (HTTP ${resp.code})")
            val body = resp.body?.byteStream()?.readAtMost(MAX_PROBE_BYTES)?.toString(Charsets.UTF_8)
                ?: throw IOException("Empty sign-in response")
            val obj = json.parseToJsonElement(body).jsonObject
            val token = obj["AccessToken"]?.jsonPrimitive?.contentOrNull
                ?: throw IOException("Server did not return an AccessToken")
            val userId = obj["User"]?.jsonObject?.get("Id")?.jsonPrimitive?.contentOrNull
                ?: throw IOException("Server did not return User.Id")
            val meta = json.encodeToString(JellyfinMeta.serializer(), JellyfinMeta(userId = userId, username = username))
            val source = SavedSource(
                displayName = displayName.ifBlank { "${kind.label} · ${URI(cleanBase).host}" },
                kind = kind.name,
                baseUrl = cleanBase,
                isLan = isLan,
                description = "Signed in as $username",
                extraJson = meta,
            )
            source to token
        }
    }

    suspend fun searchAllSources(
        query: String,
        sources: List<SavedSource>,
        remoteClient: OkHttpClient,
        lanClient: OkHttpClient,
        tokenLookup: (sourceId: String) -> String?,
    ): List<DownloadCandidate> = coroutineScope {
        val enabled = sources.filter { it.enabled }
        val stremioStreamAddons = enabled.filter { it.kindEnum() == UniversalSourceKind.STREMIO_ADDON }
        enabled.map { src ->
            async(Dispatchers.IO) {
                val client = if (src.isLan) lanClient else remoteClient
                runCatching {
                    when (src.kindEnum()) {
                        UniversalSourceKind.STREMIO_ADDON -> searchStremioSource(client, src, stremioStreamAddons, query)
                        UniversalSourceKind.PEERTUBE_INSTANCE -> searchPeerTubeSource(client, src, query)
                        UniversalSourceKind.INTERNET_ARCHIVE -> searchInternetArchive(client, query)
                        UniversalSourceKind.JELLYFIN, UniversalSourceKind.EMBY ->
                            searchJellyfinSource(client, src, tokenLookup(src.id).orEmpty(), query)
                        UniversalSourceKind.RSS_FEED -> searchRssSource(client, src, query)
                        UniversalSourceKind.M3U_PLAYLIST -> searchM3uSource(client, src, query)
                        UniversalSourceKind.HTTP_AUTOINDEX -> searchAutoindexSource(client, src, query)
                        UniversalSourceKind.CLOUDSTREAM_REPO -> searchCloudStreamRepoPlugins(src, query)
                        else -> emptyList()
                    }
                }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten()
    }

    suspend fun browseSource(
        source: SavedSource,
        allSources: List<SavedSource>,
        remoteClient: OkHttpClient,
        lanClient: OkHttpClient,
        tokenLookup: (sourceId: String) -> String?,
    ): List<DownloadCandidate> = withContext(Dispatchers.IO) {
        val client = if (source.isLan) lanClient else remoteClient
        val stremioAddons = allSources.filter { it.enabled && it.kindEnum() == UniversalSourceKind.STREMIO_ADDON }
        when (source.kindEnum()) {
            UniversalSourceKind.STREMIO_ADDON -> searchStremioSource(client, source, stremioAddons, query = "")
            UniversalSourceKind.PEERTUBE_INSTANCE -> searchPeerTubeSource(client, source, query = "")
            UniversalSourceKind.INTERNET_ARCHIVE -> searchInternetArchive(client, query = "blender")
            UniversalSourceKind.JELLYFIN, UniversalSourceKind.EMBY ->
                searchJellyfinSource(client, source, tokenLookup(source.id).orEmpty(), query = "")
            UniversalSourceKind.RSS_FEED -> searchRssSource(client, source, query = "")
            UniversalSourceKind.M3U_PLAYLIST -> searchM3uSource(client, source, query = "")
            UniversalSourceKind.HTTP_AUTOINDEX -> searchAutoindexSource(client, source, query = "")
            UniversalSourceKind.CLOUDSTREAM_REPO -> searchCloudStreamRepoPlugins(source, query = "")
            else -> emptyList()
        }
    }

    private suspend fun probeStremioAddon(client: OkHttpClient, manifestUrl: String, isLan: Boolean): UniversalAddOutcome =
        runCatching {
            val body = httpGetText(client, manifestUrl)
            parseStremioManifestOutcome(manifestUrl, body, isLan)
        }.getOrElse { UniversalAddOutcome.Error("Failed to load Stremio add-on: ${it.message}") }

    private fun parseStremioManifestOutcome(manifestUrl: String, body: String, isLan: Boolean): UniversalAddOutcome {
        val root = json.parseToJsonElement(body).jsonObject
        val id = root["id"]?.jsonPrimitive?.contentOrNull ?: manifestUrl
        val name = root["name"]?.jsonPrimitive?.contentOrNull ?: "Stremio Add-on"
        val version = root["version"]?.jsonPrimitive?.contentOrNull ?: "1.0.0"
        val desc = root["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val types = root["types"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        val idPrefixes = root["idPrefixes"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()

        val resources = root["resources"]?.jsonArray.orEmpty()
        val resourceNames = resources.mapNotNull { elem ->
            when (elem) {
                is JsonPrimitive -> elem.contentOrNull
                is JsonObject -> elem["name"]?.jsonPrimitive?.contentOrNull
                else -> null
            }
        }

        val catalogs = root["catalogs"]?.jsonArray.orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val catId = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val catName = obj["name"]?.jsonPrimitive?.contentOrNull ?: catId
            val extra = obj["extra"]?.jsonArray.orEmpty()
            val searchable = extra.any { (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull == "search" }
            StremioCatalogRef(type = type, id = catId, name = catName, searchable = searchable)
        }

        val meta = StremioManifestMeta(
            addonId = id,
            version = version,
            hasStreamResource = "stream" in resourceNames,
            hasCatalogResource = "catalog" in resourceNames || catalogs.isNotEmpty(),
            types = types,
            idPrefixes = idPrefixes,
            catalogs = catalogs,
        )
        val source = SavedSource(
            displayName = name,
            kind = UniversalSourceKind.STREMIO_ADDON.name,
            baseUrl = manifestUrl,
            isLan = isLan,
            description = buildString {
                append("v$version · ${catalogs.size} catalogs")
                if (meta.hasStreamResource) append(" · streams")
                if (desc.isNotBlank()) append(" — ${desc.take(70)}")
            },
            extraJson = json.encodeToString(StremioManifestMeta.serializer(), meta),
        )
        return UniversalAddOutcome.SourceAdded(source, "Added Stremio add-on: $name")
    }

    private suspend fun probeCloudStreamRepo(client: OkHttpClient, repoUrl: String, isLan: Boolean): UniversalAddOutcome =
        runCatching {
            val probe = httpProbe(client, repoUrl)
            parseCloudStreamRepoOutcome(client, probe.finalUrl, probe.bodyText, isLan)
        }.getOrElse { UniversalAddOutcome.Error("Failed to load CloudStream repo: ${it.message}") }

    private fun parseCloudStreamRepoOutcome(
        client: OkHttpClient,
        repoUrl: String,
        body: String,
        isLan: Boolean,
    ): UniversalAddOutcome {
        val elem = json.parseToJsonElement(body)
        val plugins = mutableListOf<CloudStreamPluginRef>()
        var repoName = URI(repoUrl).host ?: "CloudStream Repo"
        var repoDesc = ""
        val lists = mutableListOf<String>()

        when (elem) {
            is JsonObject -> {
                repoName = elem["name"]?.jsonPrimitive?.contentOrNull ?: repoName
                repoDesc = elem["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val pluginLists = elem["pluginLists"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
                lists.addAll(pluginLists)
                for (listUrl in pluginLists.take(5)) {
                    runCatching {
                        val listJson = httpGetText(client, listUrl)
                        val arr = json.parseToJsonElement(listJson).jsonArray
                        plugins.addAll(parseCloudStreamPluginsArray(arr))
                    }
                }
            }
            is JsonArray -> {
                plugins.addAll(parseCloudStreamPluginsArray(elem))
            }
            else -> return UniversalAddOutcome.Error("Unrecognized CloudStream JSON format")
        }

        val meta = CloudStreamRepoMeta(pluginLists = lists, plugins = plugins.take(200))
        val source = SavedSource(
            displayName = repoName,
            kind = UniversalSourceKind.CLOUDSTREAM_REPO.name,
            baseUrl = repoUrl,
            isLan = isLan,
            description = "${plugins.size} plugins indexed${if (repoDesc.isNotBlank()) " · ${repoDesc.take(60)}" else ""}",
            extraJson = json.encodeToString(CloudStreamRepoMeta.serializer(), meta),
        )
        return UniversalAddOutcome.SourceAdded(source, "Added CloudStream repo: $repoName (${plugins.size} plugins)")
    }

    private fun parseCloudStreamPluginsArray(arr: JsonArray): List<CloudStreamPluginRef> =
        arr.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val url = obj["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val internal = obj["internalName"]?.jsonPrimitive?.contentOrNull ?: obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: internal
            val desc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val lang = obj["language"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val tvTypes = obj["tvTypes"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
            CloudStreamPluginRef(name, internal, url, desc, lang, tvTypes)
        }

    private fun searchCloudStreamRepoPlugins(source: SavedSource, query: String): List<DownloadCandidate> {
        val meta = runCatching { json.decodeFromString(CloudStreamRepoMeta.serializer(), source.extraJson) }.getOrNull()
            ?: return emptyList()
        val matched = meta.plugins.filter { p ->
            query.isBlank() || p.name.contains(query, ignoreCase = true) || p.description.contains(query, ignoreCase = true)
        }.take(25)
        return matched.map { p ->
            DownloadCandidate(
                id = "cs3:${source.id}:${p.internalName}",
                title = "${p.name} (.cs3 plugin)",
                sourceId = source.id,
                sourceLabel = "CloudStream · ${source.displayName}",
                category = SourceCategory.YUMEIRO_CORE,
                tracks = listOf(
                    StreamTrack(
                        label = "Plugin Archive (${p.language.ifBlank { "multi" }})",
                        url = p.url,
                        protocol = StreamProtocol.HTTP_PROGRESSIVE,
                    ),
                ),
                description = p.description,
            )
        }
    }

    private suspend fun searchStremioSource(
        client: OkHttpClient,
        source: SavedSource,
        allStremioAddons: List<SavedSource>,
        query: String,
    ): List<DownloadCandidate> {
        val meta = runCatching { json.decodeFromString(StremioManifestMeta.serializer(), source.extraJson) }.getOrNull()
            ?: return emptyList()
        val base = source.baseUrl.removeSuffix("/manifest.json").removeSuffix("/")
        val catalog = if (query.isNotBlank()) {
            meta.catalogs.firstOrNull { it.searchable } ?: meta.catalogs.firstOrNull()
        } else {
            meta.catalogs.firstOrNull()
        } ?: return emptyList()

        val catUrl = if (query.isNotBlank()) {
            val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
            "$base/catalog/${catalog.type}/${catalog.id}/search=$encoded.json"
        } else {
            "$base/catalog/${catalog.type}/${catalog.id}.json"
        }
        val body = httpGetText(client, catUrl)
        val metas = json.parseToJsonElement(body).jsonObject["metas"]?.jsonArray.orEmpty().take(10)

        val streamProviders = allStremioAddons.filter { addon ->
            val m = runCatching { json.decodeFromString(StremioManifestMeta.serializer(), addon.extraJson) }.getOrNull()
            m?.hasStreamResource == true
        }.ifEmpty { listOf(source) }

        return metas.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val itemId = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val itemType = obj["type"]?.jsonPrimitive?.contentOrNull ?: catalog.type
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: itemId

            val tracks = mutableListOf<StreamTrack>()
            val subs = mutableListOf<SubtitleTrack>()
            for (provider in streamProviders.take(4)) {
                val pBase = provider.baseUrl.removeSuffix("/manifest.json").removeSuffix("/")
                val encodedId = URLEncoder.encode(itemId, "UTF-8").replace("+", "%20")
                runCatching {
                    val sBody = httpGetText(client, "$pBase/stream/$itemType/$encodedId.json")
                    val streams = json.parseToJsonElement(sBody).jsonObject["streams"]?.jsonArray.orEmpty()
                    for (sElem in streams) {
                        val sObj = sElem as? JsonObject ?: continue
                        val streamUrl = sObj["url"]?.jsonPrimitive?.contentOrNull?.trim() ?: continue
                        if (!streamUrl.startsWith("http://") && !streamUrl.startsWith("https://")) continue
                        val sName = sObj["name"]?.jsonPrimitive?.contentOrNull?.replace('\n', ' ') ?: provider.displayName
                        val sTitle = (sObj["title"] ?: sObj["description"])?.jsonPrimitive?.contentOrNull
                            ?.lineSequence()?.firstOrNull()?.trim().orEmpty()
                        val protocol = if (streamUrl.contains(".m3u8", ignoreCase = true)) {
                            StreamProtocol.HLS
                        } else {
                            StreamProtocol.HTTP_PROGRESSIVE
                        }
                        tracks.add(
                            StreamTrack(
                                label = listOf(sName, sTitle).filter { it.isNotBlank() }.joinToString(" · "),
                                url = streamUrl,
                                protocol = protocol,
                            ),
                        )
                        sObj["subtitles"]?.jsonArray.orEmpty().forEach { subElem ->
                            val subObj = subElem as? JsonObject ?: return@forEach
                            val subUrl = subObj["url"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                            val lang = subObj["lang"]?.jsonPrimitive?.contentOrNull ?: "und"
                            subs.add(SubtitleTrack(label = lang, language = lang, url = subUrl))
                        }
                    }
                }
            }
            if (tracks.isEmpty()) return@mapNotNull null
            DownloadCandidate(
                id = "stremio:${source.id}:$itemId",
                title = name,
                sourceId = source.id,
                sourceLabel = "Stremio · ${source.displayName}",
                category = SourceCategory.YUMEIRO_CORE,
                tracks = tracks,
                subtitles = subs,
            )
        }
    }

    private fun searchPeerTubeSource(client: OkHttpClient, source: SavedSource, query: String): List<DownloadCandidate> {
        val base = source.baseUrl.trimEnd('/')
        val host = URI(base).host ?: base
        val apiUrl = if (query.isBlank()) {
            "$base/api/v1/videos?count=8&sort=-trending"
        } else {
            val enc = URLEncoder.encode(query, "UTF-8")
            "$base/api/v1/search/videos?search=$enc&count=8"
        }
        val listBody = httpGetText(client, apiUrl)
        val data = json.parseToJsonElement(listBody).jsonObject["data"]?.jsonArray.orEmpty().take(6)
        return data.mapNotNull { elem ->
            val uuid = (elem as? JsonObject)?.get("uuid")?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            runCatching {
                val detailBody = httpGetText(client, "$base/api/v1/videos/$uuid")
                PeerTubeParser.parseVideo(host, detailBody)
            }.getOrNull()?.takeIf { it.tracks.isNotEmpty() }
        }
    }

    private fun searchInternetArchive(client: OkHttpClient, query: String): List<DownloadCandidate> {
        val q = URLEncoder.encode("($query) AND mediatype:(movies OR audio)", "UTF-8")
        val searchUrl = "https://archive.org/advancedsearch.php?q=$q&fl[]=identifier&fl[]=title&rows=6&output=json"
        val body = httpGetText(client, searchUrl)
        val docs = json.parseToJsonElement(body).jsonObject["response"]?.jsonObject?.get("docs")?.jsonArray.orEmpty()
        return docs.mapNotNull { elem ->
            val id = (elem as? JsonObject)?.get("identifier")?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            runCatching {
                val metaJson = httpGetText(client, "https://archive.org/metadata/$id")
                InternetArchiveParser.parseMetadata(id, metaJson)
            }.getOrNull()?.takeIf { it.tracks.isNotEmpty() }
        }
    }

    private fun searchJellyfinSource(
        client: OkHttpClient,
        source: SavedSource,
        token: String,
        query: String,
    ): List<DownloadCandidate> {
        val meta = runCatching { json.decodeFromString(JellyfinMeta.serializer(), source.extraJson) }.getOrNull()
            ?: return emptyList()
        if (token.isBlank()) return emptyList()
        val base = source.baseUrl.trimEnd('/')
        val searchParam = if (query.isNotBlank()) "&searchTerm=${URLEncoder.encode(query, "UTF-8")}" else ""
        val url = "$base/Users/${meta.userId}/Items?Recursive=true&IncludeItemTypes=Movie,Episode,Video,Audio&Limit=20$searchParam"
        val req = Request.Builder()
            .url(url)
            .header("X-Emby-Token", token)
            .build()
        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Jellyfin HTTP ${resp.code}")
            resp.body?.byteStream()?.readAtMost(MAX_PROBE_BYTES)?.toString(Charsets.UTF_8).orEmpty()
        }
        val items = json.parseToJsonElement(body).jsonObject["Items"]?.jsonArray.orEmpty()
        return items.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val itemId = obj["Id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["Name"]?.jsonPrimitive?.contentOrNull ?: itemId
            val container = obj["Container"]?.jsonPrimitive?.contentOrNull ?: "mkv"
            val dlUrl = "$base/Items/$itemId/Download"
            DownloadCandidate(
                id = "jf:${source.id}:$itemId",
                title = name,
                sourceId = source.id,
                sourceLabel = "${source.kindEnum().label} · ${source.displayName}",
                category = SourceCategory.SELF_HOSTED_HTTP,
                profileId = source.id,
                isLan = source.isLan,
                tracks = listOf(
                    StreamTrack(
                        label = "Original ($container)",
                        url = dlUrl,
                        protocol = StreamProtocol.HTTP_PROGRESSIVE,
                        headers = mapOf("X-Emby-Token" to token),
                    ),
                ),
            )
        }
    }

    private fun searchRssSource(client: OkHttpClient, source: SavedSource, query: String): List<DownloadCandidate> {
        val xml = httpGetText(client, source.baseUrl)
        val items = RssAtomFeedParser.parse(source.id, xml)
            .filter { query.isBlank() || it.title.contains(query, ignoreCase = true) }
            .take(25)
        return items.map { item ->
            DownloadCandidate(
                id = "rss:${item.dedupKey.take(12)}",
                title = item.title,
                sourceId = source.id,
                sourceLabel = "RSS · ${source.displayName}",
                category = SourceCategory.FEEDS_PLAYLISTS,
                isLan = source.isLan,
                tracks = listOf(
                    StreamTrack(
                        label = item.mimeType ?: "Enclosure",
                        url = item.enclosureUrl,
                        protocol = StreamProtocol.HTTP_PROGRESSIVE,
                        contentLength = item.declaredLengthBytes,
                    ),
                ),
                subtitles = item.transcriptUrl?.let {
                    listOf(SubtitleTrack("Transcript", "und", it, format = "vtt"))
                }.orEmpty(),
            )
        }
    }

    private fun searchM3uSource(client: OkHttpClient, source: SavedSource, query: String): List<DownloadCandidate> {
        val text = httpGetText(client, source.baseUrl)
        val parsed = M3uParser.parse(text) as? M3uParseResult.VodCatalog ?: return emptyList()
        val entries = parsed.entries
            .filter { query.isBlank() || it.title.contains(query, ignoreCase = true) }
            .take(30)
        return entries.mapIndexed { idx, entry ->
            val proto = if (entry.url.contains(".m3u8", ignoreCase = true)) StreamProtocol.HLS else StreamProtocol.HTTP_PROGRESSIVE
            DownloadCandidate(
                id = "m3u:${source.id}:$idx",
                title = entry.title,
                sourceId = source.id,
                sourceLabel = "M3U · ${source.displayName}",
                category = SourceCategory.FEEDS_PLAYLISTS,
                isLan = source.isLan,
                tracks = listOf(
                    StreamTrack(
                        label = if (proto == StreamProtocol.HLS) "HLS Stream" else "VOD Progressive",
                        url = entry.url,
                        protocol = proto,
                    ),
                ),
            )
        }
    }

    private fun searchAutoindexSource(client: OkHttpClient, source: SavedSource, query: String): List<DownloadCandidate> {
        val html = httpGetText(client, source.baseUrl)
        val httpUrl = source.baseUrl.toHttpUrlOrNull() ?: return emptyList()
        val entries = HttpAutoindexParser.extractMediaLinks(httpUrl, html)
            .filter { query.isBlank() || it.first.contains(query, ignoreCase = true) }
            .take(30)
        return entries.mapIndexed { idx, (name, fileUrl) ->
            DownloadCandidate(
                id = "dir:${source.id}:$idx",
                title = name,
                sourceId = source.id,
                sourceLabel = "Directory · ${source.displayName}",
                category = SourceCategory.SELF_HOSTED_HTTP,
                isLan = source.isLan,
                tracks = listOf(
                    StreamTrack(
                        label = "Direct File",
                        url = fileUrl,
                        protocol = StreamProtocol.HTTP_PROGRESSIVE,
                    ),
                ),
            )
        }
    }

    private data class HttpProbe(val finalUrl: String, val contentType: String, val bodyText: String)

    private fun httpProbe(client: OkHttpClient, url: String): HttpProbe {
        val req = Request.Builder().url(url).header("User-Agent", "YumeDL/1.0").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val ct = resp.header("Content-Type").orEmpty()
            val bodyText = if (ct.startsWith("video/", true) || ct.startsWith("audio/", true)) {
                ""
            } else {
                resp.body?.byteStream()?.readAtMost(MAX_PROBE_BYTES)?.toString(Charsets.UTF_8).orEmpty()
            }
            return HttpProbe(resp.request.url.toString(), ct, bodyText)
        }
    }

    private fun httpGetText(client: OkHttpClient, url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", "YumeDL/1.0").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} for $url")
            return resp.body?.byteStream()?.readAtMost(MAX_PROBE_BYTES)?.toString(Charsets.UTF_8).orEmpty()
        }
    }

    fun extractFilenameFromUrl(url: String): String {
        val path = url.substringBefore('?').substringBefore('#')
        val raw = path.substringAfterLast('/').ifBlank { "media_download" }
        return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    }
}
