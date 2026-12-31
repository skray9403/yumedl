package dev.asfakul.yumedl.source

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.net.URLEncoder
import java.security.MessageDigest

object HardenedXmlParser {
    private const val FEATURE_DISALLOW_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl"
    const val MAX_XML_BYTES = 5 * 1024 * 1024
    const val MAX_DEPTH = 32

    fun createParser(xml: String): XmlPullParser {
        require(xml.toByteArray(Charsets.UTF_8).size <= MAX_XML_BYTES) {
            "XML payload exceeds ${MAX_XML_BYTES / (1024 * 1024)} MB safety cap"
        }
        if (xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true)) {
            throw SecurityException("Blocked XML DOCTYPE/ENTITY declaration (XXE/entity expansion protection)")
        }
        val factory = XmlPullParserFactory.newInstance().apply {
            isNamespaceAware = true
        }
        return factory.newPullParser().apply {
            runCatching { setFeature(FEATURE_DISALLOW_DOCTYPE, true) }
            runCatching { setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            setInput(StringReader(xml))
        }
    }
}

object InternetArchiveParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val EXCLUDED_FORMATS = setOf("Metadata", "Thumbnail", "Archive BitTorrent", "Item Tile", "JSON")

    fun parseMetadata(identifier: String, metadataJson: String): DownloadCandidate {
        val root = json.parseToJsonElement(metadataJson).jsonObject
        val meta = root["metadata"]?.jsonObject
        val title = meta?.get("title")?.jsonPrimitive?.contentOrNull ?: identifier
        val files = root["files"]?.jsonArray.orEmpty()

        val tracks = mutableListOf<StreamTrack>()
        val subs = mutableListOf<SubtitleTrack>()

        for (elem in files) {
            val obj = elem.jsonObject
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: continue
            val format = obj["format"]?.jsonPrimitive?.contentOrNull ?: ""
            if (format in EXCLUDED_FORMATS || format.contains("Thumb", ignoreCase = true)) continue

            val encodedName = name.split('/').joinToString("/") { seg ->
                URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
            }
            val url = "https://archive.org/download/$identifier/$encodedName"
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext in setOf("srt", "vtt", "ass")) {
                subs.add(SubtitleTrack(label = name, language = "und", url = url, format = ext))
                continue
            }
            if (ext !in setOf("mp4", "mkv", "webm", "ogv", "mp3", "flac", "ogg", "m4a")) continue

            val checksum = obj["sha1"]?.jsonPrimitive?.contentOrNull?.let { ChecksumHint("SHA-1", it) }
                ?: obj["md5"]?.jsonPrimitive?.contentOrNull?.let { ChecksumHint("MD5", it) }

            tracks.add(
                StreamTrack(
                    label = "$format ($name)",
                    url = url,
                    protocol = StreamProtocol.HTTP_PROGRESSIVE,
                    contentLength = obj["size"]?.jsonPrimitive?.longOrNull,
                    checksumHint = checksum,
                ),
            )
        }

        return DownloadCandidate(
            id = "ia:$identifier",
            title = title,
            sourceId = "internet_archive",
            sourceLabel = "Internet Archive",
            category = SourceCategory.OPEN_FEDERATED,
            tracks = tracks,
            subtitles = subs,
        )
    }
}

object PeerTubeParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseVideo(instanceHost: String, videoJson: String): DownloadCandidate {
        val root = json.parseToJsonElement(videoJson).jsonObject
        val uuid = root["uuid"]?.jsonPrimitive?.contentOrNull ?: "unknown"
        val title = root["name"]?.jsonPrimitive?.contentOrNull ?: uuid
        val duration = root["duration"]?.jsonPrimitive?.longOrNull

        val tracks = mutableListOf<StreamTrack>()
        for (elem in root["files"]?.jsonArray.orEmpty()) {
            val obj = elem.jsonObject
            val fileUrl = obj["fileUrl"]?.jsonPrimitive?.contentOrNull ?: continue
            val res = obj["resolution"]?.jsonObject?.get("id")?.jsonPrimitive?.intOrNull
            val size = obj["size"]?.jsonPrimitive?.longOrNull
            tracks.add(
                StreamTrack(
                    label = "${res ?: 0}p Progressive",
                    url = fileUrl,
                    protocol = StreamProtocol.HTTP_PROGRESSIVE,
                    resolutionHeight = res,
                    contentLength = size,
                ),
            )
        }

        if (tracks.isEmpty()) {
            for (elem in root["streamingPlaylists"]?.jsonArray.orEmpty()) {
                val obj = elem.jsonObject
                val type = obj["type"]?.jsonPrimitive?.intOrNull
                val playlistUrl = obj["playlistUrl"]?.jsonPrimitive?.contentOrNull ?: continue
                if (type == 1) {
                    tracks.add(StreamTrack(label = "HLS Master (media3-muxer)", url = playlistUrl, protocol = StreamProtocol.HLS))
                }
            }
        }

        return DownloadCandidate(
            id = "peertube:$instanceHost:$uuid",
            title = title,
            sourceId = "peertube_$instanceHost",
            sourceLabel = "PeerTube · $instanceHost",
            category = SourceCategory.OPEN_FEDERATED,
            tracks = tracks.sortedByDescending { it.resolutionHeight ?: 0 },
            durationSeconds = duration,
        )
    }
}

data class FeedAutoDownloadPolicy(
    val unmeteredOnly: Boolean = true,
    val maxNewItemsPerPoll: Int = 5,
    val maxSingleFileBytes: Long = 1024L * 1024L * 1024L,
    val minFreeSpaceBytes: Long = 2L * 1024L * 1024L * 1024L,
    val dailyByteBudget: Long = 5L * 1024L * 1024L * 1024L,
)

data class RssEnclosureItem(
    val dedupKey: String,
    val title: String,
    val enclosureUrl: String,
    val declaredLengthBytes: Long?,
    val mimeType: String?,
    val transcriptUrl: String? = null,
)

object RssAtomFeedParser {
    fun parse(feedId: String, xml: String): List<RssEnclosureItem> {
        val parser = HardenedXmlParser.createParser(xml)
        val items = mutableListOf<RssEnclosureItem>()
        var inItem = false
        var title = ""
        var guid = ""
        var enclosureUrl: String? = null
        var enclosureLen: Long? = null
        var enclosureType: String? = null
        var transcriptUrl: String? = null

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (parser.depth > HardenedXmlParser.MAX_DEPTH) {
                throw SecurityException("XML nesting depth exceeded ${HardenedXmlParser.MAX_DEPTH}")
            }
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name.lowercase()) {
                        "item", "entry" -> {
                            inItem = true; title = ""; guid = ""
                            enclosureUrl = null; enclosureLen = null; enclosureType = null; transcriptUrl = null
                        }
                        "title" -> if (inItem) title = parser.nextText().trim()
                        "guid", "id" -> if (inItem) guid = parser.nextText().trim()
                        "enclosure" -> if (inItem) {
                            enclosureUrl = parser.getAttributeValue(null, "url")
                            enclosureLen = parser.getAttributeValue(null, "length")?.toLongOrNull()
                            enclosureType = parser.getAttributeValue(null, "type")
                        }
                        "link" -> if (inItem && parser.getAttributeValue(null, "rel") == "enclosure") {
                            enclosureUrl = parser.getAttributeValue(null, "href")
                            enclosureLen = parser.getAttributeValue(null, "length")?.toLongOrNull()
                            enclosureType = parser.getAttributeValue(null, "type")
                        }
                        "transcript" -> if (inItem) transcriptUrl = parser.getAttributeValue(null, "url")
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name.lowercase()
                    if (tag == "item" || tag == "entry") {
                        val url = enclosureUrl
                        if (inItem && url != null && url.startsWith("https://", ignoreCase = true)) {
                            val keySource = guid.ifBlank { url }
                            val hash = MessageDigest.getInstance("SHA-256")
                                .digest("$feedId|$keySource".toByteArray(Charsets.UTF_8))
                                .joinToString("") { "%02x".format(it) }
                            items.add(
                                RssEnclosureItem(
                                    dedupKey = hash,
                                    title = title.ifBlank { "Untitled Episode" },
                                    enclosureUrl = url,
                                    declaredLengthBytes = enclosureLen,
                                    mimeType = enclosureType,
                                    transcriptUrl = transcriptUrl,
                                ),
                            )
                        }
                        inItem = false
                    }
                }
            }
            event = parser.next()
        }
        return items
    }

    fun selectBoundedAutoDownloads(
        items: List<RssEnclosureItem>,
        alreadySeenKeys: Set<String>,
        policy: FeedAutoDownloadPolicy,
        isUnmeteredNetwork: Boolean,
        availableFreeBytes: Long,
        bytesDownloadedToday: Long,
    ): List<RssEnclosureItem> {
        if (policy.unmeteredOnly && !isUnmeteredNetwork) return emptyList()
        if (availableFreeBytes < policy.minFreeSpaceBytes) return emptyList()
        var remainingBudget = (policy.dailyByteBudget - bytesDownloadedToday).coerceAtLeast(0L)
        val selected = mutableListOf<RssEnclosureItem>()

        for (item in items) {
            if (selected.size >= policy.maxNewItemsPerPoll) break
            if (item.dedupKey in alreadySeenKeys) continue
            val estSize = item.declaredLengthBytes ?: 0L
            if (estSize > policy.maxSingleFileBytes) continue
            if (estSize > remainingBudget) continue
            selected.add(item)
            remainingBudget -= estSize
        }
        return selected
    }
}
