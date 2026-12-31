package dev.asfakul.yumedl.engine

import java.io.File
import java.net.URI
import java.util.Locale

object SecurityGuard {
    private val BIDI_AND_CONTROL = Regex("""[\u0000-\u001F\u007F\u202A-\u202E\u2066-\u2069]""")
    private val FORBIDDEN_CHARS = Regex("""[<>:"/\\|?*]""")

    fun validateUrlScheme(url: String, allowCleartextLan: Boolean): Result<URI> = runCatching {
        val uri = URI(url.trim())
        val scheme = uri.scheme?.lowercase(Locale.US) ?: throw SecurityException("Missing URL scheme")
        when (scheme) {
            "https" -> uri
            "http" -> {
                if (!allowCleartextLan) throw SecurityException("Cleartext http:// is allowed only for explicit LAN profiles")
                uri
            }
            else -> throw SecurityException("Blocked disallowed URL scheme: $scheme")
        }
    }

    fun sanitizeFilename(rawName: String, fallback: String = "download.bin"): String {
        var cleaned = rawName
            .replace("%2e", "", ignoreCase = true)
            .replace("%2f", "_", ignoreCase = true)
            .replace("%5c", "_", ignoreCase = true)
            .replace('\\', '/')
            .substringAfterLast('/')
            .replace(BIDI_AND_CONTROL, "")
            .replace("..", "")
            .replace(FORBIDDEN_CHARS, "_")
            .trim()
            .trimStart('.')
        if (cleaned.isEmpty()) cleaned = fallback
        return cleaned.take(180)
    }

    fun resolveSafeChild(rootDir: File, rawFilename: String): File {
        val safeName = sanitizeFilename(rawFilename)
        val rootCanonical = rootDir.canonicalFile
        val child = File(rootCanonical, safeName).canonicalFile
        val rootPrefix = rootCanonical.path.trimEnd(File.separatorChar) + File.separatorChar
        if (!child.path.startsWith(rootPrefix)) {
            throw SecurityException("Path traversal detected for filename: $rawFilename")
        }
        return child
    }

    fun detectContainerExtension(headerBytes: ByteArray): String? {
        if (headerBytes.size >= 12 &&
            headerBytes[4] == 'f'.code.toByte() &&
            headerBytes[5] == 't'.code.toByte() &&
            headerBytes[6] == 'y'.code.toByte() &&
            headerBytes[7] == 'p'.code.toByte()
        ) return "mp4"
        if (headerBytes.size >= 4 &&
            (headerBytes[0].toInt() and 0xFF) == 0x1A &&
            (headerBytes[1].toInt() and 0xFF) == 0x45 &&
            (headerBytes[2].toInt() and 0xFF) == 0xDF &&
            (headerBytes[3].toInt() and 0xFF) == 0xA3
        ) return "mkv"
        if (headerBytes.size >= 189 && headerBytes[0] == 0x47.toByte() && headerBytes[188] == 0x47.toByte()) return "ts"
        return null
    }
}

sealed interface PreflightResult {
    data object Ok : PreflightResult
    data class InsufficientSpace(val requiredBytes: Long, val availableBytes: Long) : PreflightResult
    data class Fat32SizeExceeded(val fileSizeBytes: Long) : PreflightResult
}

object PreflightChecker {
    const val FAT32_MAX_BYTES = 4_294_967_295L

    fun check(
        expectedBytes: Long?,
        availableBytes: Long,
        requiresRemux: Boolean,
        isFat32Volume: Boolean = false,
    ): PreflightResult {
        val size = expectedBytes ?: return PreflightResult.Ok
        if (isFat32Volume && size > FAT32_MAX_BYTES) return PreflightResult.Fat32SizeExceeded(size)
        val required = (size * if (requiresRemux) 2.2 else 1.15).toLong()
        return if (availableBytes < required) {
            PreflightResult.InsufficientSpace(requiredBytes = required, availableBytes = availableBytes)
        } else {
            PreflightResult.Ok
        }
    }
}
