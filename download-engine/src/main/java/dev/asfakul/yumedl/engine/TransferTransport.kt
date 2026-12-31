package dev.asfakul.yumedl.engine

import dev.asfakul.yumedl.source.ChecksumHint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Source
import java.io.Closeable
import java.io.IOException

data class TransferTarget(
    val uri: String,
    val profileId: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val isLan: Boolean = false,
    val formatFromSource: Boolean = false,
)

data class RemoteStat(
    val contentLength: Long?,
    val supportsRandomAccess: Boolean,
    val validator: String?,
    val mimeType: String? = null,
    val checksumHint: ChecksumHint? = null,
)

data class ByteReadResult(
    val source: Source,
    val actualOffset: Long,
    val bytesAvailable: Long?,
    val supportsResume: Boolean,
)

interface TransferTransport : Closeable {
    val allowsParallelChunks: Boolean
    suspend fun stat(target: TransferTarget): RemoteStat
    suspend fun openRange(
        target: TransferTarget,
        offset: Long,
        length: Long? = null,
        ifMatch: String? = null,
    ): ByteReadResult
}

class OkHttpTransport(
    private val client: OkHttpClient,
) : TransferTransport {

    override val allowsParallelChunks: Boolean = true

    override suspend fun stat(target: TransferTarget): RemoteStat = withContext(Dispatchers.IO) {
        if (target.formatFromSource) {
            return@withContext RemoteStat(contentLength = null, supportsRandomAccess = false, validator = null)
        }
        val probeReq = Request.Builder()
            .url(target.uri)
            .header("Range", "bytes=0-0")
            .apply { target.headers.forEach { (k, v) -> header(k, v) } }
            .build()

        client.newCall(probeReq).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) {
                throw IOException("HTTP ${resp.code} while probing ${target.uri}")
            }
            val etag = resp.header("ETag") ?: resp.header("Last-Modified")
            val totalFromRange = parseContentRangeTotal(resp.header("Content-Range"))
            val is206Valid = resp.code == 206 && totalFromRange != null
            val contentLength = totalFromRange ?: resp.header("Content-Length")?.toLongOrNull()

            RemoteStat(
                contentLength = contentLength,
                supportsRandomAccess = is206Valid && !etag.isNullOrBlank(),
                validator = etag,
                mimeType = resp.header("Content-Type"),
            )
        }
    }

    override suspend fun openRange(
        target: TransferTarget,
        offset: Long,
        length: Long?,
        ifMatch: String?,
    ): ByteReadResult = withContext(Dispatchers.IO) {
        val reqBuilder = Request.Builder()
            .url(target.uri)
            .apply { target.headers.forEach { (k, v) -> header(k, v) } }

        if (offset > 0L || length != null) {
            val end = if (length != null) (offset + length - 1).toString() else ""
            reqBuilder.header("Range", "bytes=$offset-$end")
        }
        if (!ifMatch.isNullOrBlank() && offset > 0L) {
            reqBuilder.header("If-Range", ifMatch)
        }

        val resp = client.newCall(reqBuilder.build()).execute()
        if (resp.code == 401 || resp.code == 403 || resp.code == 410) {
            resp.close()
            throw TokenExpiredException(resp.code, "Expired media URL (HTTP ${resp.code})")
        }
        if (!resp.isSuccessful && resp.code != 206) {
            val code = resp.code
            resp.close()
            throw IOException("HTTP $code reading ${target.uri}")
        }
        val body = resp.body ?: run {
            resp.close()
            throw IOException("Empty HTTP body for ${target.uri}")
        }

        if (resp.code == 206) {
            val rangeStart = parseContentRangeStart(resp.header("Content-Range")) ?: offset
            ByteReadResult(
                source = body.source(),
                actualOffset = rangeStart,
                bytesAvailable = body.contentLength().takeIf { it >= 0L },
                supportsResume = true,
            )
        } else {
            ByteReadResult(
                source = body.source(),
                actualOffset = 0L,
                bytesAvailable = body.contentLength().takeIf { it >= 0L },
                supportsResume = false,
            )
        }
    }

    override fun close() = Unit

    companion object {
        private val CONTENT_RANGE_REGEX = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

        fun parseContentRangeTotal(header: String?): Long? =
            header?.let { CONTENT_RANGE_REGEX.find(it) }?.groupValues?.getOrNull(3)?.toLongOrNull()

        fun parseContentRangeStart(header: String?): Long? =
            header?.let { CONTENT_RANGE_REGEX.find(it) }?.groupValues?.getOrNull(1)?.toLongOrNull()
    }
}

class TokenExpiredException(val httpCode: Int, message: String) : IOException(message)
