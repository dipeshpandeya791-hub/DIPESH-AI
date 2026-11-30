package com.dipesh.ai.studio

import java.util.Random

/**
 * Instant answers to greetings and small talk (English, Nepali, Hindi), so they never wait for the AI:
 * no internet, no quota, no delay. Only whole short phrases match; anything with a real question goes to the AI.
 */
object SmallTalk {
    data class Reply(val text: String, val event: String? = null)

    private fun norm(s: String): String {
        val sb = StringBuilder()
        for (ch in s.lowercase()) {
            val deva = ch.code in 0x0900..0x097F && ch.code != 0x0964 && ch.code != 0x0965 // Devanagari, without the danda marks
            sb.append(if (ch.isLetterOrDigit() || deva) ch else ' ')
        }
        return sb.toString().trim().replace(Regex("\\s+"), " ")
    }

    private const val CALL = "(?: dipesh| ai| there| buddy| friend)?"
    private val greet = Regex("^(?:(?:hey|hi|hello|ok|okay) )?(?:hi+|hello+|hey+|heya|hiya|yo|namaste|namaskar|namaskaar|good day|नमस्ते|नमस्कार|हेलो|हेल्लो|हैलो|हाइ|हाय|प्रणाम)$CALL(?: दिपेश)?$")
    private val presence = Regex("^(?:(?:hey|hi|hello|ok|okay) )?(?:dipesh(?: ai)?|are you there|you there|can you hear me|are you listening|दिपेश)$")
    private val thanks = Regex("^(?:thanks|thank you|thank u|thankyou|thx|ty|many thanks|thanks a lot|thank you so much|thanks so much|dhanyabad|dhanyabaad|dhanyavad|shukriya|धन्यवाद|धन्यबाद|शुक्रिया|आभार)(?: dipesh| ai| buddy| a lot| so much)*$")
    private val night = Regex("^(?:good night|goodnight|gn|night night|sweet dreams|शुभ रात्रि|शुभरात्रि|शुभ रात्री)$CALL$")
    private val bye = Regex("^(?:bye+|goodbye|good bye|see you(?: later| soon| tomorrow)?|see ya|take care|talk to you later|ttyl|alvida|अलविदा|बाइ|बाय|फेरि भेटौँला|फिर मिलेंगे)$CALL$")
    private val howAreYou = Regex("^(?:(?:hi|hello|hey) )?(?:how are you(?: doing| today| feeling)?|how r u|how are u|how do you do|how is it going|hows it going|how s it going|whats up|what s up|wassup|sup|how have you been|kasto cha|kasto chha|k cha|ke cha|k chha|ke chha|कस्तो छ|कस्तो छौ|तपाईं कस्तो हुनुहुन्छ|के छ|कैसे हो|आप कैसे हैं|क्या हाल है|क्या हाल)$CALL(?: today)?$")
    private val who = Regex("^(?:who are you|who r u|what are you|what is your name|what s your name|whats your name|tell me your name|your name|introduce yourself|tum kaun ho|aap kaun ho|tapai ko ho|timi ko hau|तिमी को हौ|तपाईं को हुनुहुन्छ|तिम्रो नाम के हो|तपाईंको नाम के हो|तुम कौन हो|आप कौन हैं|तुम्हारा नाम क्या है|आपका नाम क्या है)$")
    private val praise = Regex("^(?:i love you|love you|i like you|you are the best|you re the best|you are awesome|you re awesome|you are great|you re great|you are amazing|you re amazing|you are smart|you re smart|good job|great job|well done|nice work|nice one)$CALL$")

    private fun <T> pick(l: List<T>, rnd: Random): T = l[rnd.nextInt(l.size)]

    /**
     * [hour] is the local hour 0-23, [name] the user's name (may be blank) and [lang] the app language tag such as "ne-NP".
     * Returns null when the text is not small talk.
     */
    fun parse(text: String, hour: Int, name: String, lang: String, rnd: Random = Random()): Reply? {
        val t = norm(text)
        if (t.isEmpty() || t.length > 60) return null
        val devanagari = text.any { it.code in 0x0900..0x097F }
        val l = if (!devanagari) "en" else if (lang.startsWith("hi")) "hi" else "ne"
        val who1 = name.trim()
        val n = if (who1.isEmpty()) "" else if (l == "en") ", $who1" else " $who1"

        fun say(en: List<String>, ne: List<String>, hi: List<String>, event: String? = null): Reply =
            Reply(pick(when (l) { "ne" -> ne; "hi" -> hi; else -> en }, rnd).replace("{n}", n), event)

        return when {
            greet.matches(t) -> {
                val part = when { hour < 12 -> "Good morning"; hour < 17 -> "Good afternoon"; else -> "Good evening" }
                say(
                    listOf("$part{n}! What can I do for you?", "Hello{n}! I'm listening.", "Hey{n}! What shall we do?", "Hi{n}! Ready when you are."),
                    listOf("नमस्ते{n}! म तपाईंलाई कसरी सहयोग गर्न सक्छु?", "नमस्कार{n}! भन्नुहोस्, के गरौँ?"),
                    listOf("नमस्ते{n}! बताइए, मैं क्या करूँ?", "हेलो{n}! मैं सुन रहा हूँ।"),
                    "wave"
                )
            }
            presence.matches(t) -> say(
                listOf("Yes{n}, I'm here. What do you need?", "I'm here{n}. Go ahead."),
                listOf("हजुर{n}, म यहीँ छु। के चाहियो?"),
                listOf("जी{n}, मैं यहीं हूँ। क्या चाहिए?"),
                "wave"
            )
            thanks.matches(t) -> say(
                listOf("You're welcome{n}!", "Anytime{n}!", "Happy to help{n}!"),
                listOf("स्वागत छ{n}!", "केही छैन{n}, म सधैं हाजिर छु!"),
                listOf("कोई बात नहीं{n}!", "आपका स्वागत है{n}!"),
                "success"
            )
            night.matches(t) -> say(
                listOf("Good night{n}. Sleep well!", "Sweet dreams{n}. I'll be here in the morning."),
                listOf("शुभ रात्रि{n}! राम्रोसँग सुत्नुहोस्।"),
                listOf("शुभ रात्रि{n}! अच्छे से सोइए।"),
                "wave"
            )
            bye.matches(t) -> say(
                listOf("Bye{n}! I'll be right here when you need me.", "See you soon{n}!"),
                listOf("बाइ{n}! फेरि भेटौँला।"),
                listOf("अलविदा{n}! फिर मिलेंगे।"),
                "wave"
            )
            howAreYou.matches(t) -> say(
                listOf("I'm doing great, thanks for asking{n}! How are you feeling today?", "All good here{n}! How about you?"),
                listOf("म एकदम राम्रो छु{n}! तपाईं कस्तो हुनुहुन्छ?"),
                listOf("मैं बिल्कुल बढ़िया हूँ{n}! आप कैसे हैं?"),
                "success"
            )
            who.matches(t) -> say(
                listOf("I'm DIPESH AI, your personal assistant. I can chat, set timers, keep lists, control your phone and a lot more."),
                listOf("म DIPESH AI हुँ, तपाईंको व्यक्तिगत सहायक। म कुरा गर्न, टाइमर लगाउन, सूची राख्न र फोन चलाउन सक्छु।"),
                listOf("मैं DIPESH AI हूँ, आपका निजी सहायक। मैं बात कर सकता हूँ, टाइमर लगा सकता हूँ, सूची रख सकता हूँ और फोन चला सकता हूँ।")
            )
            praise.matches(t) -> say(
                listOf("Thank you{n}, that made my day!", "That's kind of you{n}. I'm glad to help!"),
                listOf("धन्यवाद{n}, तपाईंले मेरो दिन बनाइदिनुभयो!"),
                listOf("शुक्रिया{n}, आपने मेरा दिन बना दिया!"),
                "celebrate"
            )
            else -> null
        }
    }
}
