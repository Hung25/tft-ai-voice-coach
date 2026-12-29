package com.tftcoach.app.data.remote.client

import com.tftcoach.app.data.local.converter.TftTypeConverters
import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Shared OkHttp3 & Retrofit factory optimized for low-latency SSE streaming and minimal memory
 * overhead. Shares one underlying ConnectionPool so TLS handshakes are reused between combat
 * pre-fetch calls to stay comfortably under the 1.5s voice latency target.
 */
object NetworkClientFactory {

    val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val sharedConnectionPool: ConnectionPool by lazy {
        ConnectionPool(
            maxIdleConnections = 5,
            keepAliveDuration = 5,
            timeUnit = TimeUnit.MINUTES
        )
    }

    /**
     * OkHttp client configured for Server-Sent Events (SSE).
     * readTimeout = 0 prevents premature drops while waiting for streamed LLM chunks;
     * callTimeout = 45s bounds stuck connections; cancellation happens via EventSource.cancel().
     */
    fun createStreamingClient(): OkHttpClient = OkHttpClient.Builder()
        .connectionPool(sharedConnectionPool)
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * OkHttp client configured for standard REST requests (meta JSON sync & post-game reflection).
     */
    fun createStandardClient(): OkHttpClient = OkHttpClient.Builder()
        .connectionPool(sharedConnectionPool)
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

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
