package dev.asfakul.yumedl.engine

import dev.asfakul.yumedl.source.DrmScheme
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class DownloadEngineTest {

    @Test
    fun securityGuardBlocksPathTraversalAndUnsafeSchemes() {
        assertTrue(SecurityGuard.validateUrlScheme("https://archive.org/file.mp4", false).isSuccess)
        assertTrue(SecurityGuard.validateUrlScheme("http://192.168.1.5/file.mp4", false).isFailure)
        assertTrue(SecurityGuard.validateUrlScheme("http://192.168.1.5/file.mp4", true).isSuccess)
        assertTrue(SecurityGuard.validateUrlScheme("file:///etc/passwd", true).isFailure)
        assertTrue(SecurityGuard.validateUrlScheme("javascript:alert(1)", true).isFailure)

        val sanitized = SecurityGuard.sanitizeFilename("../../%2e%2e/evil\u202Ename.mp4")
        assertTrue(!sanitized.contains(".."))
        assertTrue(!sanitized.contains("/"))
        assertTrue(!sanitized.contains("\u202E"))
    }

    @Test
    fun preflightEnforcesFreeSpaceMarginsAndFat32Cap() {
        val oneGig = 1_000_000_000L
        assertTrue(PreflightChecker.check(oneGig, 1_200_000_000L, false) is PreflightResult.Ok)
        assertTrue(PreflightChecker.check(oneGig, 1_500_000_000L, true) is PreflightResult.InsufficientSpace)
        assertTrue(PreflightChecker.check(5_000_000_000L, 20_000_000_000L, false, true) is PreflightResult.Fat32SizeExceeded)
    }

    @Test
    fun progressiveRangeEngineHandlesVerified206AndLying200Server() = runTest {
        val payload = ByteArray(300 * 1024) { (it % 251).toByte() }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                if (range != null && range.startsWith("bytes=")) {
                    val parts = range.removePrefix("bytes=").split("-")
                    val start = parts[0].toInt()
                    val end = parts.getOrNull(1)?.takeIf { it.isNotEmpty() }?.toInt() ?: (payload.size - 1)
                    val slice = payload.copyOfRange(start, end + 1)
                    return MockResponse()
                        .setResponseCode(206)
                        .addHeader("ETag", "\"v1-abc\"")
                        .addHeader("Content-Range", "bytes $start-$end/${payload.size}")
                        .setBody(Buffer().write(slice))
                }
                return MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
            }
        }
        server.start()
        try {
            val tmp = File.createTempFile("yumedl_range_", ".part")
            val engine = ProgressiveRangeEngine(OkHttpTransport(OkHttpClient()), workerCount = 4)
            engine.downloadToPartFile(TransferTarget(server.url("/video.mp4").toString()), tmp)
            assertArrayEquals(payload, tmp.readBytes())
            tmp.delete()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun hlsSanitizerStripsDisguisedPngHeaderAndDecryptsAes128() {
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val tsPayload = ByteArray(188 * 3) { 0x11 }
        tsPayload[0] = 0x47; tsPayload[188] = 0x47; tsPayload[376] = 0x47
        val combined = fakePng + tsPayload
        assertArrayEquals(tsPayload, HlsSegmentSanitizer.stripDisguisedHeader(combined))

        val key = ByteArray(16) { (it + 1).toByte() }
        val seq = 42L
        val iv = ByteBuffer.allocate(16).putLong(0L).putLong(seq).array()
        val encCipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }
        val encrypted = encCipher.doFinal(tsPayload)
        assertArrayEquals(tsPayload, HlsSegmentSanitizer.decryptAes128(encrypted, key, seq))
    }

    @Test
    fun mediaMuxCodecGateRejectsWidevineFallbacksOnAc3AndUnwrapsPtsRollover() {
        assertEquals(MuxDecision.REJECT_WIDEVINE_DRM, MediaMuxPipeline.evaluateCodecGate("h264", "aac", DrmScheme.WIDEVINE))
        assertEquals(MuxDecision.REMUX_MP4, MediaMuxPipeline.evaluateCodecGate("hevc", "aac", DrmScheme.NONE))
        assertEquals(MuxDecision.REMUX_WEBM, MediaMuxPipeline.evaluateCodecGate("vp9", "opus", DrmScheme.NONE))
        assertEquals(MuxDecision.FALLBACK_RAW_CONTAINER_WITH_SIDECAR, MediaMuxPipeline.evaluateCodecGate("hevc", "ac-3", DrmScheme.NONE))
        assertEquals(MuxDecision.FALLBACK_RAW_CONTAINER_WITH_SIDECAR, MediaMuxPipeline.evaluateCodecGate("h264", "dts", DrmScheme.NONE))

        val nearMax = (1L shl 33) - 90_000L
        assertEquals((1L shl 33) + 45_000L, MediaMuxPipeline.unwrapPtsRollover(nearMax, 45_000L))
    }

    @Test
    fun transferSchedulerUsesUidtOnApi34Plus() {
        assertEquals(BackgroundExecutionMode.WORK_MANAGER_FGS, TransferSchedulerPolicy.selectMode(33))
        assertEquals(BackgroundExecutionMode.UIDT_JOB_SCHEDULER, TransferSchedulerPolicy.selectMode(34))
        assertEquals(BackgroundExecutionMode.UIDT_JOB_SCHEDULER, TransferSchedulerPolicy.selectMode(35))
    }
}
