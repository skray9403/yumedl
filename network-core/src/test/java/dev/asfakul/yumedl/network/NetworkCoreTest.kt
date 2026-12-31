package dev.asfakul.yumedl.network

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetAddress
import javax.crypto.KeyGenerator

class NetworkCoreTest {

    private fun testSecretBox(): SecretBox {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return SecretBox { key }
    }

    @Test
    fun secretBoxSealsOpensAndRejectsTampering() {
        val box = testSecretBox()
        val sealed = box.seal("super-secret-s3-key")
        assertNotNull(sealed)
        assertTrue(box.isSealed(sealed!!))
        assertNotEquals("super-secret-s3-key", sealed)
        assertEquals("super-secret-s3-key", box.open(sealed))

        val tampered = sealed.dropLast(2) + if (sealed.endsWith("AA")) "BB" else "AA"
        assertNull(box.open(tampered))
    }

    @Test
    fun credentialVaultNeverStoresPlaintext() {
        val vault = InMemoryCredentialVault(testSecretBox())
        assertTrue(vault.putSecret("minio_1", "secretAccessKey", "wJalrXUtnFEMI/K7MDENG/bPxRfiCY"))
        val raw = vault.rawStoredValue("minio_1", "secretAccessKey")
        assertNotNull(raw)
        assertFalse(raw!!.contains("wJalrXUtnFEMI"))
        assertEquals("wJalrXUtnFEMI/K7MDENG/bPxRfiCY", vault.getSecret("minio_1", "secretAccessKey"))

        vault.removeProfile("minio_1")
        assertNull(vault.getSecret("minio_1", "secretAccessKey"))
    }

    @Test
    fun ssrfGuardBlocksLoopbackPrivateCgnatLinkLocalAndUla() {
        val blocked = listOf(
            "127.0.0.1", "10.0.0.1", "172.16.4.2", "192.168.1.50",
            "169.254.169.254", "100.64.0.1", "224.0.0.1", "::1",
            "fc00::1", "fd12:3456:789a::1",
        )
        blocked.forEach { ip ->
            assertTrue("Expected $ip to be blocked", SsrfIpGuardInterceptor.isPrivateOrBogon(InetAddress.getByName(ip)))
        }
        val allowed = listOf("1.1.1.1", "8.8.8.8", "93.184.216.34", "2606:4700:4700::1111")
        allowed.forEach { ip ->
            assertFalse("Expected $ip to be allowed", SsrfIpGuardInterceptor.isPrivateOrBogon(InetAddress.getByName(ip)))
        }
    }

    @Test
    fun crossOriginRedirectScrubsAuthAndCookieHeaders() {
        val originA = MockWebServer()
        val originB = MockWebServer()
        originA.start()
        originB.start()
        try {
            originA.enqueue(MockResponse().setResponseCode(302).addHeader("Location", originB.url("/media.mp4").toString()))
            originB.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

            val client = OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .addInterceptor(CrossOriginHeaderScrubInterceptor)
                .build()

            val req = Request.Builder()
                .url(originA.url("/start"))
                .header("Authorization", "Bearer top-secret")
                .header("Cookie", "session=xyz")
                .build()
            client.newCall(req).execute().use { resp -> assertEquals(200, resp.code) }

            val reqA = originA.takeRequest()
            assertEquals("Bearer top-secret", reqA.getHeader("Authorization"))
            assertEquals("session=xyz", reqA.getHeader("Cookie"))

            val reqB = originB.takeRequest()
            assertNull(reqB.getHeader("Authorization"))
            assertNull(reqB.getHeader("Cookie"))
        } finally {
            originA.shutdown()
            originB.shutdown()
        }
    }

    @Test
    fun boundedReadStopsAtLimit() {
        val data = ByteArray(100) { it.toByte() }
        val read = ByteArrayInputStream(data).readAtMost(16)
        assertEquals(16, read.size)
        assertArrayEquals(data.copyOf(16), read)
    }

    @Test
    fun localNetworkPermissionRequiredOnlyOnAndroid17Plus() {
        assertFalse(LocalNetworkPermissionHelper.requiresRuntimePermission(35))
        assertFalse(LocalNetworkPermissionHelper.requiresRuntimePermission(36))
        assertTrue(LocalNetworkPermissionHelper.requiresRuntimePermission(37))
    }
}
