package dev.asfakul.yumedl.source

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

enum class SourceCategory {
    YUMEIRO_CORE, SELF_HOSTED_HTTP, OPEN_FEDERATED, FEEDS_PLAYLISTS, LAN_BINARY,
}

enum class StreamProtocol {
    HTTP_PROGRESSIVE, HLS, DASH, S3_SIGV4, WEBDAV, SMB, SFTP,
}

enum class DrmScheme {
    NONE, AES_128_CLEAR_KEY, WIDEVINE, PLAYREADY,
}

@Serializable
data class ChecksumHint(val algorithm: String, val hexValue: String)

@Serializable
data class SubtitleTrack(
    val label: String,
    val language: String,
    val url: String,
    val format: String = "srt",
    val headers: Map<String, String> = emptyMap(),
)

@Serializable
data class StreamTrack(
    val label: String,
    val url: String,
    val protocol: StreamProtocol,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val resolutionHeight: Int? = null,
    val contentLength: Long? = null,
    val drmScheme: DrmScheme = DrmScheme.NONE,
    val headers: Map<String, String> = emptyMap(),
    val separateAudioUrl: String? = null,
    val separateAudioHeaders: Map<String, String> = emptyMap(),
    val checksumHint: ChecksumHint? = null,
    val formatFromSource: Boolean = false,
)

@Serializable
data class DownloadCandidate(
    val id: String,
    val title: String,
    val sourceId: String,
    val sourceLabel: String,
    val category: SourceCategory,
    val profileId: String? = null,
    val isLan: Boolean = false,
    val tracks: List<StreamTrack>,
    val subtitles: List<SubtitleTrack> = emptyList(),
    val episodeCount: Int = 1,
    val durationSeconds: Long? = null,
    val description: String? = null,
)

@Serializable
data class SourceProfile(
    val profileId: String,
    val displayName: String,
    val category: SourceCategory,
    val adapterKey: String,
    val baseUrl: String,
    val isLan: Boolean = false,
    val enabled: Boolean = true,
)

interface SourceAdapter {
    val adapterKey: String
    val category: SourceCategory
    fun supportsUrl(url: String): Boolean
    suspend fun resolve(url: String, profile: SourceProfile? = null): List<DownloadCandidate>
}

class SourceConcurrencyGate(maxConcurrent: Int = 4) {
    private val semaphore = Semaphore(maxConcurrent)
    suspend fun <T> limited(block: suspend () -> T): T = semaphore.withPermit { block() }
}

class SourceDiskCache(private val maxEntries: Int = 256) {
    private data class Entry(val payload: String, val expiresAtMs: Long)
    private val map = ConcurrentHashMap<String, Entry>()

    fun put(key: String, payload: String, ttlMs: Long = 10 * 60_000L) {
        if (map.size >= maxEntries) {
            map.keys.take(map.size - maxEntries + 1).forEach { map.remove(it) }
        }
        map[key] = Entry(payload, System.currentTimeMillis() + ttlMs)
    }

    fun get(key: String): String? {
        val entry = map[key] ?: return null
        if (System.currentTimeMillis() > entry.expiresAtMs) {
            map.remove(key)
            return null
        }
        return entry.payload
    }
}

class SourceHub(
    private val adapters: List<SourceAdapter>,
    private val gate: SourceConcurrencyGate = SourceConcurrencyGate(),
) {
    fun matchingAdapters(url: String): List<SourceAdapter> = adapters.filter { it.supportsUrl(url) }

    suspend fun resolveUrl(url: String, profile: SourceProfile? = null): List<DownloadCandidate> = gate.limited {
        val adapter = adapters.firstOrNull {
            (profile != null && it.adapterKey == profile.adapterKey) || it.supportsUrl(url)
        } ?: return@limited emptyList()
        adapter.resolve(url, profile)
    }
}
