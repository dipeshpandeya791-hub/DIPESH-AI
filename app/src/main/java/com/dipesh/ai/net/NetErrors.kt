package com.dipesh.ai.net

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Turns a network exception into a plain sentence that says what is wrong and what to try, instead of one
 * vague "couldn't reach my brain" for everything. Pure, so it can be unit-tested.
 */
object NetErrors {
    enum class Kind { NO_HOST, TIMEOUT, CANNOT_CONNECT, SECURE, DROPPED, OTHER }

    private val dropWords = listOf("reset", "unexpected end of stream", "broken pipe", "abort", "closed", "eof", "stream was reset", "connection shutdown")

    private fun chain(e: Throwable): List<Throwable> = generateSequence(e) { it.cause?.takeIf { c -> c !== it } }.take(6).toList()

    /** The most telling cause in the exception chain. */
    fun kind(e: Throwable): Kind {
        val all = chain(e)
        fun has(test: (Throwable) -> Boolean) = all.any(test)
        return when {
            has { it is UnknownHostException } -> Kind.NO_HOST
            has { it is SocketTimeoutException || (it is java.io.InterruptedIOException && it.message.orEmpty().contains("time", true)) } -> Kind.TIMEOUT
            has { it is ConnectException || it is NoRouteToHostException || it is java.net.PortUnreachableException } -> Kind.CANNOT_CONNECT
            has { it is SSLException || it is java.security.cert.CertificateException } -> Kind.SECURE
            has { t -> t.javaClass.simpleName == "StreamResetException" || t is java.io.EOFException || dropWords.any { t.message.orEmpty().contains(it, true) } } -> Kind.DROPPED
            else -> Kind.OTHER
        }
    }

    /** "SocketTimeoutException: timeout": the innermost cause, for the technical detail in brackets. */
    fun technical(e: Throwable): String {
        val root = chain(e).last()
        val msg = root.message.orEmpty().replace(Regex("\\s+"), " ").take(80)
        return if (msg.isEmpty()) root.javaClass.simpleName else "${root.javaClass.simpleName}: $msg"
    }

    /** One short, actionable explanation, with the technical reason in brackets so it can be reported exactly. */
    fun explain(e: Throwable, who: String = "Gemini"): String {
        val what = when (kind(e)) {
            Kind.NO_HOST -> "I can't find $who's server. Check that Wi-Fi or mobile data is on, and set Private DNS to Automatic or Off."
            Kind.TIMEOUT -> "$who didn't answer in time. The connection is weak or slow, or something is blocking it. Try again, or switch between Wi-Fi and mobile data."
            Kind.CANNOT_CONNECT -> "I couldn't open a connection to $who. Try another network (Wi-Fi or mobile data) and turn off any VPN or ad blocker."
            Kind.SECURE -> "The secure connection to $who failed. Set the phone's date and time to automatic, and turn off any VPN, proxy or ad blocker."
            Kind.DROPPED -> "The connection dropped while $who was answering. I already retried once. Please try again."
            Kind.OTHER -> "I couldn't reach $who."
        }
        return "$what (${technical(e)}) Settings, AI & API, Test connection shows exactly where it fails."
    }
}
