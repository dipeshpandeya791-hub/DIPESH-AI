package com.dipesh.ai

/**
 * Picks how hard the AI should think about a message. Thinking longer gives better answers to hard problems
 * but delays the first word, so greetings, phone commands and quick facts use the lightest setting.
 * [Level.api] is the Gemini `thinkingLevel` value (newer Gemini models think a lot when it is left unset, which delays the first word, so it is always set); [Level.maxTokens]
 * is the answer budget (thinking counts against it, so deep thinking needs more room); [Level.waitSec] is how
 * long to wait for the answer to start before giving up on that connection and trying a fresh one.
 */
object Effort {
    enum class Level(val api: String?, val maxTokens: Int, val waitSec: Int) {
        FAST("low", 2048, 20), BALANCED("medium", 4096, 30), DEEP("high", 8192, 60)
    }

    private val deepWords = Regex(
        "\\b(coding|python|kotlin|javascript|typescript|html|css|(my|this|that|the|some|a) (code|program|script|function)|" +
            "debug|bug|exception|stack ?trace|compile|algorithm|regex|sql|github|refactor|" +
            "solve|prove|proof|derive|equation|integral|calculus|theorem|probability|statistics|optimi[sz]e|architecture|" +
            "strategy|business plan|analy[sz]e|analysis|compare|pros and cons|step by step|essay|research|" +
            "summari[sz]e (this|the|that)|write (a|an|the|me a|me an) [a-z ]{0,24}(story|essay|report|email|letter|poem|speech|article|script|program|code|plan))\\b"
    )
    private val reasonWords = Regex(
        "\\b(why|how does|how do|how can|how would|explain|difference|what if|should i|which is better|recommend|advice|decide|meaning of|" +
            "pros|cons|tips|ideas|suggest|translate)\\b|किन|कसरी|के फरक|समझा|व्याख्या|सुझाव|क्यों|कैसे|अंतर"
    )

    fun choose(text: String, mode: Persona.Mode = Persona.Mode.NORMAL, voice: Boolean = false, hasImage: Boolean = false): Level {
        val t = text.trim()
        if (t.isEmpty() || hasImage) return Level.BALANCED
        val lower = t.lowercase()
        val words = t.split(Regex("\\s+")).size
        val marks = t.count { it == '.' || it == '?' || it == '!' || it == '।' }
        val deepHit = deepWords.containsMatchIn(lower) || t.contains("```")
        // Someone talking to the assistant wants an answer now: a short spoken question never gets the slowest setting.
        if (deepHit && voice && words <= 40 && marks < 5 && !t.contains("```")) return if (mode == Persona.Mode.BOSS) Level.FAST else Level.BALANCED
        if (deepHit || words > 60 || marks >= 5) return Level.DEEP
        if (mode == Persona.Mode.BOSS) return Level.FAST
        if (mode == Persona.Mode.STUDY) return Level.BALANCED
        val reasoning = reasonWords.containsMatchIn(lower)
        if (reasoning && !(voice && words <= 12)) return Level.BALANCED
        if (words > 25) return Level.BALANCED
        return Level.FAST
    }
}

/** The `thinkingLevel` to send: spoken conversations think lightly unless the question is truly hard. */
fun Effort.Level.thinkingFor(voice: Boolean): String? = if (voice && this != Effort.Level.DEEP) "low" else api

/**
 * How to ask each Gemini family for the right amount of thinking. Gemini 3 takes a named level; Gemini 2.5 takes a
 * token budget instead (and rejects the level). [lowOnly] is set for models that rejected "medium" or "high".
 */
object Thinking {
    /** The (field name, value) to put inside `thinkingConfig`, value being a String level or an Int budget. */
    fun config(model: String, level: Effort.Level, voice: Boolean, lowOnly: Boolean = false): Pair<String, Any> {
        val m = model.lowercase()
        if (m.contains("gemini-2.5")) {
            val light = voice && level != Effort.Level.DEEP
            val min = if (m.contains("pro")) 128 else 0 // the Pro model cannot switch thinking off
            val budget = when {
                light || level == Effort.Level.FAST -> min
                level == Effort.Level.BALANCED -> 1024
                else -> 8192
            }
            return "thinkingBudget" to budget
        }
        val wanted = level.thinkingFor(voice) ?: "low"
        return "thinkingLevel" to (if (lowOnly && wanted != "low") "low" else wanted)
    }
}

/** Tidies the chat history before it is sent to the AI. */
object ChatHistory {
    /**
     * Keeps the last [limit] messages, starts at a user message and joins neighbours with the same role.
     * (Interrupting a reply leaves two user messages in a row, which some models reject.)
     */
    fun prepare(history: List<ChatMsg>, limit: Int = 20): List<ChatMsg> {
        val out = ArrayList<ChatMsg>()
        for (m in history.takeLast(limit).dropWhile { it.role != "user" }) {
            val last = out.lastOrNull()
            if (last != null && last.role == m.role) out[out.size - 1] = ChatMsg(m.role, last.text + "\n\n" + m.text)
            else out.add(m)
        }
        return out
    }
}

/** Which Gemini models to try, in order. */
object Models {
    /** How long an overloaded model goes to the back of the line. */
    const val BUSY_MS = 10 * 60_000L

    /**
     * The chosen model first, then names that follow Google's newest models (these keep working when a numbered model is
     * retired for new keys), then a few numbered ones. Unknown or retired names just answer 404 and are skipped.
     */
    fun chain(preferred: String): List<String> =
        listOf(preferred.trim(), "gemini-flash-latest", "gemini-flash-lite-latest", "gemini-3.8-flash", "gemini-3.6-flash", "gemini-2.5-flash")
            .filter { it.isNotEmpty() }.distinct()

    /** How long a model that answered 404 is left out. */
    const val GONE_MS = 24 * 60 * 60_000L
}
