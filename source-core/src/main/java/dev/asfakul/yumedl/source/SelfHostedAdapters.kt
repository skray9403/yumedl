package dev.asfakul.yumedl.source

import okhttp3.HttpUrl
import okhttp3.Request
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object S3SigV4Signer {
    private val AMZ_DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    private val DATE_STAMP_FMT = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC)
    const val UNSIGNED_PAYLOAD = "UNSIGNED-PAYLOAD"

    fun sign(
        request: Request,
        accessKeyId: String,
        secretAccessKey: String,
        region: String = "auto",
        service: String = "s3",
        nowUtc: ZonedDateTime = ZonedDateTime.now(ZoneOffset.UTC),
    ): Request {
        val amzDate = AMZ_DATE_FMT.format(nowUtc)
        val dateStamp = DATE_STAMP_FMT.format(nowUtc)
        val url = request.url
        val hostHeader = if ((url.scheme == "https" && url.port == 443) || (url.scheme == "http" && url.port == 80)) {
            url.host
        } else {
            "${url.host}:${url.port}"
        }

        val canonicalUri = if (url.encodedPath.isEmpty()) "/" else url.encodedPath
        val canonicalQuery = canonicalQueryString(url)
        val canonicalHeaders = "host:$hostHeader\nx-amz-content-sha256:$UNSIGNED_PAYLOAD\nx-amz-date:$amzDate\n"
        val signedHeaders = "host;x-amz-content-sha256;x-amz-date"

        val canonicalRequest = buildString {
            append(request.method).append('\n')
            append(canonicalUri).append('\n')
            append(canonicalQuery).append('\n')
            append(canonicalHeaders).append('\n')
            append(signedHeaders).append('\n')
            append(UNSIGNED_PAYLOAD)
        }

        val credentialScope = "$dateStamp/$region/$service/aws4_request"
        val stringToSign = "AWS4-HMAC-SHA256\n$amzDate\n$credentialScope\n${sha256Hex(canonicalRequest)}"
        val signingKey = deriveSigningKey(secretAccessKey, dateStamp, region, service)
        val signature = hmacSha256(signingKey, stringToSign).toHex()

        val authorization =
            "AWS4-HMAC-SHA256 Credential=$accessKeyId/$credentialScope, SignedHeaders=$signedHeaders, Signature=$signature"

        return request.newBuilder()
            .header("Host", hostHeader)
            .header("x-amz-date", amzDate)
            .header("x-amz-content-sha256", UNSIGNED_PAYLOAD)
            .header("Authorization", authorization)
            .build()
    }

    fun checksumHintFromETag(rawETag: String?): ChecksumHint? {
        val cleaned = rawETag?.trim()?.trim('"') ?: return null
        if (cleaned.isEmpty() || cleaned.contains('-')) return null
        if (!cleaned.matches(Regex("^[0-9a-fA-F]{32}$"))) return null
        return ChecksumHint("MD5", cleaned.lowercase(Locale.US))
    }

    private fun canonicalQueryString(url: HttpUrl): String {
        if (url.querySize == 0) return ""
        val pairs = mutableListOf<Pair<String, String>>()
        for (i in 0 until url.querySize) {
            val name = awsEncode(url.queryParameterName(i))
            val value = awsEncode(url.queryParameterValue(i) ?: "")
            pairs.add(name to value)
        }
        return pairs.sortedWith(compareBy({ it.first }, { it.second }))
            .joinToString("&") { "${it.first}=${it.second}" }
    }

    private fun awsEncode(input: String): String =
        URLEncoder.encode(input, "UTF-8").replace("+", "%20").replace("*", "%2A").replace("%7E", "~")

    private fun deriveSigningKey(secretKey: String, dateStamp: String, region: String, service: String): ByteArray {
        val kDate = hmacSha256("AWS4$secretKey".toByteArray(Charsets.UTF_8), dateStamp)
        val kRegion = hmacSha256(kDate, region)
        val kService = hmacSha256(kRegion, service)
        return hmacSha256(kService, "aws4_request")
    }

    private fun hmacSha256(key: ByteArray, data: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8))
    }

    private fun sha256Hex(data: String): String =
        MessageDigest.getInstance("SHA-256").digest(data.toByteArray(Charsets.UTF_8)).toHex()

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

object NextcloudWebDavHelper {
    fun buildPropfindHeaders(isPublicShare: Boolean, basicAuthHeader: String? = null): Map<String, String> = buildMap {
        put("Depth", "1")
        if (isPublicShare) put("X-Requested-With", "XMLHttpRequest")
        if (!basicAuthHeader.isNullOrBlank()) put("Authorization", basicAuthHeader)
    }
}

object OpenSubsonicAuth {
    fun buildDownloadUrl(
        baseUrl: String,
        itemId: String,
        apiKey: String? = null,
        username: String? = null,
        password: String? = null,
        salt: String = "yumedl01",
    ): String {
        val cleanBase = baseUrl.trimEnd('/')
        val baseParams = "id=${URLEncoder.encode(itemId, "UTF-8")}&v=1.16.1&c=YumeDL&f=json"
        if (!apiKey.isNullOrBlank()) {
            return "$cleanBase/rest/download.view?$baseParams&apiKey=${URLEncoder.encode(apiKey, "UTF-8")}"
        }
        val user = requireNotNull(username) { "username required when apiKey is absent" }
        val pass = requireNotNull(password) { "password required when apiKey is absent" }
        val token = md5Hex(pass + salt)
        return "$cleanBase/rest/download.view?$baseParams&u=${URLEncoder.encode(user, "UTF-8")}&t=$token&s=$salt"
    }

    fun md5Hex(input: String): String =
        MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}

object HttpAutoindexParser {
    private val HREF_REGEX = Regex("""href\s*=\s*["']([^"'#?]+)["']""", RegexOption.IGNORE_CASE)
    private val MEDIA_EXTENSIONS = setOf("mp4", "mkv", "webm", "ts", "m4v", "mov", "flac", "mp3", "opus", "m4a", "srt", "vtt")

    fun extractMediaLinks(baseUrl: HttpUrl, html: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        for (match in HREF_REGEX.findAll(html)) {
            val href = match.groupValues[1].trim()
            if (href.isEmpty() || href.startsWith("..") || href.endsWith("/") || href.contains("..")) continue
            val ext = href.substringAfterLast('.', "").lowercase(Locale.US)
            if (ext !in MEDIA_EXTENSIONS) continue
            val resolved = baseUrl.resolve(href) ?: continue
            if (resolved.scheme != "https" && resolved.scheme != "http") continue
            val name = resolved.pathSegments.lastOrNull()?.ifBlank { href } ?: href
            out.add(name to resolved.toString())
        }
        return out.distinctBy { it.second }
    }
}
