package com.dipesh.ai

/** Cleans text for speaking: no markdown marks, links, emoji or code. Pure, so it can be unit-tested. */
object SpeechText {
    private val fence = Regex("```[\\s\\S]*?```")
    private val link = Regex("\\[([^\\]]+)]\\(https?://[^)]*\\)")
    private val url = Regex("https?://\\S+")
    private val marks = Regex("[*#`_>•~|]")
    private val bullets = Regex("(?m)^[ \\t]*(?:[-•]|\\d+[.)])[ \\t]+")
    private val newlines = Regex("([.!?।॥…:;,])?[ \\t]*\\n\\s*")
    private val spaces = Regex("\\s+")

    fun clean(s: String): String {
        var t = s.replace(fence, " code block. ")
        t = t.replace(link, "$1").replace(url, "link")
        t = t.replace(bullets, "")
        t = t.replace(marks, "")
        t = dropEmoji(t)
        t = t.replace(newlines) { m -> m.groupValues[1].ifEmpty { "." } + " " }
        return t.replace(spaces, " ").trim()
    }

    private fun dropEmoji(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            i += Character.charCount(cp)
            val emoji = cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp == 0xFE0F || cp in 0x2B00..0x2BFF
            if (!emoji) sb.appendCodePoint(cp)
        }
        return sb.toString()
    }
}

/**
 * Turns a reply that is still being written into speakable chunks, so speech can start after the first
 * sentence instead of after the whole answer. Feed it the full text so far; it remembers what it has already
 * handed out. Code blocks are never spoken, and the unfinished end of the text is held back until it forms a
 * sentence. Short sentences are merged so the voice is not asked for a new clip every few words.
 */
class SpeechChunker(private val firstMin: Int = 20, private val nextMin: Int = 80, private val maxLen: Int = 260) {
    private var done = 0
    private var emitted = false
    private val pending = StringBuilder()

    /** New chunks that are ready to be spoken now, given the whole text so far. */
    fun feed(full: String): List<String> = advance(view(full, false), false)

    /** Everything that is left once the text is complete. Resets the chunker. */
    fun finish(full: String): List<String> = advance(view(full, true), true).also { reset() }

    fun reset() {
        done = 0
        emitted = false
        pending.setLength(0)
    }

    private fun view(full: String, final: Boolean): String {
        var t = closedFence.replace(full) { "\ncode block.\n" }
        val open = t.indexOf("```")
        if (open >= 0) {
            t = t.substring(0, open)
        } else if (!final) {
            var n = 0
            while (n < t.length && t[t.length - 1 - n] == '`') n++
            if (n in 1..2) t = t.dropLast(n)
        }
        return t
    }

    private fun advance(view: String, final: Boolean): List<String> {
        val out = ArrayList<String>()
        if (done > view.length) done = view.length
        var start = done
        var i = done
        while (i < view.length) {
            val c = view[i]
            var end = -1
            if (c == '\n') {
                end = i + 1
            } else if (c in ENDERS) {
                var j = i + 1
                while (j < view.length && (view[j] in ENDERS || view[j] in CLOSERS)) j++
                val atEnd = j >= view.length
                if (atEnd && !final) break // cannot tell yet whether this is a full stop or the start of a number
                if (atEnd || view[j].isWhitespace()) {
                    if (!(c == '.' && j == i + 1 && notBoundary(view, start, i))) end = j
                }
                if (end == -1) { i = j; continue }
            }
            if (end != -1) {
                take(view.substring(start, end), out)
                start = end
                done = end
                i = end
            } else {
                i++
            }
        }
        if (final) {
            if (done < view.length) take(view.substring(done), out)
            done = view.length
            if (pending.isNotEmpty()) flush(out)
        }
        return out
    }

    private fun take(raw: String, out: MutableList<String>) {
        val s = SpeechText.clean(raw)
        if (s.none { it.isLetterOrDigit() }) return
        if (pending.isNotEmpty()) pending.append(' ')
        pending.append(s)
        if (pending.length >= (if (emitted) nextMin else firstMin) || pending.length >= maxLen) flush(out)
    }

    private fun flush(out: MutableList<String>) {
        out.add(pending.toString())
        pending.setLength(0)
        emitted = true
    }

    /** True when the full stop at [dot] belongs to an abbreviation, an initial or a list number. */
    private fun notBoundary(v: String, sentenceStart: Int, dot: Int): Boolean {
        var k = dot - 1
        while (k >= 0 && (v[k].isLetterOrDigit() || v[k] == '.')) k--
        val token = v.substring(k + 1, dot).lowercase()
        if (token.isEmpty()) return false
        if (token in ABBREVIATIONS) return true
        if (token.length == 1 && token[0].isLetter()) return true
        if (token.contains('.') && token.split('.').all { it.length == 1 }) return true
        if (token.all { it.isDigit() } && v.substring(sentenceStart, dot).trim() == token) return true
        return false
    }

    private companion object {
        const val ENDERS = ".!?।॥…"
        const val CLOSERS = "\"')]}”’»"
        val closedFence = Regex("```[\\s\\S]*?```")
        val ABBREVIATIONS = setOf("mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "no", "approx", "inc", "ltd")
    }
}
