package com.dipesh.ai

import com.dipesh.ai.Persona.Mood
import com.dipesh.ai.pet.Act
import com.dipesh.ai.pet.YetiBrain
import com.dipesh.ai.studio.MoodEntry
import com.dipesh.ai.studio.Moods
import com.dipesh.ai.studio.SmallTalk
import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class SpeechTextTest {
    @Test fun stripsMarkdownLinksAndEmoji() {
        assertEquals("Bold and code here", SpeechText.clean("**Bold** and `code` here"))
        assertEquals("Visit link now", SpeechText.clean("Visit https://example.com now"))
        assertEquals("Docs are here", SpeechText.clean("[Docs](https://x.y/z) are here"))
        val e = SpeechText.clean("Great job 🎉😊")
        assertTrue(e, e.startsWith("Great job"))
        assertFalse(e.contains("🎉"))
    }

    @Test fun listsAndLinesBecomeSentences() {
        assertEquals("one. two", SpeechText.clean("- one\n- two"))
        assertEquals("First. Second", SpeechText.clean("1. First\n2. Second"))
        assertEquals("Look code block. ok", SpeechText.clean("Look ```a=1``` ok"))
    }
}

class SpeechChunkerTest {
    @Test fun firstSentenceIsReleasedAsSoonAsItIsComplete() {
        val c = SpeechChunker()
        assertEquals(listOf("Hello there, how can I help you today?"), c.feed("Hello there, how can I help you today? I"))
        assertTrue(c.feed("Hello there, how can I help you today? I can set timers. And more").isEmpty()) // short: merged later
        assertEquals(listOf("I can set timers. And more"), c.finish("Hello there, how can I help you today? I can set timers. And more"))
    }

    @Test fun aFullStopAtTheEndMightBeADecimalSoItWaits() {
        val c = SpeechChunker()
        assertTrue(c.feed("It costs 3.").isEmpty())
        assertEquals(listOf("It costs 3.5 dollars today."), c.feed("It costs 3.5 dollars today. "))
    }

    @Test fun abbreviationsAreNotSentenceEnds() {
        val c = SpeechChunker()
        assertEquals(listOf("Dr. Smith will see you now."), c.feed("Dr. Smith will see you now. Next"))
    }

    @Test fun codeBlocksAreNeverSpoken() {
        val c = SpeechChunker()
        val chunks = c.finish("Here is the code:\n```python\nprint(1)\n```\nThat prints one.")
        val all = chunks.joinToString(" ")
        assertFalse(all, all.contains("print(1)"))
        assertTrue(all, all.contains("code block"))
        assertTrue(all, all.contains("That prints one."))
    }

    @Test fun anUnfinishedCodeBlockIsHeldBack() {
        val c = SpeechChunker()
        assertTrue(c.feed("Look:\n```python\nprint(").isEmpty())
        val all = (c.feed("Look:\n```python\nprint(1)\n```\nAll done, enjoy it.") + c.finish("Look:\n```python\nprint(1)\n```\nAll done, enjoy it.")).joinToString(" ")
        assertFalse(all, all.contains("print"))
        assertTrue(all, all.contains("All done, enjoy it."))
    }

    @Test fun feedingInTinyStepsGivesTheSameSpeechAsAllAtOnce() {
        val texts = listOf(
            "Hello! How are you today? I'm fine. Let me tell you about Dr. Smith, who lives at 12.5 Main Street. He said: \"Wow!\" Then he left.",
            "Here are three tips:\n1. Drink water.\n2. Sleep early.\n3. Walk daily.\nThat's it!",
            "नमस्ते! तपाईंलाई कस्तो छ? म ठीक छु। धन्यवाद।",
            "No punctuation at all just a long run of words that keeps going and going without stopping",
            "Step one.\n\n```js\nlet a = 1;\n```\n\nStep two is easy. Done."
        )
        for (t in texts) {
            val oneShot = SpeechChunker().finish(t).joinToString(" ")
            val c = SpeechChunker()
            val got = ArrayList<String>()
            for (i in 1..t.length) got += c.feed(t.substring(0, i))
            got += c.finish(t)
            assertEquals(t, oneShot, got.joinToString(" "))
        }
    }

    @Test fun shortSentencesAreMergedAndNothingIsLost() {
        val c = SpeechChunker()
        val out = c.finish("Yes. Sure. Okay. Fine. Good. Great. Nice. Done.")
        assertEquals(listOf("Yes. Sure. Okay. Fine.", "Good. Great. Nice. Done."), out) // 2 voice requests, not 8
        assertEquals("Yes. Sure. Okay. Fine. Good. Great. Nice. Done.", out.joinToString(" "))
    }
}

class EffortTest {
    @Test fun quickThingsThinkLightly() {
        assertEquals(Effort.Level.FAST, Effort.choose("hello"))
        assertEquals(Effort.Level.FAST, Effort.choose("open youtube"))
        assertEquals(Effort.Level.FAST, Effort.choose("what time is it in Tokyo"))
    }

    @Test fun hardThingsThinkDeeply() {
        assertEquals(Effort.Level.DEEP, Effort.choose("debug this error in my kotlin code"))
        assertEquals(Effort.Level.DEEP, Effort.choose("write me a story about a dragon"))
        assertEquals(Effort.Level.DEEP, Effort.choose("solve x squared minus 4 equals 0"))
        assertEquals(Effort.Level.DEEP, Effort.choose((1..70).joinToString(" ") { "word" }))
    }

    @Test fun reasoningQuestionsAreInTheMiddleAndVoiceStaysQuick() {
        assertEquals(Effort.Level.BALANCED, Effort.choose("why is the sky blue"))
        assertEquals(Effort.Level.FAST, Effort.choose("why is the sky blue", voice = true))
        assertEquals(Effort.Level.BALANCED, Effort.choose("यो किन हुन्छ"))
        assertEquals(Effort.Level.FAST, Effort.choose("यो किन हुन्छ", voice = true))
    }

    @Test fun modesAndImagesChangeTheChoice() {
        assertEquals(Effort.Level.FAST, Effort.choose("explain quantum computing", Persona.Mode.BOSS))
        assertEquals(Effort.Level.BALANCED, Effort.choose("hi", Persona.Mode.STUDY))
        assertEquals(Effort.Level.BALANCED, Effort.choose("hi", hasImage = true))
        assertEquals(Effort.Level.BALANCED, Effort.choose("  "))
    }

    @Test fun apiValues() {
        assertEquals("low", Effort.Level.FAST.api)
        assertEquals("medium", Effort.Level.BALANCED.api)
        assertEquals("high", Effort.Level.DEEP.api)
    }
}

class ChatHistoryTest {
    @Test fun startsWithTheUserAndJoinsNeighbours() {
        val out = ChatHistory.prepare(listOf(ChatMsg("assistant", "a"), ChatMsg("user", "u1"), ChatMsg("user", "u2"), ChatMsg("assistant", "r")))
        assertEquals(listOf(ChatMsg("user", "u1\n\nu2"), ChatMsg("assistant", "r")), out)
    }

    @Test fun keepsOnlyTheLastTwenty() {
        val all = (0 until 25).map { ChatMsg(if (it % 2 == 0) "user" else "assistant", "m$it") }
        val out = ChatHistory.prepare(all)
        assertEquals("user", out.first().role)
        assertEquals("m24", out.last().text)
        assertEquals(19, out.size)
    }
}

class SmallTalkTest {
    private fun say(t: String, hour: Int = 9, name: String = "", lang: String = "en-US", rnd: Random = Random(1)) =
        SmallTalk.parse(t, hour, name, lang, rnd)

    @Test fun greetingsAreAnsweredInstantly() {
        val r = say("Hello!")!!
        assertEquals("wave", r.event)
        assertTrue(r.text.isNotBlank())
        assertEquals("wave", say("namaste")!!.event)
        assertEquals("wave", say("Hey Dipesh")!!.event)
    }

    @Test fun greetingFollowsTheTimeOfDayAndUsesTheName() {
        val r = Random(99) // one generator, drawn many times (sequential seeds would all pick the same variant)
        val mornings = (0 until 60).map { say("hi", hour = 9, name = "Dipesh", rnd = r)!!.text }
        assertTrue(mornings.all { it.contains(", Dipesh") })
        assertTrue(mornings.any { it.contains("Good morning") })
        assertTrue(mornings.none { it.contains("Good evening") })
        val evenings = (0 until 60).map { say("hi", hour = 20, rnd = r)!!.text }
        assertTrue(evenings.any { it.contains("Good evening") })
    }

    @Test fun differentKindsOfSmallTalk() {
        assertEquals("success", say("Thanks!")!!.event)
        assertEquals("success", say("thank you so much")!!.event)
        assertEquals("wave", say("good night")!!.event)
        assertEquals("wave", say("bye")!!.event)
        assertEquals("success", say("how are you?")!!.event)
        assertEquals("success", say("what's up")!!.event)
        assertEquals("success", say("k cha")!!.event)
        assertEquals("celebrate", say("I love you")!!.event)
        assertTrue(say("Who are you?")!!.text.contains("DIPESH AI"))
        assertNull(say("Who are you?")!!.event)
    }

    @Test fun nepaliAndHindiRepliesStayInTheirScript() {
        val r = Random(99)
        val ne = (0 until 40).map { say("धन्यवाद", lang = "ne-NP", rnd = r)!!.text }
        assertTrue(ne.all { t -> t.any { it.code in 0x0900..0x097F } })
        assertTrue(ne.any { it.contains("स्वागत") })
        val hi = (0 until 40).map { say("शुक्रिया", lang = "hi-IN", rnd = r)!!.text }
        assertTrue(hi.any { it.contains("कोई बात नहीं") })
        assertTrue((0 until 40).any { say("नमस्ते", lang = "ne-NP", rnd = r)!!.text.contains("तपाईं") })
        assertTrue(say("शुभ रात्रि", lang = "hi-IN")!!.text.contains("शुभ रात्रि"))
    }

    @Test fun realQuestionsAreLeftForTheAi() {
        assertNull(say("hello can you open youtube"))
        assertNull(say("what is the weather"))
        assertNull(say("thanks for the reminder, set a timer for 5 minutes"))
        assertNull(say("how are you doing with the project report"))
        assertNull(say(""))
        assertNull(say("hello ".repeat(20)))
    }
}

class MoodsTest {
    private fun e(day: Long, m: Mood, w: Int = 1) = MoodEntry(day, m, w)

    @Test fun neutralIsNeverRecordedByDetection() {
        assertTrue(Moods.add(emptyList(), 5, Mood.NEUTRAL).isEmpty())
        assertEquals(1, Moods.add(emptyList(), 5, Mood.HAPPY).size)
    }

    @Test fun aCheckInOutweighsDetectionAndReplacesTheEarlierCheckIn() {
        var l = Moods.add(emptyList(), 10, Mood.SAD)
        l = Moods.checkIn(l, 10, Mood.HAPPY)
        l = Moods.checkIn(l, 10, Mood.TIRED)
        assertEquals(2, l.size) // the detected SAD plus the latest check-in
        assertEquals(Mood.TIRED, Moods.dominant(l, 10))
    }

    @Test fun tiesGoToTheMostRecentFeeling() {
        val l = listOf(e(5, Mood.SAD), e(5, Mood.HAPPY))
        assertEquals(Mood.HAPPY, Moods.dominant(l, 5))
        assertNull(Moods.dominant(l, 6))
    }

    @Test fun weekIsSevenDaysEndingToday() {
        val w = Moods.week(listOf(e(8, Mood.HAPPY), e(10, Mood.TIRED), e(2, Mood.SAD)), 10)
        assertEquals(7, w.size)
        assertEquals(Mood.HAPPY, w[4])
        assertEquals(Mood.TIRED, w[6])
        assertEquals(2, w.filterNotNull().size) // day 2 is too old
    }

    @Test fun summaries() {
        assertTrue(Moods.summary(emptyList(), 10).contains("don't have any mood notes"))
        val good = Moods.summary(listOf(e(8, Mood.HAPPY), e(9, Mood.HAPPY), e(10, Mood.HAPPY)), 10)
        assertTrue(good, good.contains("happy on 3 days"))
        assertTrue(good, good.contains("good week"))
        val heavy = Moods.summary((7..10L).map { e(it, Mood.TIRED) }, 10)
        assertTrue(heavy, heavy.contains("tired on 4 days"))
        assertTrue(heavy, heavy.contains("heavy week"))
        val mixed = Moods.summary(listOf(e(8, Mood.HAPPY), e(9, Mood.HAPPY), e(10, Mood.TIRED)), 10)
        assertTrue(mixed, mixed.contains("happy on 2 days and tired on 1 day"))
    }

    @Test fun recognisesRequestsForTheSummary() {
        assertTrue(Moods.isSummaryRequest("How was my mood this week"))
        assertTrue(Moods.isSummaryRequest("show my mood history"))
        assertFalse(Moods.isSummaryRequest("I'm in a good mood"))
        assertFalse(Moods.isSummaryRequest("what's the weather"))
    }

    @Test fun jsonRoundTripAndBadData() {
        val l = listOf(e(1, Mood.HAPPY), e(2, Mood.SAD, 3))
        assertEquals(l, Moods.fromJson(Moods.toJson(l)))
        assertTrue(Moods.fromJson("garbage").isEmpty())
        assertEquals(1, Moods.fromJson("[[1,\"HAPPY\",1],[2,\"NOPE\",1]]").size)
    }

    @Test fun everyMoodHasALabelAnIconAndAReply() {
        for (m in Mood.values()) {
            assertTrue(Moods.label(m).isNotBlank())
            assertTrue(Moods.icon(m).isNotBlank())
            assertTrue(Moods.checkInReply(m).isNotBlank())
        }
    }
}

class PetEventsTest {
    @Test fun waveAndComfortEventsMakeTheYetiReact() {
        val b = YetiBrain(Random(3), sleepAfterMs = 10_000L)
        b.react("wave", 5L); assertEquals(Act.WAVE, b.act)
        b.react("comfort", 6L); assertEquals(Act.SAD, b.act)
    }
}
