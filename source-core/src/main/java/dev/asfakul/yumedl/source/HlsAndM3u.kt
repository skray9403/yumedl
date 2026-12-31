package dev.asfakul.yumedl.source

object HlsAdFilter {
    private val AD_MARKERS = listOf("/ad/", "/ads/", "doubleclick", "googlesyndication", "stitched-ad", "bumper")

    fun clean(playlist: String, hasSeparateAudioRendition: Boolean): String {
        if (hasSeparateAudioRendition) return playlist
        val lines = playlist.lines()
        val out = ArrayList<String>(lines.size)
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXTINF:") && i + 1 < lines.size) {
                val uriLine = lines[i + 1]
                val isAd = AD_MARKERS.any { uriLine.contains(it, ignoreCase = true) }
                if (isAd) {
                    i += 2
                    continue
                }
            }
            out.add(line)
            i++
        }
        return out.joinToString("\n")
    }
}

sealed interface M3uParseResult {
    data class HlsPlaylist(val rawPlaylist: String) : M3uParseResult
    data class VodCatalog(val entries: List<M3uEntry>) : M3uParseResult
}

data class M3uEntry(
    val title: String,
    val url: String,
    val group: String? = null,
    val durationSeconds: Int? = null,
)

object M3uParser {
    private val GROUP_REGEX = Regex("""group-title="([^"]*)"""")

    fun parse(content: String): M3uParseResult {
        val trimmed = content.trim()
        if (trimmed.contains("#EXT-X-TARGETDURATION") || trimmed.contains("#EXT-X-STREAM-INF")) {
            return M3uParseResult.HlsPlaylist(trimmed)
        }
        val entries = mutableListOf<M3uEntry>()
        var pendingTitle = "Untitled"
        var pendingGroup: String? = null
        var pendingDuration: Int? = null

        for (rawLine in trimmed.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF:")) {
                val meta = line.removePrefix("#EXTINF:")
                pendingDuration = meta.substringBefore(',').substringBefore(' ').toIntOrNull()
                pendingGroup = GROUP_REGEX.find(meta)?.groupValues?.getOrNull(1)
                pendingTitle = meta.substringAfter(',', "Untitled").trim().ifEmpty { "Untitled" }
            } else if (!line.startsWith("#")) {
                if (line.startsWith("https://", ignoreCase = true) || line.startsWith("http://", ignoreCase = true)) {
                    entries.add(M3uEntry(pendingTitle, line, pendingGroup, pendingDuration))
                }
                pendingTitle = "Untitled"
                pendingGroup = null
                pendingDuration = null
            }
        }
        return M3uParseResult.VodCatalog(entries)
    }
}
