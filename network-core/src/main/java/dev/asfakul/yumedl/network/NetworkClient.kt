package dev.asfakul.yumedl.network

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import okhttp3.Cache
import okhttp3.Cookie
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object NetworkClient {
    @Volatile private var remoteClient: OkHttpClient? = null
    @Volatile private var lanClient: OkHttpClient? = null

    val cookies = SessionCookies()

    fun remote(context: Context? = null): OkHttpClient {
        remoteClient?.let { return it }
        return synchronized(this) {
            remoteClient ?: baseBuilder(context)
                .addInterceptor(CrossOriginHeaderScrubInterceptor)
                .addNetworkInterceptor(SsrfIpGuardInterceptor)
                .addNetworkInterceptor(cookies)
                .build()
                .also { remoteClient = it }
        }
    }

    fun lan(context: Context? = null): OkHttpClient {
        lanClient?.let { return it }
        return synchronized(this) {
            lanClient ?: baseBuilder(context)
                .addInterceptor(CrossOriginHeaderScrubInterceptor)
                .addNetworkInterceptor(cookies)
                .build()
                .also { lanClient = it }
        }
    }

    private fun baseBuilder(context: Context?): OkHttpClient.Builder {
        val appContext = context?.applicationContext
        return OkHttpClient.Builder()
            .dispatcher(
                okhttp3.Dispatcher().apply {
                    maxRequests = 48
                    maxRequestsPerHost = 12
                },
            )
            .connectionPool(okhttp3.ConnectionPool(12, 2, TimeUnit.MINUTES))
            .apply {
                if (appContext != null) {
                    cache(Cache(File(appContext.cacheDir, "yumedl_http_cache"), 32L * 1024L * 1024L))
                }
            }
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
    }
}

object SsrfIpGuardInterceptor : Interceptor {
    const val BLOCKED_MESSAGE = "Blocked: private or bogon IP address on remote source"

    fun isPrivateOrBogon(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress ||
            address.isLinkLocalAddress || address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        return when (address) {
            is Inet4Address -> {
                val b = address.address
                val b0 = b[0].toInt() and 0xFF
                val b1 = b[1].toInt() and 0xFF
                b0 == 0 ||
                    (b0 == 100 && b1 in 64..127) ||
                    (b0 == 192 && b1 == 0 && (b[2].toInt() and 0xFF) == 0) ||
                    (b0 == 198 && (b1 == 18 || b1 == 19)) ||
                    b0 >= 240
            }
            is Inet6Address -> {
                val b = address.address
                val b0 = b[0].toInt() and 0xFF
                (b0 and 0xFE) == 0xFC
            }
            else -> false
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val route = chain.connection()?.route()
        val viaProxy = route != null && route.proxy.type() != Proxy.Type.DIRECT
        val addr = route?.socketAddress?.address
        if (addr != null && !viaProxy && isPrivateOrBogon(addr)) {
            throw IOException(BLOCKED_MESSAGE)
        }
        return chain.proceed(chain.request())
    }
}

object CrossOriginHeaderScrubInterceptor : Interceptor {
    private const val MAX_REDIRECTS = 8
    private val SENSITIVE_HEADERS = listOf("Authorization", "Cookie", "Proxy-Authorization")

    override fun intercept(chain: Interceptor.Chain): Response {
        var request = chain.request()
        var response = chain.proceed(request)
        var redirects = 0

        while (response.isRedirect && redirects < MAX_REDIRECTS) {
            val location = response.header("Location") ?: break
            val nextUrl = request.url.resolve(location) ?: break
            val sameOrigin =
                request.url.scheme.equals(nextUrl.scheme, ignoreCase = true) &&
                    request.url.host.equals(nextUrl.host, ignoreCase = true) &&
                    request.url.port == nextUrl.port

            response.close()
            val nextBuilder = request.newBuilder().url(nextUrl)
            if (!sameOrigin) {
                SENSITIVE_HEADERS.forEach { nextBuilder.removeHeader(it) }
            }
            if (response.code == 303 && request.method != "GET" && request.method != "HEAD") {
                nextBuilder.method("GET", null)
            }
            request = nextBuilder.build()
            response = chain.proceed(request)
            redirects++
        }
        return response
    }
}

class SessionCookies : Interceptor {
    private val store = ConcurrentHashMap<String, Cookie>()

    fun clear() = store.clear()

    fun cookiesFor(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        store.entries.removeAll { it.value.expiresAt < now }
        return store.values.filter { it.matches(url) }
    }

    fun save(url: HttpUrl, setCookieHeaders: List<String>) {
        if (setCookieHeaders.isEmpty()) return
        val headers = Headers.Builder().apply { setCookieHeaders.forEach { add("Set-Cookie", it) } }.build()
        Cookie.parseAll(url, headers).forEach { c -> store["${c.name}|${c.domain}|${c.path}"] = c }
        if (store.size > 300) {
            store.keys.take(store.size - 300).forEach { store.remove(it) }
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        var request = chain.request()
        val jar = cookiesFor(request.url)
        if (jar.isNotEmpty()) {
            val existing = request.header("Cookie")?.takeIf { it.isNotBlank() }
            val existingNames = existing?.split(';')?.map { it.substringBefore('=').trim() }?.toSet().orEmpty()
            val extra = jar.filter { it.name !in existingNames }.joinToString("; ") { "${it.name}=${it.value}" }
            if (extra.isNotEmpty()) {
                request = request.newBuilder()
                    .header("Cookie", listOfNotNull(existing, extra).joinToString("; "))
                    .build()
            }
        }
        val response = chain.proceed(request)
        save(request.url, response.headers("Set-Cookie"))
        return response
    }
}

fun InputStream.readAtMost(limit: Int): ByteArray {
    require(limit >= 0) { "limit must be >= 0" }
    val out = ByteArrayOutputStream(minOf(limit, 64 * 1024))
    val buf = ByteArray(8192)
    while (out.size() < limit) {
        val n = read(buf, 0, minOf(buf.size, limit - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

object LocalNetworkPermissionHelper {
    const val PERMISSION_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    private const val ANDROID_17_API = 37

    fun requiresRuntimePermission(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= ANDROID_17_API

    fun hasLocalNetworkAccess(context: Context, sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
        if (!requiresRuntimePermission(sdkInt)) return true
        return ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED
    }
}
