package dev.asfakul.yumedl.engine

import android.content.Context
import dev.asfakul.yumedl.network.NetworkClient
import dev.asfakul.yumedl.network.readAtMost
import dev.asfakul.yumedl.source.DownloadCandidate
import dev.asfakul.yumedl.source.StreamProtocol
import dev.asfakul.yumedl.source.StreamTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class ActiveDownloadItem(
    val jobId: String,
    val title: String,
    val sourceLabel: String,
    val targetUri: String,
    val outputFilename: String,
    val protocol: StreamProtocol,
    val isLan: Boolean,
    val headers: Map<String, String> = emptyMap(),
    val state: JobState,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val statusNote: String = "",
    val savedUri: String? = null,
) {
    val progress: Float
        get() = when {
            state == JobState.COMPLETED -> 1f
            totalBytes > 0L -> (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

/**
 * Application-scoped real download manager wiring OkHttpTransport, ProgressiveRangeEngine,
 * HlsSegmentSanitizer, DownloadLedger (SQLite), and MediaStoreCommitter (Downloads/YumeDL).
 */
class DownloadManager(context: Context) {
    private val appContext = context.applicationContext
    private val ledger = DownloadLedger(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val partsDir = File(appContext.cacheDir, "yumedl_parts").apply { mkdirs() }

    private val _items = MutableStateFlow<List<ActiveDownloadItem>>(emptyList())
    val items: StateFlow<List<ActiveDownloadItem>> = _items.asStateFlow()

    init {
        hydrateFromLedger()
    }

    private fun hydrateFromLedger() {
        val persisted = runCatching { ledger.listJobs() }.getOrDefault(emptyList())
        _items.value = persisted.map { rec ->
            // Any job left RUNNING across process death resumes as PAUSED until user taps Resume
            val safeState = if (rec.state == JobState.RUNNING || rec.state == JobState.QUEUED) {
                JobState.PAUSED
            } else {
                rec.state
            }
            ActiveDownloadItem(
                jobId = rec.jobId,
                title = rec.title,
                sourceLabel = rec.sourceLabel,
                targetUri = rec.targetUri,
                outputFilename = rec.outputFilename,
                protocol = if (rec.targetUri.contains(".m3u8", ignoreCase = true)) StreamProtocol.HLS else StreamProtocol.HTTP_PROGRESSIVE,
                isLan = false,
                state = safeState,
                downloadedBytes = rec.downloadedBytes,
                totalBytes = rec.totalBytes,
                statusNote = when (safeState) {
                    JobState.COMPLETED -> "Saved to Downloads/YumeDL/${rec.outputFilename}"
                    JobState.PAUSED -> "Paused — tap to resume"
                    JobState.FAILED -> "Failed — tap to retry"
                    else -> ""
                },
            )
        }
    }

    fun enqueue(candidate: DownloadCandidate, track: StreamTrack): ActiveDownloadItem {
        val jobId = "dl_${UUID.randomUUID().toString().take(10)}"
        val ext = resolveExtension(track)
        val baseTitle = SecurityGuard.sanitizeFilename(candidate.title)
        val outputFilename = if (baseTitle.endsWith(".$ext", ignoreCase = true)) baseTitle else "$baseTitle.$ext"

        val item = ActiveDownloadItem(
            jobId = jobId,
            title = candidate.title,
            sourceLabel = candidate.sourceLabel,
            targetUri = track.url,
            outputFilename = outputFilename,
            protocol = track.protocol,
            isLan = candidate.isLan,
            headers = track.headers,
            state = JobState.QUEUED,
            totalBytes = track.contentLength ?: 0L,
            statusNote = "Starting…",
        )

        ledger.upsertJob(
            DownloadJobRecord(
                jobId = jobId,
                title = item.title,
                sourceLabel = item.sourceLabel,
                targetUri = item.targetUri,
                profileId = candidate.profileId,
                validator = null,
                totalBytes = item.totalBytes,
                downloadedBytes = 0L,
                state = JobState.QUEUED,
                outputFilename = outputFilename,
            ),
        )

        _items.update { listOf(item) + it }
        startJob(item)
        return item
    }

    fun pause(jobId: String) {
        activeJobs.remove(jobId)?.cancel()
        updateItem(jobId) {
            it.copy(state = JobState.PAUSED, speedBytesPerSec = 0L, statusNote = "Paused")
        }
        val cur = _items.value.firstOrNull { it.jobId == jobId } ?: return
        runCatching { ledger.updateProgress(jobId, cur.downloadedBytes, cur.totalBytes, JobState.PAUSED) }
    }

    fun resumeOrRetry(jobId: String) {
        val cur = _items.value.firstOrNull { it.jobId == jobId } ?: return
        if (cur.state == JobState.RUNNING || cur.state == JobState.COMPLETED) return
        val restarted = cur.copy(state = JobState.QUEUED, statusNote = "Connecting…")
        updateItem(jobId) { restarted }
        startJob(restarted)
    }

    fun cancelAndRemove(jobId: String) {
        activeJobs.remove(jobId)?.cancel()
        File(partsDir, "$jobId.part").delete()
        runCatching { ledger.deleteJob(jobId) }
        _items.update { list -> list.filterNot { it.jobId == jobId } }
    }

    private fun startJob(item: ActiveDownloadItem) {
        activeJobs[item.jobId]?.cancel()
        val job = scope.launch {
            val partFile = File(partsDir, "${item.jobId}.part")
            try {
                updateItem(item.jobId) { it.copy(state = JobState.RUNNING, statusNote = "Connecting…") }
                val client = if (item.isLan) NetworkClient.lan(appContext) else NetworkClient.remote(appContext)

                if (item.protocol == StreamProtocol.HLS) {
                    downloadHls(item, client, partFile)
                } else {
                    downloadProgressive(item, client, partFile)
                }

                updateItem(item.jobId) { it.copy(state = JobState.MUXING, speedBytesPerSec = 0L, statusNote = "Saving to Downloads/YumeDL…") }
                val mime = mimeTypeFor(item.outputFilename)
                val uri = MediaStoreCommitter.commitToDownloads(
                    context = appContext,
                    partFile = partFile,
                    displayName = item.outputFilename,
                    mimeType = mime,
                    relativeSubDir = "YumeDL",
                )
                val finalSize = partFile.length()
                partFile.delete()

                ledger.updateProgress(item.jobId, finalSize, finalSize, JobState.COMPLETED)
                updateItem(item.jobId) {
                    it.copy(
                        state = JobState.COMPLETED,
                        downloadedBytes = finalSize,
                        totalBytes = finalSize,
                        speedBytesPerSec = 0L,
                        savedUri = uri.toString(),
                        statusNote = "Saved to Downloads/YumeDL/${item.outputFilename}",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = t.message?.take(100) ?: t.javaClass.simpleName
                val cur = _items.value.firstOrNull { it.jobId == item.jobId }
                runCatching {
                    ledger.updateProgress(item.jobId, cur?.downloadedBytes ?: 0L, cur?.totalBytes ?: 0L, JobState.FAILED)
                }
                updateItem(item.jobId) {
                    it.copy(state = JobState.FAILED, speedBytesPerSec = 0L, statusNote = "Error: $msg")
                }
            } finally {
                activeJobs.remove(item.jobId)
            }
        }
        activeJobs[item.jobId] = job
    }

    private suspend fun downloadProgressive(item: ActiveDownloadItem, client: OkHttpClient, partFile: File) {
        val transport = OkHttpTransport(client)
        val engine = ProgressiveRangeEngine(transport, workerCount = 4)
        val target = TransferTarget(
            uri = item.targetUri,
            headers = item.headers,
            isLan = item.isLan,
        )
        val downloaded = AtomicLong(0L)
        var lastUiTick = System.currentTimeMillis()
        var lastDbTick = lastUiTick
        var lastBytesSnapshot = 0L
        var knownTotal = item.totalBytes

        val stat = engine.downloadToPartFile(target, partFile) { delta ->
            val current = downloaded.addAndGet(delta)
            val now = System.currentTimeMillis()
            val dt = now - lastUiTick
            if (dt >= 350L) {
                val deltaSinceTick = (current - lastBytesSnapshot).coerceAtLeast(0L)
                val speed = (deltaSinceTick * 1000L) / dt.coerceAtLeast(1L)
                lastUiTick = now
                lastBytesSnapshot = current
                updateItem(item.jobId) {
                    it.copy(
                        state = JobState.RUNNING,
                        downloadedBytes = current,
                        totalBytes = maxOf(it.totalBytes, knownTotal),
                        speedBytesPerSec = speed,
                        statusNote = formatProgressNote(current, maxOf(it.totalBytes, knownTotal), speed),
                    )
                }
            }
            if (now - lastDbTick >= 2000L) {
                lastDbTick = now
                runCatching { ledger.updateProgress(item.jobId, current, knownTotal, JobState.RUNNING) }
            }
        }
        knownTotal = stat.contentLength ?: partFile.length()
        updateItem(item.jobId) { it.copy(downloadedBytes = partFile.length(), totalBytes = knownTotal) }
    }

    private fun downloadHls(item: ActiveDownloadItem, client: OkHttpClient, partFile: File) {
        val playlistText = fetchText(client, item.targetUri, item.headers)
        var mediaPlaylistUrl = item.targetUri
        var mediaPlaylistText = playlistText

        // If master playlist, pick highest-bandwidth variant
        if (playlistText.contains("#EXT-X-STREAM-INF")) {
            val variantUrl = selectBestVariant(item.targetUri, playlistText)
                ?: throw IOException("No playable HLS variant found")
            mediaPlaylistUrl = variantUrl
            mediaPlaylistText = fetchText(client, variantUrl, item.headers)
        }

        val segmentUrls = extractHlsSegments(mediaPlaylistUrl, mediaPlaylistText)
        if (segmentUrls.isEmpty()) throw IOException("HLS playlist contains no downloadable segments")

        val totalSegments = segmentUrls.size
        var totalBytesWritten = 0L
        var lastTick = System.currentTimeMillis()
        var lastBytes = 0L

        FileOutputStream(partFile).use { out ->
            segmentUrls.forEachIndexed { idx, segUrl ->
                val req = Request.Builder()
                    .url(segUrl)
                    .apply { item.headers.forEach { (k, v) -> header(k, v) } }
                    .build()
                val raw = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HLS segment HTTP ${resp.code}")
                    resp.body?.bytes() ?: throw IOException("Empty HLS segment")
                }
                val clean = HlsSegmentSanitizer.stripDisguisedHeader(raw)
                out.write(clean)
                totalBytesWritten += clean.size

                val now = System.currentTimeMillis()
                val dt = (now - lastTick).coerceAtLeast(1L)
                val speed = if (dt >= 300L) {
                    val s = ((totalBytesWritten - lastBytes).coerceAtLeast(0L) * 1000L) / dt
                    lastTick = now
                    lastBytes = totalBytesWritten
                    s
                } else {
                    0L
                }
                val estTotal = if (idx > 0) (totalBytesWritten * totalSegments) / (idx + 1) else totalBytesWritten * totalSegments
                updateItem(item.jobId) {
                    it.copy(
                        state = JobState.RUNNING,
                        downloadedBytes = totalBytesWritten,
                        totalBytes = maxOf(estTotal, totalBytesWritten),
                        speedBytesPerSec = if (speed > 0L) speed else it.speedBytesPerSec,
                        statusNote = "HLS segment ${idx + 1}/$totalSegments · ${formatBytes(totalBytesWritten)}",
                    )
                }
            }
        }
    }

    private fun fetchText(client: OkHttpClient, url: String, headers: Map<String, String>): String {
        val req = Request.Builder()
            .url(url)
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} fetching playlist")
            resp.body?.byteStream()?.readAtMost(2 * 1024 * 1024)?.toString(Charsets.UTF_8).orEmpty()
        }
    }

    private fun selectBestVariant(masterUrl: String, text: String): String? {
        val lines = text.lineSequence().map { it.trim() }.toList()
        var bestBandwidth = -1L
        var bestUrl: String? = null
        var pendingBw = 0L
        for (line in lines) {
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                pendingBw = Regex("""BANDWIDTH=(\d+)""").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            } else if (line.isNotEmpty() && !line.startsWith("#")) {
                val resolved = resolveRelativeUrl(masterUrl, line)
                if (resolved != null && pendingBw >= bestBandwidth) {
                    bestBandwidth = pendingBw
                    bestUrl = resolved
                }
                pendingBw = 0L
            }
        }
        return bestUrl
    }

    private fun extractHlsSegments(playlistUrl: String, text: String): List<String> {
        val out = mutableListOf<String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val resolved = resolveRelativeUrl(playlistUrl, line) ?: continue
            out.add(resolved)
        }
        return out
    }

    private fun resolveRelativeUrl(base: String, ref: String): String? {
        val resolved = runCatching { URI(base).resolve(ref).toString() }.getOrNull() ?: return null
        return resolved.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }

    private fun updateItem(jobId: String, transform: (ActiveDownloadItem) -> ActiveDownloadItem) {
        _items.update { list -> list.map { if (it.jobId == jobId) transform(it) else it } }
    }

    private fun resolveExtension(track: StreamTrack): String {
        if (track.protocol == StreamProtocol.HLS) return "ts"
        val cleanPath = track.url.substringBefore('?').substringBefore('#')
        val ext = cleanPath.substringAfterLast('.', "").lowercase()
        return if (ext in setOf("mp4", "mkv", "webm", "mov", "mp3", "m4a", "flac", "ogg", "opus", "wav", "zip", "cs3", "ts")) {
            ext
        } else {
            "mp4"
        }
    }

    private fun mimeTypeFor(filename: String): String = when (filename.substringAfterLast('.', "").lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "ts" -> "video/mp2t"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "flac" -> "audio/flac"
        "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "zip", "cs3" -> "application/zip"
        else -> "application/octet-stream"
    }

    companion object {
        @Volatile private var instance: DownloadManager? = null

        fun getInstance(context: Context): DownloadManager =
            instance ?: synchronized(this) {
                instance ?: DownloadManager(context).also { instance = it }
            }

        fun formatBytes(bytes: Long): String = when {
            bytes >= 1024L * 1024L * 1024L -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> "%.0f KB".format(bytes / 1024.0)
            else -> "$bytes B"
        }

        fun formatProgressNote(downloaded: Long, total: Long, speedBps: Long): String {
            val sizePart = if (total > 0L) "${formatBytes(downloaded)} / ${formatBytes(total)}" else formatBytes(downloaded)
            val speedPart = if (speedBps > 0L) " · ${formatBytes(speedBps)}/s" else ""
            return "$sizePart$speedPart"
        }
    }
}
