package com.dipesh.ai.net

import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** Google Gemini REST API. Bodies are built as JSON by [com.dipesh.ai.Brain]. */
interface GeminiApi {
    @Streaming
    @POST("v1beta/models/{model}:streamGenerateContent")
    suspend fun stream(
        @Path("model") model: String,
        @Query("alt") alt: String,
        @Header("x-goog-api-key") key: String,
        @Body body: RequestBody,
        /** How long to wait for the answer to start (and between pieces); applied by [ApiClient] and never sent to Google. */
        @Header(ApiClient.WAIT_HEADER) waitSeconds: Int
    ): Response<ResponseBody>
}

/** Anthropic Claude REST API. */
interface ClaudeApi {
    @POST("v1/messages")
    suspend fun messages(
        @Header("x-api-key") key: String,
        @Header("anthropic-version") version: String,
        @Body body: RequestBody
    ): Response<ResponseBody>
}

class ApiError(val code: Int, val body: String) : Exception("API error $code")

/**
 * Tries IPv4 addresses before IPv6 and never more than a handful of addresses. Some phone networks hand out an IPv6
 * address that cannot actually reach Google; OkHttp then waits out the full connect timeout on each broken address
 * before trying the next, which looks like a long freeze followed by "could not reach".
 */
object Ipv4First : Dns {
    override fun lookup(hostname: String): List<InetAddress> = order(Dns.SYSTEM.lookup(hostname))

    fun order(all: List<InetAddress>): List<InetAddress> {
        val v4 = all.filterIsInstance<Inet4Address>()
        val v6 = all.filter { it !is Inet4Address }
        return v4.take(3) + v6.take(if (v4.isEmpty()) 4 else 2)
    }
}

object ApiClient {
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    /** Request header that carries a per-call wait limit in seconds; removed before the request leaves the phone. */
    const val WAIT_HEADER = "X-Wait-Seconds"

    private val waitLimit = Interceptor { chain ->
        val seconds = chain.request().header(WAIT_HEADER)?.toIntOrNull()
        if (seconds == null) {
            chain.proceed(chain.request())
        } else {
            val req = chain.request().newBuilder().removeHeader(WAIT_HEADER).build()
            chain.withReadTimeout(seconds.coerceIn(5, 180), TimeUnit.SECONDS).proceed(req)
        }
    }

    val okHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(Ipv4First)
            // Idle connections are dropped after 30 s: phone networks silently kill idle connections, and reusing a dead
            // one makes the next question hang until it times out.
            .connectionPool(ConnectionPool(3, 30, TimeUnit.SECONDS))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(waitLimit)
            .build()
    }

    val gemini: GeminiApi by lazy {
        Retrofit.Builder().baseUrl("https://generativelanguage.googleapis.com/").client(okHttp).build()
            .create(GeminiApi::class.java)
    }

    val claude: ClaudeApi by lazy {
        Retrofit.Builder().baseUrl("https://api.anthropic.com/").client(okHttp).build()
            .create(ClaudeApi::class.java)
    }

    @Volatile private var warmedAt = 0L

    /** Opens the secure connection to Gemini ahead of the question (for example while the microphone is listening). */
    fun prewarm() {
        val now = System.currentTimeMillis()
        if (now - warmedAt < 20_000) return
        warmedAt = now
        try {
            val req = okhttp3.Request.Builder().url("https://generativelanguage.googleapis.com/").head().build()
            okHttp.newCall(req).execute().close()
        } catch (_: Exception) { /* offline is fine; the real call will report it */ }
    }

    /** Forgets every pooled connection so the next call opens a fresh one (a pooled connection can be dead without looking dead). */
    fun resetConnections() {
        warmedAt = 0L
        okHttp.connectionPool.evictAll()
    }

    fun jsonBody(json: String): RequestBody = json.toRequestBody(jsonType)
}
