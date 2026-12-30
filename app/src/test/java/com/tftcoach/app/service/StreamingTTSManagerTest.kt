package com.tftcoach.app.service

import android.speech.tts.TextToSpeech
import com.tftcoach.app.data.remote.model.AiStreamEvent
import java.util.Locale
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingTTSManagerTest {

    private data class RecordedSpeech(
        val text: String,
        val queueMode: Int,
        val utteranceId: String
    )

    private class FakeTtsEngine(
        private val callback: TtsUtteranceCallback,
        private val supportsVi: Boolean = true
    ) : TtsEngineAdapter {
        val speeches = mutableListOf<RecordedSpeech>()
        var stoppedCount = 0
        var shutdownCalled = false
        var lastRate = 0f
        var lastPitch = 0f

        override fun configureAudioAndLocale(locale: Locale, speechRate: Float, pitch: Float): Boolean {
            lastRate = speechRate
            lastPitch = pitch
            return supportsVi && locale.language == "vi"
        }

        override fun setSpeechRateAndPitch(speechRate: Float, pitch: Float) {
            lastRate = speechRate
            lastPitch = pitch
        }

        override fun speak(text: String, queueMode: Int, utteranceId: String): Int {
            speeches.add(RecordedSpeech(text, queueMode, utteranceId))
            callback.onStart(utteranceId)
            return TextToSpeech.SUCCESS
        }

        fun finishUtterance(utteranceId: String) {
            callback.onDone(utteranceId)
        }

        override fun stop() {
            stoppedCount++
        }

        override fun shutdown() {
            shutdownCalled = true
        }
    }

    @Test
    fun sentenceBuffer_emitsOnPunctuationWhileProtectingDecimalsAndStrippingMarkdown() {
        val buffer = SentenceStreamBuffer()

        // Split "14.23" across chunk boundary -> must NOT split after "14."
        assertEquals(emptyList<String>(), buffer.appendChunk("**Patch 14."))
        assertEquals(
            listOf("Patch 14.23 đội hình đạt top 3.8."),
            buffer.appendChunk("23** đội hình đạt top 3.8. Roll ngay")
        )
        assertEquals(
            listOf("Roll ngay ở cấp 8!"),
            buffer.appendChunk(" ở cấp 8!\n- Mua Ahri")
        )
        assertEquals("Mua Ahri", buffer.flushRemaining())
        assertNull(buffer.flushRemaining())
    }

    @Test
    fun sentenceBuffer_handlesPeriodAfterDigitFollowedBySpace() {
        val buffer = SentenceStreamBuffer()

        // "Lên cấp 8." deferred until next char proves it's space (not a decimal digit)
        assertEquals(emptyList<String>(), buffer.appendChunk("Lên cấp 8."))
        assertEquals(
            listOf("Lên cấp 8.", "Ghép đồ ngay?"),
            buffer.appendChunk(" Ghép đồ ngay?")
        )
    }

    @Test
    fun streamingTtsManager_enqueuesFirstSentenceImmediatelyAndUrgentFlushesQueue() = runTest {
        lateinit var fakeEngine: FakeTtsEngine
        val manager = StreamingTTSManager(
            sentenceBuffer = SentenceStreamBuffer(),
            initialSpeechRate = 1.2f,
            initialPitch = 1.0f,
            engineFactory = { onInit, callback ->
                fakeEngine = FakeTtsEngine(callback)
                onInit(true, fakeEngine)
            }
        )

        assertEquals(TtsState.Ready(vietnameseSupported = true), manager.ttsState.value)

        // Stream chunks via consumeAiStream -> sentences immediately queued via QUEUE_ADD
        val stream = flowOf(
            AiStreamEvent.TextChunk("Giữ 50 vàng để lấy lợi tức. "),
            AiStreamEvent.TextChunk("Lên cấp 8 ở 4-2"),
            AiStreamEvent.Completed("Giữ 50 vàng để lấy lợi tức. Lên cấp 8 ở 4-2", 180L, 420L)
        )
        manager.consumeAiStream(stream)

        assertEquals(2, fakeEngine.speeches.size)
        assertEquals("Giữ 50 vàng để lấy lợi tức.", fakeEngine.speeches[0].text)
        assertEquals(TextToSpeech.QUEUE_ADD, fakeEngine.speeches[0].queueMode)
        assertEquals("Lên cấp 8 ở 4-2", fakeEngine.speeches[1].text)
        assertEquals(TextToSpeech.QUEUE_ADD, fakeEngine.speeches[1].queueMode)
        assertEquals("Lên cấp 8 ở 4-2", manager.currentSubtitle.value)
        assertTrue(manager.isSpeaking.value)

        // Urgent alert from FastBrainEngine must interrupt immediately with QUEUE_FLUSH
        manager.speakUrgent("Có Ahri trong cửa hàng, mua ngay!")
        assertEquals(3, fakeEngine.speeches.size)
        assertEquals(TextToSpeech.QUEUE_FLUSH, fakeEngine.speeches[2].queueMode)
        assertEquals("Có Ahri trong cửa hàng, mua ngay!", fakeEngine.speeches[2].text)
        assertEquals("Có Ahri trong cửa hàng, mua ngay!", manager.currentSubtitle.value)

        // Finishing the urgent utterance resets isSpeaking
        fakeEngine.finishUtterance(fakeEngine.speeches[2].utteranceId)
        assertFalse(manager.isSpeaking.value)

        // Release must shut down cleanly and ignore further speech
        manager.release()
        assertTrue(fakeEngine.shutdownCalled)
        assertEquals(TtsState.Released, manager.ttsState.value)
        manager.speakUrgent("Ignored after release")
        assertEquals(3, fakeEngine.speeches.size)
    }

    @Test
    fun streamingTtsManager_drainsPendingSpeechesAfterDelayedInit() {
        var triggerInit: ((Boolean, TtsEngineAdapter?) -> Unit)? = null
        var capturedCallback: TtsUtteranceCallback? = null

        val manager = StreamingTTSManager(
            sentenceBuffer = SentenceStreamBuffer(),
            initialSpeechRate = 1.1f,
            initialPitch = 1.0f,
            engineFactory = { onInit, callback ->
                triggerInit = onInit
                capturedCallback = callback
            }
        )

        assertEquals(TtsState.Initializing, manager.ttsState.value)

        // Queue low-priority line then override with urgent alert BEFORE init finishes
        manager.speakQueued("Đang chờ khởi tạo.")
        manager.speakUrgent("Đủ 50 vàng lợi tức!")

        val fakeEngine = FakeTtsEngine(capturedCallback!!)
        triggerInit!!.invoke(true, fakeEngine)

        // Urgent call flushed the earlier pending line before init completed
        assertEquals(1, fakeEngine.speeches.size)
        assertEquals("Đủ 50 vàng lợi tức!", fakeEngine.speeches[0].text)
        assertEquals(TextToSpeech.QUEUE_FLUSH, fakeEngine.speeches[0].queueMode)
        manager.release()
    }

    @Test
    fun streamingTtsManager_autoHidesSubtitleAfterSpeechEndsWhilePreservingLastSpokenText() = runTest {
        val schedulerDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        lateinit var fakeEngine: FakeTtsEngine
        val manager = StreamingTTSManager(
            sentenceBuffer = SentenceStreamBuffer(),
            initialSpeechRate = 1.15f,
            initialPitch = 1.0f,
            engineFactory = { onInit, callback ->
                fakeEngine = FakeTtsEngine(callback)
                onInit(true, fakeEngine)
            },
            subtitleAutoHideDelayMs = 3_500L,
            subtitleMaxLifetimeMs = 8_500L,
            timerDispatcher = schedulerDispatcher
        )

        manager.speakUrgent("Loa tiếng Việt đã sẵn sàng!")
        assertEquals("Loa tiếng Việt đã sẵn sàng!", manager.currentSubtitle.value)
        assertEquals("Loa tiếng Việt đã sẵn sàng!", manager.lastSpokenText.value)

        // Finish speech -> still briefly visible for 3s, then auto-clears at 3.5s
        fakeEngine.finishUtterance(fakeEngine.speeches.first().utteranceId)
        testScheduler.advanceTimeBy(2_000L)
        testScheduler.runCurrent()
        assertEquals("Loa tiếng Việt đã sẵn sàng!", manager.currentSubtitle.value)

        testScheduler.advanceTimeBy(1_600L)
        testScheduler.runCurrent()
        assertEquals("", manager.currentSubtitle.value)
        assertEquals("Loa tiếng Việt đã sẵn sàng!", manager.lastSpokenText.value)

        // Manual tap-to-dismiss clears immediately
        manager.speakUrgent("Roll xuống 30 vàng ngay!")
        assertEquals("Roll xuống 30 vàng ngay!", manager.currentSubtitle.value)
        manager.clearCurrentSubtitle()
        assertEquals("", manager.currentSubtitle.value)
        assertEquals("Roll xuống 30 vàng ngay!", manager.lastSpokenText.value)

        manager.release()
    }
}
