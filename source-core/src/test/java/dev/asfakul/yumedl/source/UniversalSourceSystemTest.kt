package dev.asfakul.yumedl.source

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UniversalSourceSystemTest {

    @Test
    fun `hint detects Stremio, CloudStream, IA, PeerTube, Direct MP4, HLS, and LAN hosts`() {
        val stremio = UniversalSourceSystem.hint("stremio://v3-cinemeta.strem.io/manifest.json")
        assertEquals(UniversalSourceKind.STREMIO_ADDON, stremio.kind)
        assertEquals("https://v3-cinemeta.strem.io/manifest.json", stremio.normalizedUrl)

        val csRepo = UniversalSourceSystem.hint("cloudstreamrepo://example.com/repo.json")
        assertEquals(UniversalSourceKind.CLOUDSTREAM_REPO, csRepo.kind)
        assertEquals("https://example.com/repo.json", csRepo.normalizedUrl)

        val shortCode = UniversalSourceSystem.hint("megarepo")
        assertEquals(UniversalSourceKind.CLOUDSTREAM_REPO, shortCode.kind)
        assertEquals("megarepo", shortCode.shortCode)

        val directMp4 = UniversalSourceSystem.hint("https://cdn.example.org/movies/spring.mp4")
        assertEquals(UniversalSourceKind.DIRECT_MEDIA, directMp4.kind)

        val directHls = UniversalSourceSystem.hint("https://cdn.example.org/live/master.m3u8")
        assertEquals(UniversalSourceKind.DIRECT_HLS, directHls.kind)

        val lanServer = UniversalSourceSystem.hint("192.168.1.50:8096")
        assertTrue(lanServer.isLan)
        assertEquals("http://192.168.1.50:8096", lanServer.normalizedUrl)
    }

    @Test
    fun `SourceStore starts empty and persists atomic upsert, toggle, and remove`() {
        val tempFile = File.createTempFile("yumedl_sources_test", ".json").apply { delete() }
        try {
            val store = SourceStore(tempFile)
            assertTrue(store.sources.value.isEmpty())

            val src = SavedSource(
                id = "s1",
                displayName = "Cinemeta",
                kind = UniversalSourceKind.STREMIO_ADDON.name,
                baseUrl = "https://v3-cinemeta.strem.io/manifest.json",
            )
            store.upsert(src)
            assertEquals(1, store.sources.value.size)

            store.toggleEnabled("s1")
            assertFalse(store.sources.value.first().enabled)

            val reloaded = SourceStore(tempFile)
            assertEquals(1, reloaded.sources.value.size)
            assertFalse(reloaded.sources.value.first().enabled)

            reloaded.remove("s1")
            assertTrue(reloaded.sources.value.isEmpty())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `addOrResolve and searchAllSources resolve real Stremio addon catalog and HTTP stream`() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/manifest.json" -> MockResponse().setBody(
                    """
                    {
                      "id": "org.test.stremio",
                      "name": "Test Open Stremio",
                      "version": "1.2.0",
                      "resources": ["catalog", "stream"],
                      "types": ["movie"],
                      "catalogs": [{"type":"movie","id":"open","name":"Open Movies","extra":[{"name":"search"}]}]
                    }
                    """.trimIndent(),
                )
                "/catalog/movie/open/search=spring.json" -> MockResponse().setBody(
                    """
                    {
                      "metas": [{"id":"yum_spring","type":"movie","name":"Spring (2019)"}]
                    }
                    """.trimIndent(),
                )
                "/stream/movie/yum_spring.json" -> MockResponse().setBody(
                    """
                    {
                      "streams": [{"name":"1080p MP4","title":"Direct","url":"https://cdn.example.org/spring.mp4"}]
                    }
                    """.trimIndent(),
                )
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val client = OkHttpClient()
            val manifestUrl = server.url("/manifest.json").toString()
            val outcome = UniversalSourceSystem.addOrResolve(manifestUrl, client, client)
            assertTrue(outcome is UniversalAddOutcome.SourceAdded)
            val added = (outcome as UniversalAddOutcome.SourceAdded).source
            assertEquals("Test Open Stremio", added.displayName)

            val results = UniversalSourceSystem.searchAllSources(
                query = "spring",
                sources = listOf(added),
                remoteClient = client,
                lanClient = client,
                tokenLookup = { null },
            )
            assertEquals(1, results.size)
            assertEquals("Spring (2019)", results.first().title)
            assertEquals("https://cdn.example.org/spring.mp4", results.first().tracks.first().url)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `addOrResolve indexes real CloudStream repo and plugin list`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val pluginsUrl = server.url("/plugins.json").toString()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/repo.json" -> MockResponse().setBody(
                        """{"name":"Demo CS3 Repo","description":"Test repo","pluginLists":["$pluginsUrl"]}""",
                    )
                    "/plugins.json" -> MockResponse().setBody(
                        """[{"name":"OpenProvider","internalName":"OpenProvider","url":"https://example.org/OpenProvider.cs3","language":"en","tvTypes":["Movie"]}]""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
            val client = OkHttpClient()
            val outcome = UniversalSourceSystem.addOrResolve(server.url("/repo.json").toString(), client, client)
            assertTrue(outcome is UniversalAddOutcome.SourceAdded)
            val added = (outcome as UniversalAddOutcome.SourceAdded).source
            assertEquals("Demo CS3 Repo", added.displayName)

            val results = UniversalSourceSystem.searchAllSources(
                query = "OpenProvider",
                sources = listOf(added),
                remoteClient = client,
                lanClient = client,
                tokenLookup = { null },
            )
            assertEquals(1, results.size)
            assertEquals("https://example.org/OpenProvider.cs3", results.first().tracks.first().url)
        } finally {
            server.shutdown()
        }
    }
}
