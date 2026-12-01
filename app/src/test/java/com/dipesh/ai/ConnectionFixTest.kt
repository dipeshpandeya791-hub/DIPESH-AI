package com.dipesh.ai

import com.dipesh.ai.net.Diagnostics
import com.dipesh.ai.net.Ipv4First
import com.dipesh.ai.net.NetErrors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Test

class NetErrorsTest {
    @Test fun kindsAreRecognised() {
        assertEquals(NetErrors.Kind.NO_HOST, NetErrors.kind(UnknownHostException("x")))
        assertEquals(NetErrors.Kind.TIMEOUT, NetErrors.kind(SocketTimeoutException("timeout")))
        assertEquals(NetErrors.Kind.CANNOT_CONNECT, NetErrors.kind(ConnectException("refused")))
        assertEquals(NetErrors.Kind.SECURE, NetErrors.kind(SSLHandshakeException("bad cert")))
        assertEquals(NetErrors.Kind.DROPPED, NetErrors.kind(EOFException()))
        assertEquals(NetErrors.Kind.DROPPED, NetErrors.kind(IOException("unexpected end of stream on https://x")))
        assertEquals(NetErrors.Kind.OTHER, NetErrors.kind(IOException("weird")))
    }

    @Test fun theCauseChainIsSearched() {
        assertEquals(NetErrors.Kind.TIMEOUT, NetErrors.kind(IOException("wrapper", SocketTimeoutException("read timed out"))))
    }

    @Test fun explanationNamesTheProblemAndKeepsTheTechnicalReason() {
        val text = NetErrors.explain(SocketTimeoutException("timeout"), "Gemini")
        assertTrue(text.contains("Gemini didn't answer in time"))
        assertTrue(text.contains("SocketTimeoutException: timeout"))
        assertTrue(text.contains("Test connection"))
        assertFalse(NetErrors.explain(UnknownHostException("h"), "Gemini").startsWith("I couldn't reach my brain"))
    }

    @Test fun technicalUsesTheInnermostCause() {
        assertEquals("UnknownHostException: dns", NetErrors.technical(IOException("outer", UnknownHostException("dns"))))
        assertEquals("EOFException", NetErrors.technical(EOFException()))
    }
}

class Ipv4FirstTest {
    private fun v4(last: Int) = InetAddress.getByAddress(byteArrayOf(142.toByte(), 250.toByte(), 80.toByte(), last.toByte()))
    private fun v6(last: Int) = InetAddress.getByAddress(ByteArray(16) { if (it == 15) last.toByte() else 0x20.toByte() })

    @Test fun ipv4GoesFirstAndTheListIsShort() {
        val out = Ipv4First.order(listOf(v6(1), v6(2), v6(3), v4(1), v4(2), v4(3), v4(4)))
        assertEquals(listOf(v4(1), v4(2), v4(3), v6(1), v6(2)), out)
    }

    @Test fun ipv6OnlyStillWorks() {
        assertEquals(4, Ipv4First.order((1..6).map { v6(it) }).size)
        assertTrue(Ipv4First.order(emptyList()).isEmpty())
    }
}

class DiagnosticsTest {
    private fun step(code: String, ok: Boolean, detail: String = "", ms: Long = 100) = Diagnostics.Step(code, ok, ms, detail, code)

    @Test fun recognisesConnectionRequests() {
        for (q in listOf("check my internet", "Test the connection", "can you check my connection please", "why can't you connect", "are you online", "connection test", "hey dipesh check internet")) {
            assertTrue(q, Diagnostics.isRequest(q))
        }
        for (q in listOf("check the weather", "open youtube", "what is the internet", "test my knowledge of history")) {
            assertFalse(q, Diagnostics.isRequest(q))
        }
    }

    @Test fun formatShowsEachStep() {
        val text = Diagnostics.format(listOf(step("dns", true, "2 IPv4, 1 IPv6", 40), step("key", false, "HTTP 403: bad key", 1500)))
        assertEquals("✓ dns: 40 ms (2 IPv4, 1 IPv6)\n✗ key: 1.5 s (HTTP 403: bad key)", text)
    }

    @Test fun verdictsPointAtTheFailingStep() {
        assertTrue(Diagnostics.verdict(listOf(step("dns", false, "UnknownHostException"))).contains("can't find Google"))
        assertTrue(Diagnostics.verdict(listOf(step("dns", true), step("v4", false), step("v6", false))).contains("cannot connect"))
        assertTrue(Diagnostics.verdict(listOf(step("dns", true), step("key", false, "no Gemini key is set"))).contains("Add your Gemini API key"))
        assertTrue(Diagnostics.verdict(listOf(step("dns", true), step("key", false, "HTTP 403: denied"))).contains("rejected the API key"))
        assertTrue(Diagnostics.verdict(listOf(step("dns", true), step("key", true), step("answer", false, "HTTP 404: x"))).contains("model name"))
        assertTrue(Diagnostics.verdict(listOf(step("dns", true), step("key", true), step("answer", false, "HTTP 429: x"))).contains("limit"))
        assertTrue(Diagnostics.verdict(listOf(step("dns", true), step("key", true), step("answer", true, ms = 9000))).contains("slow"))
        assertTrue(Diagnostics.verdict(listOf(step("dns", true), step("v6", false), step("key", true), step("answer", true))).contains("IPv6"))
        assertTrue(Diagnostics.verdict(listOf(step("dns", true), step("v4", true), step("key", true), step("answer", true))).startsWith("Everything works"))
    }
}

class VoiceSpeedTest {
    @Test fun spokenQuestionsNeverGetTheSlowestSetting() {
        assertEquals(Effort.Level.DEEP, Effort.choose("explain the architecture of this program step by step"))
        assertEquals(Effort.Level.BALANCED, Effort.choose("compare cats and dogs", voice = true))
        assertEquals(Effort.Level.FAST, Effort.choose("compare cats and dogs", Persona.Mode.BOSS, voice = true))
        assertEquals(Effort.Level.DEEP, Effort.choose((1..70).joinToString(" ") { "word" }, voice = true))
    }

    @Test fun thinkingLevelForVoiceIsLow() {
        assertEquals("low", Effort.Level.BALANCED.thinkingFor(voice = true))
        assertEquals("medium", Effort.Level.BALANCED.thinkingFor(voice = false))
        assertEquals("high", Effort.Level.DEEP.thinkingFor(voice = true))
        assertEquals("low", Effort.Level.FAST.thinkingFor(voice = false))
    }

    @Test fun answerBudgetGrowsWithThinking() {
        assertTrue(Effort.Level.DEEP.maxTokens > Effort.Level.BALANCED.maxTokens)
        assertTrue(Effort.Level.BALANCED.maxTokens > Effort.Level.FAST.maxTokens - 1)
        assertTrue(Effort.Level.FAST.waitSec < Effort.Level.DEEP.waitSec)
    }
}

class ModelFallbackTest {
    @Test fun chainStartsWithTheChosenModelAndHasNoDuplicates() {
        assertEquals(listOf("gemini-3.8-flash", "gemini-flash-latest", "gemini-flash-lite-latest", "gemini-3.6-flash", "gemini-2.5-flash"), Models.chain("gemini-3.8-flash"))
        assertEquals(listOf("gemini-2.5-flash", "gemini-flash-latest", "gemini-flash-lite-latest", "gemini-3.8-flash", "gemini-3.6-flash"), Models.chain(" gemini-2.5-flash "))
        assertEquals(6, Models.chain("my-custom-model").size)
    }

    @Test fun gemini25UsesATokenBudgetAndGemini3UsesALevel() {
        assertEquals("thinkingBudget" to 0, Thinking.config("gemini-2.5-flash", Effort.Level.FAST, voice = false))
        assertEquals("thinkingBudget" to 1024, Thinking.config("gemini-2.5-flash", Effort.Level.BALANCED, voice = false))
        assertEquals("thinkingBudget" to 0, Thinking.config("gemini-2.5-flash", Effort.Level.BALANCED, voice = true))
        assertEquals("thinkingBudget" to 8192, Thinking.config("gemini-2.5-flash", Effort.Level.DEEP, voice = true))
        assertEquals("thinkingBudget" to 128, Thinking.config("gemini-2.5-pro", Effort.Level.FAST, voice = false))
        assertEquals("thinkingLevel" to "medium", Thinking.config("gemini-3.8-flash", Effort.Level.BALANCED, voice = false))
        assertEquals("thinkingLevel" to "low", Thinking.config("gemini-3.8-flash", Effort.Level.BALANCED, voice = true))
        assertEquals("thinkingLevel" to "low", Thinking.config("gemini-3.8-flash", Effort.Level.DEEP, voice = false, lowOnly = true))
    }

    @Test fun oldDefaultMovesOnceAndChoicesAreKept() {
        val d = "gemini-2.5-flash"
        assertEquals(d, com.dipesh.ai.data.ModelMigration.pick(null, false, d))
        assertEquals(d, com.dipesh.ai.data.ModelMigration.pick("gemini-3.8-flash", false, d))
        assertEquals("gemini-3.8-flash", com.dipesh.ai.data.ModelMigration.pick("gemini-3.8-flash", true, d))
        assertEquals("gemini-2.5-flash-lite", com.dipesh.ai.data.ModelMigration.pick("gemini-2.5-flash-lite", false, d))
    }

    @Test fun verdictExplainsAnOverloadedModelWhenABackupWorks() {
        fun st(code: String, ok: Boolean, detail: String = "", name: String = code) = Diagnostics.Step(name, ok, 100, detail, code)
        val v = Diagnostics.verdict(listOf(
            st("dns", true), st("key", true),
            st("answer", false, "HTTP 503: busy", "Gemini answer (gemini-3.8-flash)"),
            st("alt", true, "ok", "Backup model (gemini-2.5-flash)")
        ))
        assertTrue(v, v.contains("overloaded") && v.contains("gemini-2.5-flash"))
    }
}

class ModelCatalogTest {
    @Test fun parseKeepsOnlyTextModelsThatCanAnswer() {
        val json = """{"models":[
            {"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent","countTokens"]},
            {"name":"models/gemini-3.8-flash-preview-tts","supportedGenerationMethods":["generateContent"]},
            {"name":"models/embedding-001","supportedGenerationMethods":["embedContent"]},
            {"name":"models/gemini-2.5-flash-image","supportedGenerationMethods":["generateContent"]},
            {"name":"models/gemini-pro-x","supportedGenerationMethods":["embedContent"]},
            {"name":"models/gemini-live-2.5-flash","supportedGenerationMethods":["generateContent"]},
            {"name":"models/gemini-3.6-flash"}
        ]}"""
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.6-flash"), com.dipesh.ai.net.ModelCatalog.parse(json))
        assertTrue(com.dipesh.ai.net.ModelCatalog.parse("not json").isEmpty())
        assertTrue(com.dipesh.ai.net.ModelCatalog.parse("{}").isEmpty())
    }

    @Test fun rankPutsFastNewModelsFirst() {
        val ranked = com.dipesh.ai.net.ModelCatalog.rank(listOf("gemini-2.5-pro", "gemini-3.8-flash", "gemini-2.5-flash-lite", "gemini-3.6-flash", "gemini-3.8-flash-lite", "gemini-2.5-flash", "gemini-3.8-flash"))
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-2.5-flash", "gemini-3.8-flash-lite", "gemini-2.5-flash-lite", "gemini-2.5-pro"), ranked)
    }

    @Test fun retiredModelVerdictAndAlternative() {
        fun st(code: String, ok: Boolean, detail: String = "", name: String = code) = Diagnostics.Step(name, ok, 100, detail, code)
        val steps = listOf(
            st("dns", true), st("key", true),
            st("answer", false, "HTTP 404: no longer available to new users", "Gemini answer (gemini-2.5-flash-lite)"),
            st("alt", false, "HTTP 404", "Backup model (gemini-2.5-flash)"),
            st("alt", true, "ok", "Backup model (gemini-3.8-flash)")
        )
        assertEquals("gemini-3.8-flash", Diagnostics.workingAlternative(steps))
        assertTrue(Diagnostics.verdict(steps).contains("no longer offers"))
        assertEquals(null, Diagnostics.workingAlternative(steps.take(3)))
    }
}
