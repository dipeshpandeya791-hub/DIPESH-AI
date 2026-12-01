package com.dipesh.ai

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

/** Speech-to-text and text-to-speech using Android's built-in engines. Use from the main thread. */
class Voice(private val context: Context) {
    private val ui = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null

    var language: String = "en-US"
        set(value) {
            if (field != value) recognitionOverride = null
            field = value
            applyTts()
        }
    var rate: Float = 1.0f
        set(value) {
            field = value
            applyTts()
        }
    var pitch: Float = 1.0f
        set(value) {
            field = value
            applyTts()
        }
    var voiceName: String = ""
        set(value) {
            field = value
            applyTts()
        }

    /** "situation=voice name" per line; situations: reply, briefing, ack, error. */
    var situationVoices: String = ""
    /** When on, situations without a chosen voice cycle through the other installed voices and nudge pitch/speed. */
    var cycleVoices: Boolean = false

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            applyTts()
        }
    }

    private val situations = listOf("reply", "briefing", "ack", "error")

    private fun voiceFor(situation: String): String {
        situationVoices.lineSequence().map { it.split('=', limit = 2) }
            .firstOrNull { it.size == 2 && it[0].trim() == situation && it[1].isNotBlank() }?.let { return it[1].trim() }
        if (cycleVoices && situation != "reply") {
            val opts = voiceOptions()
            if (opts.isNotEmpty()) return opts[(situations.indexOf(situation) + opts.indexOf(voiceName).coerceAtLeast(0)) % opts.size]
        }
        return voiceName
    }

    private fun applyTts(situation: String = "reply") {
        val engine = tts ?: return
        if (!ttsReady) return
        engine.setLanguage(Locale.forLanguageTag(language))
        val (rm, pm) = if (!cycleVoices) 1f to 1f else when (situation) {
            "error" -> 0.92f to 0.9f
            "ack" -> 1.1f to 1.05f
            "briefing" -> 0.97f to 1f
            else -> 1f to 1f
        }
        engine.setSpeechRate((rate * rm).coerceIn(0.3f, 2f))
        engine.setPitch((pitch * pm).coerceIn(0.3f, 2f))
        val name = voiceFor(situation)
        if (name.isNotEmpty()) {
            try {
                engine.voices?.firstOrNull { it.name == name }?.let { engine.voice = it }
            } catch (_: Exception) {
            }
        }
    }

    /** Every language the installed (free, on-device) speech engine can speak: tag to display name. */
    fun availableLanguages(): List<Pair<String, String>> = try {
        (tts?.availableLanguages ?: emptySet()).map { it.toLanguageTag() to it.getDisplayName(Locale.ENGLISH) }
            .filter { it.first.isNotBlank() && it.first != "und" }.distinctBy { it.first }.sortedBy { it.second }
    } catch (e: Exception) { emptyList() }

    /** Names of installed voices for the current language. */
    fun voiceOptions(): List<String> = try {
        val lang = Locale.forLanguageTag(language).language
        tts?.voices?.filter { it.locale.language == lang }?.map { it.name }?.sorted() ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    /**
     * Listen once. [onHeard] gets the transcript; [onFail] gets a SpeechRecognizer.ERROR_* code (or -1);
     * [onLevel] gets the live microphone level from 0 to 1 for the sound visualizer.
     */
    /** Set when the phone cannot recognise [language]; used instead until the language setting changes. */
    var recognitionOverride: String? = null
    val recognitionLanguage: String get() = recognitionOverride ?: language

    fun listen(onHeard: (String) -> Unit, onFail: (Int) -> Unit, onLevel: (Float) -> Unit, onPartial: (String) -> Unit = {}) {
        stopListening()
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onFail(-1)
            return
        }
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() { rearm(60_000L) }
            override fun onRmsChanged(rmsdB: Float) {
                onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            }

            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {
                rearm(60_000L)
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(onPartial)
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onError(error: Int) {
                release(r)
                onFail(error)
            }

            override fun onResults(results: Bundle?) {
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                release(r)
                if (text.isBlank()) onFail(SpeechRecognizer.ERROR_NO_MATCH) else onHeard(text)
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, recognitionLanguage)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // Auto language: also accept Nepali, Hindi and English so switching mid-chat needs no setting change.
            putStringArrayListExtra("android.speech.extra.ADDITIONAL_LANGUAGES", ArrayList(listOf("en-US", "hi-IN", "ne-NP").filter { it != recognitionLanguage }))
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1300L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
        // Watchdog: some phones leave the recognizer hanging with no result and no error, which looks like "mic off".
        val dog = Runnable {
            if (recognizer === r) {
                try { r.cancel(); r.destroy() } catch (_: Exception) {}
                recognizer = null
                onFail(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            }
        }
        watchdog = dog
        rearm(25_000L)
        r.startListening(intent)
    }

    private var watchdog: Runnable? = null
    private fun rearm(ms: Long) { watchdog?.let { ui.removeCallbacks(it); ui.postDelayed(it, ms) } }

    private fun release(r: SpeechRecognizer) {
        watchdog?.let { ui.removeCallbacks(it) }
        ui.post {
            try {
                r.destroy()
            } catch (_: Exception) {
            }
            if (recognizer === r) recognizer = null
        }
    }

    fun stopListening() {
        watchdog?.let { ui.removeCallbacks(it) }
        recognizer?.let {
            try {
                it.cancel()
                it.destroy()
            } catch (_: Exception) {
            }
        }
        recognizer = null
    }

    // ---- natural (Gemini) speech ----
    var naturalEnabled = false
    var geminiKey = ""
    var geminiVoice = "Aoede"
    var geminiTone = "Natural"
    var geminiModel = GeminiTts.DEFAULT_MODEL
    @Volatile private var naturalUntil = 0L   // free-tier rate limit: use the phone voice until this time
    @Volatile private var speakToken = 0
    @Volatile private var track: android.media.AudioTrack? = null

    private val SLOW_FIRST_CLIP_MS = 2800L

    private fun naturalAvailable() = naturalEnabled && geminiKey.isNotBlank() && System.currentTimeMillis() >= naturalUntil

    /** Speech that can be fed piece by piece while the AI is still writing: [add] each chunk, then call [end] once. */
    interface Speaker {
        fun add(text: String)
        fun end()
    }

    /** Starts a speech session (stops anything already being said). [finished] runs once after [Speaker.end] and the last word. */
    fun beginSpeech(situation: String = "reply", finished: () -> Unit): Speaker {
        stopSpeaking()
        val token = ++speakToken
        return if (naturalAvailable()) NaturalSpeaker(situation, token, finished).also { it.start() } else DeviceSpeaker(situation, token, finished)
    }

    fun speak(text: String, situation: String = "reply", finished: () -> Unit) {
        if (text.isBlank()) { finished(); return }
        val s = beginSpeech(situation, finished)
        s.add(text)
        s.end()
    }

    /** Gemini speech: sentences are turned into audio one ahead of playback; falls back to the phone voice if nothing could be played. */
    private inner class NaturalSpeaker(val situation: String, val token: Int, val finished: () -> Unit) : Speaker {
        private val key = geminiKey
        private val model = geminiModel
        private val voiceName = geminiVoice
        private val tone = if (situation == "error") "Empathetic" else geminiTone
        private val todo = java.util.concurrent.LinkedBlockingQueue<String>()
        private val pcm = java.util.concurrent.LinkedBlockingQueue<ByteArray>()
        private val all = StringBuilder()
        private val lock = Any()
        private val stopMark = "\u0000end"
        private val doneMark = ByteArray(0)
        private val failMark = ByteArray(1)
        private var ended = false
        private var playerDone = false
        private var fired = false
        @Volatile private var device: DeviceSpeaker? = null
        @Volatile private var played = false
        @Volatile private var firstAddAt = 0L

        fun start() {
            Thread { fetch() }.apply { isDaemon = true }.start()
            Thread { play() }.apply { isDaemon = true }.start()
        }

        override fun add(text: String) {
            if (text.isBlank()) return
            synchronized(lock) {
                if (ended) return
                if (firstAddAt == 0L) firstAddAt = System.currentTimeMillis()
                all.append(text).append(' ')
                val d = device
                if (d != null) { d.add(text); return }
                for (c in GeminiTts.chunk(text.replace(Regex("\\s+"), " "))) todo.put(c)
            }
        }

        override fun end() {
            synchronized(lock) {
                if (ended) return
                ended = true
                val d = device
                if (d != null) d.end() else todo.put(stopMark)
            }
            tryFinish()
        }

        private fun fetch() {
            try {
                var idle = 0
                while (token == speakToken && device == null) {
                    val c = todo.poll(1, java.util.concurrent.TimeUnit.SECONDS)
                    if (c == null) { if (++idle > 180) break else continue }
                    idle = 0
                    if (c == stopMark) { pcm.put(doneMark); return }
                    pcm.put(GeminiTts.synthesize(key, model, c, voiceName, tone))
                }
            } catch (e: Exception) {
                if (e is GeminiTts.Failure && e.code == 429) naturalUntil = System.currentTimeMillis() + 90_000
                else if (e is GeminiTts.Failure && (e.code == 400 || e.code == 403 || e.code == 404)) naturalUntil = System.currentTimeMillis() + 10 * 60_000
                else naturalUntil = System.currentTimeMillis() + 20_000
                pcm.put(failMark)
            }
        }

        private fun play() {
            var at: android.media.AudioTrack? = null
            var frames = 0L
            try {
                val min = android.media.AudioTrack.getMinBufferSize(GeminiTts.SAMPLE_RATE, android.media.AudioFormat.CHANNEL_OUT_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
                at = android.media.AudioTrack.Builder()
                    .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ASSISTANT).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(android.media.AudioFormat.Builder().setSampleRate(GeminiTts.SAMPLE_RATE).setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(maxOf(min, 8192) * 4).setTransferMode(android.media.AudioTrack.MODE_STREAM).build()
                track = at
                at.play()
                var idleMs = 0L
                while (token == speakToken) {
                    val wait = if (played) 1000L else 150L
                    val data = pcm.poll(wait, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (data == null) {
                        // Gemini's voice can take several seconds to produce the first sentence. Rather than leave the
                        // person in silence, say it with the phone's voice (and skip Gemini's voice for a short while).
                        if (!played && firstAddAt != 0L && System.currentTimeMillis() - firstAddAt > SLOW_FIRST_CLIP_MS) {
                            naturalUntil = System.currentTimeMillis() + 120_000
                            fallBack()
                            return
                        }
                        idleMs += wait
                        if (idleMs > 180_000) break else continue
                    }
                    idleMs = 0
                    if (data === doneMark) break
                    if (data === failMark) {
                        if (!played) { fallBack(); return }
                        break
                    }
                    played = true
                    var off = 0
                    while (off < data.size && token == speakToken) {
                        val n = minOf(2400, data.size - off)
                        at.write(data, off, n)
                        WidgetBus.mouth = GeminiTts.level(data, off, n)
                        off += n
                    }
                    frames += data.size / 2
                }
                if (token == speakToken) {
                    // let the buffered tail finish before reporting "done", so the mic never hears the end of our own voice
                    val deadline = System.currentTimeMillis() + 3000
                    while (token == speakToken && at.playbackHeadPosition < frames && System.currentTimeMillis() < deadline) {
                        try { Thread.sleep(20) } catch (_: Exception) {}
                    }
                    at.stop()
                }
            } catch (_: Exception) {
            } finally {
                WidgetBus.mouth = 0f
                try { at?.release() } catch (_: Exception) {}
                if (track === at) track = null
                synchronized(lock) { playerDone = true }
                tryFinish()
            }
        }

        private fun fallBack() {
            synchronized(lock) {
                if (token != speakToken || device != null) return
                val d = DeviceSpeaker(situation, token) { deviceFinished() }
                device = d
                d.add(all.toString().trim())
                if (ended) d.end()
            }
        }

        private fun deviceFinished() {
            val go = synchronized(lock) { if (fired) false else { fired = true; true } }
            if (go) finished()
        }

        private fun tryFinish() {
            val go = synchronized(lock) {
                if (fired || device != null || !ended || !playerDone || token != speakToken) false else { fired = true; true }
            }
            if (go) ui.post { if (token == speakToken) finished() }
        }
    }

    /** The phone's own voice. Utterances are queued, and [finished] runs after the last one once [end] was called. */
    private inner class DeviceSpeaker(val situation: String, val token: Int, val finished: () -> Unit) : Speaker {
        private val ids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        private val lock = Any()
        private var ended = false
        private var fired = false
        private var prepared = false

        override fun add(text: String) {
            val engine = tts
            if (engine == null || !ttsReady || text.isBlank()) return
            synchronized(lock) {
                if (!prepared) {
                    prepared = true
                    applyTts(if (situation == "reply" && text.length > 350) "briefing" else situation)
                    // Mirror the reply's language: Devanagari text is spoken with a Nepali/Hindi voice when the engine has one.
                    if (Persona.isDevanagari(text)) {
                        try {
                            val have = engine.availableLanguages ?: emptySet()
                            val pick = listOf("ne-NP", "hi-IN").map { Locale.forLanguageTag(it) }.firstOrNull { l -> have.any { it.language == l.language } }
                            if (pick != null) engine.setLanguage(pick)
                        } catch (_: Exception) {}
                    }
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) { settle(utteranceId) }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { settle(utteranceId) }
                    })
                }
                val id = UUID.randomUUID().toString()
                ids.add(id)
                engine.speak(text, TextToSpeech.QUEUE_ADD, null, id)
            }
        }

        override fun end() {
            synchronized(lock) { ended = true }
            maybeFinish()
        }

        private fun settle(id: String?) {
            if (id != null && ids.remove(id)) maybeFinish()
        }

        private fun maybeFinish() {
            val go = synchronized(lock) { if (fired || !ended || ids.isNotEmpty()) false else { fired = true; true } }
            if (go) ui.post { if (token == speakToken) finished() }
        }
    }

    fun stopSpeaking() {
        speakToken++
        WidgetBus.mouth = 0f
        try { track?.pause(); track?.flush(); track?.release() } catch (_: Exception) {}
        track = null
        tts?.stop()
    }

    fun shutdown() {
        stopListening()
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}
