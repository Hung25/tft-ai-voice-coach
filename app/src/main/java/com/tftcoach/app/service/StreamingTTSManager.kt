package com.tftcoach.app.service

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.annotation.VisibleForTesting
import com.tftcoach.app.data.remote.model.AiStreamEvent
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface TtsState {
    data object Initializing : TtsState
    data class Ready(val vietnameseSupported: Boolean) : TtsState
    data class Error(val reason: String) : TtsState
    data object Released : TtsState
}

/**
 * Internal engine abstraction allowing deterministic JVM unit testing of QUEUE_ADD / QUEUE_FLUSH
 * behavior while production binds directly to [android.speech.tts.TextToSpeech].
 */
internal interface TtsEngineAdapter {
    fun configureAudioAndLocale(locale: Locale, speechRate: Float, pitch: Float): Boolean
    fun setSpeechRateAndPitch(speechRate: Float, pitch: Float)
    fun speak(text: String, queueMode: Int, utteranceId: String): Int
    fun stop()
    fun shutdown()
}

internal interface TtsUtteranceCallback {
    fun onStart(utteranceId: String)
    fun onDone(utteranceId: String)
    fun onError(utteranceId: String)
}

/**
 * Streaming Vietnamese Text-to-Speech manager.
 *
 * - Consumes incremental text chunks from Gemini/OpenAI SSE streams via [SentenceStreamBuffer].
 * - Enqueues the very first complete sentence immediately using [TextToSpeech.QUEUE_ADD] without
 *   waiting for the full LLM response.
 * - Supports instant preemption via [speakUrgent] using [TextToSpeech.QUEUE_FLUSH] for < 50ms
 *   local alerts from FastBrainEngine.
 * - Publishes ephemeral [currentSubtitle] synchronized with utterance playback that automatically
 *   clears a few seconds after speech ends so floating overlays never stay cluttered, while
 *   retaining [lastSpokenText] for the Dashboard history card.
 */
class StreamingTTSManager @VisibleForTesting internal constructor(
    private val sentenceBuffer: SentenceStreamBuffer,
    private val initialSpeechRate: Float,
    private val initialPitch: Float,
    private val engineFactory: (onInitialized: (Boolean, TtsEngineAdapter?) -> Unit, callback: TtsUtteranceCallback) -> Unit,
    private val subtitleAutoHideDelayMs: Long = DEFAULT_SUBTITLE_AUTO_HIDE_MS,
    private val subtitleMaxLifetimeMs: Long = DEFAULT_SUBTITLE_MAX_LIFETIME_MS,
    timerDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    constructor(
        context: Context,
        initialSpeechRate: Float = 1.15f,
        initialPitch: Float = 1.0f
    ) : this(
        sentenceBuffer = SentenceStreamBuffer(),
        initialSpeechRate = initialSpeechRate,
        initialPitch = initialPitch,
        engineFactory = { onInitialized, callback ->
            createAndroidTtsAdapter(context.applicationContext, onInitialized, callback)
        }
    )

    private data class QueuedSpeech(
        val text: String,
        val queueMode: Int
    )

    private val lock = Any()
    private val released = AtomicBoolean(false)
    private val utteranceCounter = AtomicLong(0L)
    private val utteranceTexts = ConcurrentHashMap<String, String>()
    private val pendingBeforeInit = ArrayDeque<QueuedSpeech>()
    private val timerScope = CoroutineScope(SupervisorJob() + timerDispatcher)
    private var subtitleHideJob: Job? = null

    @Volatile
    private var engine: TtsEngineAdapter? = null

    @Volatile
    private var isEngineReady: Boolean = false

    @Volatile
    private var speechRate: Float = initialSpeechRate.coerceIn(0.6f, 2.0f)

    @Volatile
    private var pitch: Float = initialPitch.coerceIn(0.6f, 1.5f)

    private val _ttsState = MutableStateFlow<TtsState>(TtsState.Initializing)
    val ttsState: StateFlow<TtsState> = _ttsState.asStateFlow()

    private val _currentSubtitle = MutableStateFlow("")
    val currentSubtitle: StateFlow<String> = _currentSubtitle.asStateFlow()

    private val _lastSpokenText = MutableStateFlow("")
    val lastSpokenText: StateFlow<String> = _lastSpokenText.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    init {
        val callback = object : TtsUtteranceCallback {
            override fun onStart(utteranceId: String) {
                if (released.get()) return
                _isSpeaking.value = true
                utteranceTexts[utteranceId]?.let { spoken ->
                    publishActiveSubtitle(spoken, scheduleFallbackMs = subtitleMaxLifetimeMs)
                }
            }

            override fun onDone(utteranceId: String) {
                utteranceTexts.remove(utteranceId)
                if (utteranceTexts.isEmpty()) {
                    _isSpeaking.value = false
                    scheduleSubtitleAutoHide(subtitleAutoHideDelayMs)
                }
            }

            override fun onError(utteranceId: String) {
                utteranceTexts.remove(utteranceId)
                if (utteranceTexts.isEmpty()) {
                    _isSpeaking.value = false
                    scheduleSubtitleAutoHide(subtitleAutoHideDelayMs)
                }
            }
        }

        engineFactory({ success, createdEngine ->
            handleEngineInit(success, createdEngine)
        }, callback)
    }

    private fun handleEngineInit(success: Boolean, createdEngine: TtsEngineAdapter?) {
        val toDrain: List<QueuedSpeech>
        synchronized(lock) {
            if (released.get()) {
                createdEngine?.shutdown()
                return
            }
            if (!success || createdEngine == null) {
                _ttsState.value = TtsState.Error("Không thể khởi tạo bộ đọc giọng nói TextToSpeech.")
                pendingBeforeInit.clear()
                return
            }

            val viSupported = createdEngine.configureAudioAndLocale(
                locale = VIETNAMESE_LOCALE,
                speechRate = speechRate,
                pitch = pitch
            )
            engine = createdEngine
            isEngineReady = true
            _ttsState.value = TtsState.Ready(vietnameseSupported = viSupported)

            toDrain = pendingBeforeInit.toList()
            pendingBeforeInit.clear()
        }

        toDrain.forEach { queued ->
            dispatchSpeak(queued.text, queued.queueMode)
        }
    }

    fun applyVoiceSettings(newSpeechRate: Float, newPitch: Float) {
        speechRate = newSpeechRate.coerceIn(0.6f, 2.0f)
        pitch = newPitch.coerceIn(0.6f, 1.5f)
        synchronized(lock) {
            if (!released.get() && isEngineReady) {
                engine?.setSpeechRateAndPitch(speechRate, pitch)
            }
        }
    }

    /**
     * Immediately hides the active floating subtitle pill without altering [lastSpokenText].
     */
    fun clearCurrentSubtitle() {
        synchronized(lock) {
            subtitleHideJob?.cancel()
            subtitleHideJob = null
        }
        _currentSubtitle.value = ""
    }

    /**
     * Resets the sentence buffer before consuming a new SSE response stream.
     */
    fun beginStreamSession() {
        if (released.get()) return
        sentenceBuffer.clear()
    }

    /**
     * Feeds a raw SSE text delta. Any complete sentence produced is queued immediately
     * via [TextToSpeech.QUEUE_ADD] so speech starts before the full API response finishes.
     */
    fun enqueueStreamChunk(chunk: String) {
        if (released.get() || chunk.isEmpty()) return
        val readySentences = sentenceBuffer.appendChunk(chunk)
        readySentences.forEach { sentence ->
            enqueueOrSpeak(sentence, TextToSpeech.QUEUE_ADD)
        }
    }

    /**
     * Flushes any trailing buffered fragment when an SSE stream completes.
     */
    fun finishStreamSession() {
        if (released.get()) return
        sentenceBuffer.flushRemaining()?.let { trailing ->
            enqueueOrSpeak(trailing, TextToSpeech.QUEUE_ADD)
        }
    }

    /**
     * High-priority interrupt for FastBrainEngine alerts (e.g., target unit in shop, interest
     * threshold, < 8s unslammed items). Immediately flushes active speech via QUEUE_FLUSH.
     */
    fun speakUrgent(message: String) {
        if (released.get()) return
        val clean = SentenceStreamBuffer.sanitizeForSpeech(message)
        if (clean.isEmpty()) return
        sentenceBuffer.clear()
        utteranceTexts.clear()
        enqueueOrSpeak(clean, TextToSpeech.QUEUE_FLUSH)
    }

    /**
     * Speaks a standalone non-urgent message appended to the playback queue.
     */
    fun speakQueued(message: String) {
        if (released.get()) return
        val clean = SentenceStreamBuffer.sanitizeForSpeech(message)
        if (clean.isEmpty()) return
        enqueueOrSpeak(clean, TextToSpeech.QUEUE_ADD)
    }

    /**
     * Streams an [AiStreamEvent] Flow directly into the TTS sentence pipeline.
     * Returns the terminal [AiStreamEvent] (Completed or Error) once finished.
     */
    suspend fun consumeAiStream(stream: Flow<AiStreamEvent>): AiStreamEvent? {
        var terminalEvent: AiStreamEvent? = null
        beginStreamSession()
        stream.collect { event ->
            when (event) {
                is AiStreamEvent.TextChunk -> enqueueStreamChunk(event.text)
                is AiStreamEvent.Completed -> {
                    finishStreamSession()
                    terminalEvent = event
                }
                is AiStreamEvent.Error -> {
                    sentenceBuffer.clear()
                    terminalEvent = event
                }
            }
        }
        return terminalEvent
    }

    fun stop() {
        sentenceBuffer.clear()
        utteranceTexts.clear()
        synchronized(lock) {
            subtitleHideJob?.cancel()
            subtitleHideJob = null
            pendingBeforeInit.clear()
            if (!released.get()) {
                engine?.stop()
            }
        }
        _isSpeaking.value = false
        _currentSubtitle.value = ""
    }

    /**
     * Releases the underlying Android TextToSpeech service connection cleanly.
     */
    fun release() {
        if (!released.compareAndSet(false, true)) return
        sentenceBuffer.clear()
        utteranceTexts.clear()
        val engineToShutdown: TtsEngineAdapter?
        synchronized(lock) {
            subtitleHideJob?.cancel()
            subtitleHideJob = null
            pendingBeforeInit.clear()
            isEngineReady = false
            engineToShutdown = engine
            engine = null
        }
        timerScope.cancel()
        engineToShutdown?.stop()
        engineToShutdown?.shutdown()
        _isSpeaking.value = false
        _currentSubtitle.value = ""
        _ttsState.value = TtsState.Released
    }

    private fun publishActiveSubtitle(text: String, scheduleFallbackMs: Long) {
        _currentSubtitle.value = text
        _lastSpokenText.value = text
        scheduleSubtitleAutoHide(scheduleFallbackMs)
    }

    private fun scheduleSubtitleAutoHide(delayMs: Long) {
        if (released.get() || delayMs <= 0L) return
        synchronized(lock) {
            subtitleHideJob?.cancel()
            if (released.get()) return
            subtitleHideJob = timerScope.launch {
                delay(delayMs)
                if (!released.get() && utteranceTexts.isEmpty()) {
                    _currentSubtitle.value = ""
                } else if (!released.get() && delayMs >= subtitleMaxLifetimeMs) {
                    // Safety clear if an OEM TTS engine never delivered onDone
                    _currentSubtitle.value = ""
                }
            }
        }
    }

    private fun enqueueOrSpeak(cleanText: String, queueMode: Int) {
        val readyToDispatch: Boolean
        synchronized(lock) {
            if (released.get()) return
            if (!isEngineReady) {
                if (queueMode == TextToSpeech.QUEUE_FLUSH) {
                    pendingBeforeInit.clear()
                }
                if (pendingBeforeInit.size >= MAX_PENDING_UTTERANCES) {
                    pendingBeforeInit.removeFirst()
                }
                pendingBeforeInit.addLast(QueuedSpeech(cleanText, queueMode))
                publishActiveSubtitle(cleanText, scheduleFallbackMs = subtitleMaxLifetimeMs)
                readyToDispatch = false
            } else {
                readyToDispatch = true
            }
        }

        if (readyToDispatch) {
            dispatchSpeak(cleanText, queueMode)
        }
    }

    private fun dispatchSpeak(text: String, queueMode: Int) {
        val currentEngine = engine ?: return
        if (released.get()) return
        val utteranceId = "tft_utt_${utteranceCounter.incrementAndGet()}"
        utteranceTexts[utteranceId] = text
        publishActiveSubtitle(text, scheduleFallbackMs = subtitleMaxLifetimeMs)
        val result = currentEngine.speak(text, queueMode, utteranceId)
        if (result == TextToSpeech.ERROR) {
            utteranceTexts.remove(utteranceId)
            if (utteranceTexts.isEmpty()) {
                _isSpeaking.value = false
                scheduleSubtitleAutoHide(subtitleAutoHideDelayMs)
            }
        }
    }

    companion object {
        val VIETNAMESE_LOCALE: Locale = Locale("vi", "VN")
        private const val MAX_PENDING_UTTERANCES: Int = 8
        const val DEFAULT_SUBTITLE_AUTO_HIDE_MS: Long = 3_500L
        const val DEFAULT_SUBTITLE_MAX_LIFETIME_MS: Long = 8_500L

        private fun createAndroidTtsAdapter(
            appContext: Context,
            onInitialized: (Boolean, TtsEngineAdapter?) -> Unit,
            callback: TtsUtteranceCallback
        ) {
            val initLock = Any()
            var ttsInstance: TextToSpeech? = null
            var pendingStatus: Int? = null
            var dispatched = false

            fun maybeDispatchInit() {
                val tts = ttsInstance ?: return
                val status = pendingStatus ?: return
                if (dispatched) return
                dispatched = true

                if (status == TextToSpeech.SUCCESS) {
                    tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            utteranceId?.let(callback::onStart)
                        }

                        override fun onDone(utteranceId: String?) {
                            utteranceId?.let(callback::onDone)
                        }

                        @Deprecated("Required by UtteranceProgressListener API")
                        override fun onError(utteranceId: String?) {
                            utteranceId?.let(callback::onError)
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            utteranceId?.let(callback::onError)
                        }
                    })
                    onInitialized(true, AndroidTtsEngineAdapter(tts))
                } else {
                    tts.shutdown()
                    onInitialized(false, null)
                }
            }

            val created = TextToSpeech(appContext) { status ->
                synchronized(initLock) {
                    pendingStatus = status
                    maybeDispatchInit()
                }
            }
            synchronized(initLock) {
                ttsInstance = created
                maybeDispatchInit()
            }
        }
    }
}

private class AndroidTtsEngineAdapter(
    private val tts: TextToSpeech
) : TtsEngineAdapter {

    override fun configureAudioAndLocale(
        locale: Locale,
        speechRate: Float,
        pitch: Float
    ): Boolean {
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        tts.setAudioAttributes(audioAttributes)
        setSpeechRateAndPitch(speechRate, pitch)

        val viResult = tts.setLanguage(locale)
        val viAvailable = viResult != TextToSpeech.LANG_MISSING_DATA &&
            viResult != TextToSpeech.LANG_NOT_SUPPORTED
        if (!viAvailable) {
            tts.setLanguage(Locale.getDefault())
        }
        return viAvailable
    }

    override fun setSpeechRateAndPitch(speechRate: Float, pitch: Float) {
        tts.setSpeechRate(speechRate)
        tts.setPitch(pitch)
    }

    override fun speak(text: String, queueMode: Int, utteranceId: String): Int =
        tts.speak(text, queueMode, null, utteranceId)

    override fun stop() {
        tts.stop()
    }

    override fun shutdown() {
        tts.shutdown()
    }
}
