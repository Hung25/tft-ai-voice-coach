package com.tftcoach.app.data.remote.client

import com.tftcoach.app.data.local.converter.TftTypeConverters
import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Shared OkHttp3 & Retrofit factory optimized for low-latency SSE streaming and minimal memory
 * overhead. Shares one underlying [OkHttpClient] (Dispatcher, HTTP/2 ConnectionPool, and TLS
 * session cache) so handshakes are reused between combat pre-fetch and live voice requests.
 */
object NetworkClientFactory {

    val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val sharedBaseClient: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 10
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(
                ConnectionPool(
                    maxIdleConnections = 6,
                    keepAliveDuration = 5,
                    timeUnit = TimeUnit.MINUTES
                )
            )
            .retryOnConnectionFailure(true)
            .build()
    }

    private val sharedStreamingClient: OkHttpClient by lazy {
        sharedBaseClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .build()
    }

    private val sharedStandardClient: OkHttpClient by lazy {
        sharedBaseClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Shared OkHttp client configured for Server-Sent Events (SSE).
     * readTimeout = 0 prevents premature drops while waiting for streamed LLM chunks;
     * callTimeout = 35s bounds stuck connections; cancellation happens via EventSource.cancel().
     */
    fun createStreamingClient(): OkHttpClient = sharedStreamingClient

    /**
     * Shared OkHttp client configured for standard REST requests (meta JSON sync & reflection).
     */
    fun createStandardClient(): OkHttpClient = sharedStandardClient

    fun createRetrofit(
        baseUrl: String = "https://raw.githubusercontent.com/",
        client: OkHttpClient = createStandardClient()
    ): Retrofit = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(client)
        .addConverterFactory(
            TftTypeConverters.SharedJson.asConverterFactory("application/json".toMediaType())
        )
        .build()
}
