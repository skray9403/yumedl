package dev.asfakul.yumedl.source

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

class SourceCoreTest {

    @Test
    fun s3SigV4SignsDeterministicRequestAndSkipsMultipartEtag() {
        val req = Request.Builder()
            .url("https://media.home.arpa/studio/2026-master.mkv?partNumber=1")
            .get()
            .build()
        val fixedTime = ZonedDateTime.of(2026, 12, 31, 12, 0, 0, 0, ZoneOffset.UTC)
        val signed = S3SigV4Signer.sign(req, "AKIAEXAMPLE", "SECRETEXAMPLE", region = "auto", nowUtc = fixedTime)
        val auth = signed.header("Authorization")!!
        assertTrue(auth.startsWith("AWS4-HMAC-SHA256 Credential=AKIAEXAMPLE/20261231/auto/s3/aws4_request"))
        assertEquals(S3SigV4Signer.UNSIGNED_PAYLOAD, signed.header("x-amz-content-sha256"))
        assertEquals("20261231T120000Z", signed.header("x-amz-date"))

        assertEquals("d41d8cd98f00b204e9800998ecf8427e", S3SigV4Signer.checksumHintFromETag("\"d41d8cd98f00b204e9800998ecf8427e\"")?.hexValue)
        assertNull(S3SigV4Signer.checksumHintFromETag("\"d41d8cd98f00b204e9800998ecf8427e-8\""))
    }

    @Test(expected = SecurityException::class)
    fun hardenedXmlParserRejectsXxeAndBillionLaughs() {
        val evilXml = """
            <?xml version="1.0"?>
            <!DOCTYPE lolz [
              <!ENTITY lol "lol">
              <!ENTITY lol2 "&lol;&lol;&lol;&lol;">
            ]>
            <rss><channel><title>&lol2;</title></channel></rss>
        """.trimIndent()
        HardenedXmlParser.createParser(evilXml)
    }

    @Test
    fun hlsAdFilterPreservesSeparateAudioAndStripsAdsOnMuxedStreams() {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.example/key.bin"
            #EXTINF:6.0,
            seg_001.ts
            #EXTINF:15.0,
            https://ads.doubleclick.net/ad/spot.ts
            #EXTINF:6.0,
            seg_002.ts
        """.trimIndent()

        assertEquals(playlist, HlsAdFilter.clean(playlist, hasSeparateAudioRendition = true))
        val cleaned = HlsAdFilter.clean(playlist, hasSeparateAudioRendition = false)
        assertTrue(cleaned.contains("#EXT-X-KEY:METHOD=AES-128"))
        assertTrue(cleaned.contains("seg_001.ts"))
        assertTrue(cleaned.contains("seg_002.ts"))
        assertTrue(!cleaned.contains("doubleclick"))
    }

    @Test
    fun m3uParserRoutesHlsVsVodCatalog() {
        val hls = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nseg0.ts"
        assertTrue(M3uParser.parse(hls) is M3uParseResult.HlsPlaylist)

        val vod = """
            #EXTM3U
            #EXTINF:120 group-title="Open Movies",Spring 4K
            https://video.blender.org/download/spring.mp4
            #EXTINF:90,Unsafe Scheme
            file:///etc/passwd
        """.trimIndent()
        val parsed = M3uParser.parse(vod) as M3uParseResult.VodCatalog
        assertEquals(1, parsed.entries.size)
        assertEquals("Spring 4K", parsed.entries[0].title)
        assertEquals("Open Movies", parsed.entries[0].group)
    }

    @Test
    fun internetArchiveFiltersMetadataAndPercentEncodes() {
        val json = """
            {
              "metadata": {"title": "Night of the Living Dead (1968)"},
              "files": [
                {"name": "meta.xml", "format": "Metadata"},
                {"name": "thumb.jpg", "format": "Thumbnail"},
                {"name": "Night #1 (1968).mp4", "format": "MPEG4", "size": "1500000000", "sha1": "abc123"},
                {"name": "Night #1 (1968).srt", "format": "SubRip"}
              ]
            }
        """.trimIndent()
        val candidate = InternetArchiveParser.parseMetadata("night_of_the_living_dead", json)
        assertEquals(1, candidate.tracks.size)
        assertEquals(1, candidate.subtitles.size)
        assertTrue(candidate.tracks[0].url.contains("%231"))
        assertEquals("SHA-1", candidate.tracks[0].checksumHint?.algorithm)
    }

    @Test
    fun peerTubeFallsBackToHlsWhenProgressiveFilesEmpty() {
        val hlsOnlyJson = """
            {
              "uuid": "spring-4k",
              "name": "Spring — Blender Open Movie",
              "duration": 464,
              "files": [],
              "streamingPlaylists": [
                {"type": 1, "playlistUrl": "https://video.blender.org/static/streaming-playlists/hls/spring/master.m3u8"}
              ]
            }
        """.trimIndent()
        val candidate = PeerTubeParser.parseVideo("video.blender.org", hlsOnlyJson)
        assertEquals(1, candidate.tracks.size)
        assertEquals(StreamProtocol.HLS, candidate.tracks[0].protocol)
    }

    @Test
    fun openSubsonicPrefersApiKeyAndFallsBackToMd5Salt() {
        val apiKeyUrl = OpenSubsonicAuth.buildDownloadUrl("https://navidrome.home", "track1", apiKey = "k123")
        assertTrue(apiKeyUrl.contains("apiKey=k123"))
        assertTrue(!apiKeyUrl.contains("&u="))

        val legacyUrl = OpenSubsonicAuth.buildDownloadUrl("https://navidrome.home", "track1", username = "alice", password = "pw", salt = "s1")
        assertTrue(legacyUrl.contains("u=alice"))
        assertTrue(legacyUrl.contains("t=${OpenSubsonicAuth.md5Hex("pws1")}"))
    }

    @Test
    fun rssAutoDownloadEnforcesUnmeteredCapDedupAndBudget() {
        val rss = """
            <rss version="2.0" xmlns:podcast="https://podcastindex.org/namespace/1.0">
              <channel>
                <item>
                  <title>Ep 1</title>
                  <guid>ep-1</guid>
                  <enclosure url="https://feeds.example/ep1.mp4" length="200000000" type="video/mp4"/>
                  <podcast:transcript url="https://feeds.example/ep1.vtt"/>
                </item>
                <item>
                  <title>Ep 2 Oversized</title>
                  <guid>ep-2</guid>
                  <enclosure url="https://feeds.example/ep2.mp4" length="3000000000" type="video/mp4"/>
                </item>
              </channel>
            </rss>
        """.trimIndent()
        val items = RssAtomFeedParser.parse("feed_1", rss)
        assertEquals(2, items.size)
        assertNotNull(items[0].transcriptUrl)

        val policy = FeedAutoDownloadPolicy()
        assertTrue(RssAtomFeedParser.selectBoundedAutoDownloads(items, emptySet(), policy, false, 10_000_000_000L, 0L).isEmpty())
        val chosen = RssAtomFeedParser.selectBoundedAutoDownloads(items, emptySet(), policy, true, 10_000_000_000L, 0L)
        assertEquals(1, chosen.size)
        assertEquals("Ep 1", chosen[0].title)
    }

    @Test
    fun autoindexParserRejectsTraversalAndNonMediaLinks() {
        val html = """
            <a href="../">Parent Directory</a>
            <a href="movie_4k.mkv">movie_4k.mkv</a>
            <a href="notes.txt">notes.txt</a>
            <a href="../../secret.mp4">evil</a>
        """.trimIndent()
        val links = HttpAutoindexParser.extractMediaLinks("https://files.home/media/".toHttpUrl(), html)
        assertEquals(1, links.size)
        assertEquals("movie_4k.mkv", links[0].first)
    }
}
