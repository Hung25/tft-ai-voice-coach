package com.tftcoach.app.data.remote.client

import com.tftcoach.app.data.remote.model.AiRequest
import com.tftcoach.app.data.remote.model.AiStreamEvent
import kotlinx.coroutines.flow.Flow

/**
 * Common abstraction for streaming (SSE) and single-shot completions across AI providers.
 */
interface AiStreamingClient {
    /**
     * Streams incremental text chunks over SSE as soon as tokens arrive.
     * Cancelling collection cancels the underlying HTTP EventSource cleanly.
     */
    fun streamCompletion(
        request: AiRequest,
        apiKey: String,
        model: String
    ): Flow<AiStreamEvent>

    /**
     * Executes a single-shot completion on Dispatchers.IO (ideal for post-game JSON reflection).
     */
    suspend fun complete(
        request: AiRequest,
        apiKey: String,
        model: String
    ): Result<String>
}
