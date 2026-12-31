package dev.asfakul.yumedl.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dev.asfakul.yumedl.source.DrmScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okio.buffer
import okio.sink
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class ProgressiveRangeEngine(
    private val transport: TransferTransport,
    private val workerCount: Int = 4,
) {
    suspend fun downloadToPartFile(
        target: TransferTarget,
        partFile: File,
        onChunkProgress: (bytesWritten: Long) -> Unit = {},
    ): RemoteStat = withContext(Dispatchers.IO) {
        val stat = transport.stat(target)
        val total = stat.contentLength

        if (transport.allowsParallelChunks && stat.supportsRandomAccess && total != null && total >= 256 * 1024L) {
            RandomAccessFile(partFile, "rw").use { it.setLength(total) }
            val workers = workerCount.coerceIn(1, 4)
            val chunkSize = (total + workers - 1) / workers

            coroutineScope {
                val jobs = (0 until workers).map { idx ->
                    val start = idx * chunkSize
                    val endExclusive = minOf(total, start + chunkSize)
                    val len = endExclusive - start
                    async(Dispatchers.IO) {
                        if (len <= 0L) return@async
                        val result = transport.openRange(target, offset = start, length = len, ifMatch = stat.validator)
                        result.source.use { src ->
                            if (result.actualOffset == 0L && start > 0L) throw RangeIgnoredException()
                            RandomAccessFile(partFile, "rw").use { raf ->
                                raf.seek(start)
                                val buf = ByteArray(16 * 1024)
                                val buffered = src.buffer()
                                var written = 0L
                                while (written < len) {
                                    val toRead = minOf(buf.size.toLong(), len - written).toInt()
                                    val n = buffered.read(buf, 0, toRead)
                                    if (n < 0) break
                                    raf.write(buf, 0, n)
                                    written += n
                                    onChunkProgress(n.toLong())
                                }
                            }
                        }
                    }
                }
                try {
                    jobs.awaitAll()
                } catch (_: RangeIgnoredException) {
                    singleStreamDownload(target, partFile, onChunkProgress)
                }
            }
        } else {
            singleStreamDownload(target, partFile, onChunkProgress)
        }
        stat
    }

    private suspend fun singleStreamDownload(target: TransferTarget, partFile: File, onChunkProgress: (Long) -> Unit) {
        val result = transport.openRange(target, offset = 0L)
        result.source.use { src ->
            partFile.sink().buffer().use { sink ->
                val buf = ByteArray(16 * 1024)
                val buffered = src.buffer()
                while (true) {
                    val n = buffered.read(buf)
                    if (n < 0) break
                    sink.write(buf, 0, n)
                    onChunkProgress(n.toLong())
                }
            }
        }
    }

    private class RangeIgnoredException : IOException("Server ignored Range header")
}

object HlsSegmentSanitizer {
    private const val TS_SYNC_BYTE: Byte = 0x47
    private const val TS_PACKET_SIZE = 188

    fun stripDisguisedHeader(raw: ByteArray): ByteArray {
        val maxSearch = minOf(raw.size - TS_PACKET_SIZE * 2, 4096)
        if (maxSearch < 0) return raw
        for (i in 0..maxSearch) {
            if (raw[i] == TS_SYNC_BYTE &&
                raw[i + TS_PACKET_SIZE] == TS_SYNC_BYTE &&
                (i + TS_PACKET_SIZE * 2 >= raw.size || raw[i + TS_PACKET_SIZE * 2] == TS_SYNC_BYTE)
            ) {
                return if (i == 0) raw else raw.copyOfRange(i, raw.size)
            }
        }
        return raw
    }

    fun decryptAes128(encrypted: ByteArray, key16: ByteArray, mediaSequence: Long, explicitIv16: ByteArray? = null): ByteArray {
        require(key16.size == 16) { "AES-128 key must be 16 bytes" }
        val iv = explicitIv16 ?: ByteBuffer.allocate(16).putLong(0L).putLong(mediaSequence).array()
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key16, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(encrypted)
    }
}

enum class MuxDecision {
    REMUX_MP4, REMUX_WEBM, FALLBACK_RAW_CONTAINER_WITH_SIDECAR, REJECT_WIDEVINE_DRM,
}

object MediaMuxPipeline {
    private const val PTS_33BIT_MODULUS = 1L shl 33
    private const val ROLLOVER_THRESHOLD = PTS_33BIT_MODULUS / 2

    private val MP4_SAFE_VIDEO = setOf("avc", "h264", "hevc", "h265", "av01", "av1")
    private val MP4_SAFE_AUDIO = setOf("aac", "mp4a", "mp3")
    private val WEBM_SAFE_VIDEO = setOf("vp8", "vp9", "av01", "av1")
    private val WEBM_SAFE_AUDIO = setOf("opus", "vorbis")
    private val FALLBACK_CODECS = setOf("ac-3", "ac3", "ec-3", "eac3", "dts", "dtshd", "truehd", "dvhe", "dvh1")

    fun evaluateCodecGate(videoCodec: String?, audioCodec: String?, drmScheme: DrmScheme): MuxDecision {
        if (drmScheme == DrmScheme.WIDEVINE || drmScheme == DrmScheme.PLAYREADY) return MuxDecision.REJECT_WIDEVINE_DRM
        val v = videoCodec?.lowercase()?.trim()
        val a = audioCodec?.lowercase()?.trim()
        if (v in FALLBACK_CODECS || a in FALLBACK_CODECS) return MuxDecision.FALLBACK_RAW_CONTAINER_WITH_SIDECAR
        if ((v == null || v in MP4_SAFE_VIDEO) && (a == null || a in MP4_SAFE_AUDIO)) return MuxDecision.REMUX_MP4
        if ((v == null || v in WEBM_SAFE_VIDEO) && (a == null || a in WEBM_SAFE_AUDIO)) return MuxDecision.REMUX_WEBM
        return MuxDecision.FALLBACK_RAW_CONTAINER_WITH_SIDECAR
    }

    fun unwrapPtsRollover(previousUnwrappedPts: Long, raw33BitPts: Long): Long {
        val masked = raw33BitPts and (PTS_33BIT_MODULUS - 1)
        val baseWraps = previousUnwrappedPts / PTS_33BIT_MODULUS
        var candidate = baseWraps * PTS_33BIT_MODULUS + masked
        if (previousUnwrappedPts - candidate > ROLLOVER_THRESHOLD) candidate += PTS_33BIT_MODULUS
        return candidate
    }
}

object MediaStoreCommitter {
    fun commitToDownloads(
        context: Context,
        partFile: File,
        displayName: String,
        mimeType: String,
        relativeSubDir: String = "YumeDL",
    ): Uri {
        val safeName = SecurityGuard.sanitizeFilename(displayName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$relativeSubDir")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Failed to create MediaStore.Downloads entry for $safeName")
            var copied = 0L
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    partFile.inputStream().use { input -> copied = input.copyTo(out) }
                } ?: throw IOException("Failed to open output stream for $uri")
                if (copied != partFile.length()) throw IOException("Byte count mismatch on commit")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                return uri
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
        } else {
            val downloadsDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), relativeSubDir).apply { mkdirs() }
            val dest = SecurityGuard.resolveSafeChild(downloadsDir, safeName)
            partFile.copyTo(dest, overwrite = true)
            if (dest.length() != partFile.length()) {
                dest.delete()
                throw IOException("Byte count mismatch on legacy commit")
            }
            return Uri.fromFile(dest)
        }
    }
}

enum class BackgroundExecutionMode { UIDT_JOB_SCHEDULER, WORK_MANAGER_FGS }

object TransferSchedulerPolicy {
    fun selectMode(sdkInt: Int = Build.VERSION.SDK_INT): BackgroundExecutionMode =
        if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) BackgroundExecutionMode.UIDT_JOB_SCHEDULER else BackgroundExecutionMode.WORK_MANAGER_FGS
}
