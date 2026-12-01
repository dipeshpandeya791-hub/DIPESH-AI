package com.dipesh.ai.net

import com.dipesh.ai.Models

import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * "Test connection": checks each step between the phone and Gemini one by one and says which one fails.
 * [run] talks to the network (call it on a background thread); [format] and [verdict] are pure and unit-tested.
 */
object Diagnostics {
    data class Step(val name: String, val ok: Boolean, val ms: Long, val detail: String, val code: String = "")

    private const val HOST = "generativelanguage.googleapis.com"

    private val ask = Regex(
        "^(?:(?:hey|hi|ok|okay|please|dipesh|ai) )*(?:can you |could you )?(?:check|test|diagnose|fix)(?: my| the| your)?(?: internet| connection| network| wifi| wi fi| net)+(?: please| now)?$|" +
            "^(?:(?:hey|hi|ok|okay|dipesh|ai) )*(?:why )?(?:can t|cannot|couldn t|can not) you (?:connect|reach)(?: to)?(?: the)?(?: internet| gemini| google| brain| your brain| my brain)?$|" +
            "^(?:(?:hey|hi|ok|okay|dipesh|ai) )*(?:are you|r u) (?:online|connected)(?: to the internet)?$|" +
            "^(?:connection|internet|network) test$|^(?:इन्टरनेट|कनेक्शन|नेट) (?:जाँच|चेक)(?: गर)?$"
    )

    /** True for "check my connection", "test internet", "why can't you connect" and similar. */
    fun isRequest(text: String): Boolean {
        val t = text.lowercase().replace(Regex("[^\\p{L}\\p{N}\\u0900-\\u097F ]"), " ").replace(Regex("\\s+"), " ").trim()
        return t.length <= 60 && ask.containsMatchIn(t)
    }

    private inline fun timed(block: () -> Pair<Boolean, String>): Triple<Boolean, Long, String> {
        val t0 = System.nanoTime()
        val (ok, detail) = try { block() } catch (e: Exception) { false to NetErrors.technical(e) }
        return Triple(ok, (System.nanoTime() - t0) / 1_000_000, detail)
    }

    private fun connect(address: InetAddress): Pair<Boolean, String> {
        Socket().use { it.connect(InetSocketAddress(address, 443), 5_000) }
        return true to address.hostAddress.orEmpty()
    }

    /** Runs every check. Never throws. Uses at most a few small requests; the answer test costs one tiny prompt. */
    fun run(key: String, model: String): List<Step> {
        val steps = ArrayList<Step>()
        var addresses: List<InetAddress> = emptyList()

        val dns = timed {
            addresses = InetAddress.getAllByName(HOST).toList()
            val v4 = addresses.count { it is Inet4Address }
            true to "$v4 IPv4, ${addresses.size - v4} IPv6"
        }
        steps += Step("Find Google's server", dns.first, dns.second, dns.third, "dns")

        val v4 = addresses.filterIsInstance<Inet4Address>().firstOrNull()
        val v6 = addresses.firstOrNull { it !is Inet4Address }
        if (v4 != null) timed { connect(v4) }.let { steps += Step("Connect over IPv4", it.first, it.second, it.third, "v4") }
        if (v6 != null) timed { connect(v6) }.let { steps += Step("Connect over IPv6", it.first, it.second, it.third, "v6") }

        if (!dns.first) return steps

        val keyCheck = timed {
            if (key.isBlank()) return@timed false to "no Gemini key is set"
            val req = Request.Builder().url("https://$HOST/v1beta/models?pageSize=1").header("x-goog-api-key", key).get().build()
            ApiClient.okHttp.newCall(req).execute().use { r ->
                val ok = r.isSuccessful
                ok to (if (ok) "key accepted" else "HTTP ${r.code}: ${errorText(r.body?.string().orEmpty())}")
            }
        }
        steps += Step("Secure connection and key", keyCheck.first, keyCheck.second, keyCheck.third, "key")
        if (!keyCheck.first) return steps

        fun answerStep(m: String, code: String, label: String): Step {
            val first = longArrayOf(-1L)
            val total = timed {
                val body = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "Reply with just the word OK.")))))
                    .put("generationConfig", JSONObject().put("maxOutputTokens", 64))
                    .toString()
                val req = Request.Builder().url("https://$HOST/v1beta/models/${m.trim()}:streamGenerateContent?alt=sse")
                    .header("x-goog-api-key", key).post(ApiClient.jsonBody(body)).build()
                val t0 = System.nanoTime()
                ApiClient.okHttp.newBuilder().readTimeout(30, java.util.concurrent.TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@timed false to "HTTP ${r.code}: ${errorText(r.body?.string().orEmpty())}"
                    val source = r.body!!.source()
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (line.startsWith("data:") && first[0] < 0) first[0] = (System.nanoTime() - t0) / 1_000_000
                    }
                    true to if (first[0] >= 0) "first words after ${first[0]} ms" else "no words came back"
                }
            }
            return Step("$label ($m)", total.first && first[0] >= 0, total.second, total.third, code)
        }

        val main = answerStep(model, "answer", "Gemini answer")
        steps += main
        // The chosen model can be overloaded or retired while others work: find one that answers, as chat will.
        if (!main.ok && Regex("HTTP (404|429|500|502|503|504)").containsMatchIn(main.detail)) {
            val listed = ModelCatalog.fetch(key)
            if (listed.isNotEmpty()) steps += Step("Models your key can use", true, 0, listed.take(5).joinToString(", "), "models")
            for (alt in (listed + Models.chain(model)).filter { it != model.trim() }.distinct().take(4)) {
                val s = answerStep(alt, "alt", "Backup model")
                steps += s
                if (s.ok) break
            }
        }
        return steps
    }

    /** The backup model that answered in [steps], if the chosen one did not. */
    fun workingAlternative(steps: List<Step>): String? =
        steps.firstOrNull { it.code == "alt" && it.ok }?.name?.substringAfter("(", "")?.trimEnd(')')?.takeIf { it.isNotBlank() }

    private fun errorText(body: String): String = try {
        JSONObject(body).getJSONObject("error").getString("message").take(100)
    } catch (_: Exception) {
        body.take(100)
    }

    private fun seconds(ms: Long): String = if (ms < 1000) "$ms ms" else String.format(java.util.Locale.US, "%.1f s", ms / 1000.0)

    fun format(steps: List<Step>): String = steps.joinToString("\n") { s ->
        "${if (s.ok) "✓" else "✗"} ${s.name}: ${seconds(s.ms)}${if (s.detail.isNotBlank()) " (${s.detail})" else ""}"
    }

    /** What the results mean, in one or two sentences. */
    fun verdict(steps: List<Step>): String {
        fun step(code: String) = steps.firstOrNull { it.code == code }
        val alt = steps.firstOrNull { it.code == "alt" && it.ok }; val dns = step("dns"); val v4 = step("v4"); val v6 = step("v6"); val key = step("key"); val answer = step("answer")
        return when {
            dns != null && !dns.ok -> "Your phone can't find Google's server. Check Wi-Fi or mobile data, and set Private DNS (Settings, Connection) to Automatic or Off."
            v4 != null && !v4.ok && (v6 == null || !v6.ok) -> "Your phone found Google but cannot connect to it. Another network, or turning off a VPN or ad blocker, usually fixes this."
            key != null && !key.ok && key.detail.startsWith("no Gemini key") -> "Add your Gemini API key in Settings, AI & API (a free key is at aistudio.google.com/apikey)."
            key != null && !key.ok && (key.detail.contains("HTTP 400") || key.detail.contains("HTTP 403") || key.detail.contains("HTTP 401")) -> "Google rejected the API key. Paste the key again, or make a new free one at aistudio.google.com/apikey."
            key != null && !key.ok -> "The secure connection or key check failed: ${key.detail}. Check the phone's date and time (set to automatic) and turn off any VPN or proxy."
            answer != null && !answer.ok && alt != null && alt.ok && Regex("HTTP (429|500|502|503|504)").containsMatchIn(answer.detail) ->
                "Google says your chosen model is overloaded right now (${answer.detail.substringBefore(":")}). That is on Google's side. DIPESH AI now switches to ${alt.name.substringAfter("(").trimEnd(')')} by itself, so chat keeps working. For the steadiest speed, set the Gemini model to that name in Settings."
            answer != null && !answer.ok && alt != null && alt.ok && answer.detail.contains("HTTP 404") ->
                "Google no longer offers the model you set to this key. DIPESH AI switches to ${alt.name.substringAfter("(").trimEnd(')')} by itself, and Settings now uses it."
            answer != null && !answer.ok && answer.detail.contains("HTTP 404") -> "Gemini does not know that model name. Open Settings, AI & API and set the Gemini model to gemini-2.5-flash."
            answer != null && !answer.ok && answer.detail.contains("HTTP 429") -> "The free Gemini limit is used up for now. Wait a minute and try again."
            answer != null && !answer.ok -> "The connection and key work, but the model failed: ${answer.detail}"
            answer != null && answer.ms > 8_000 -> "Everything works, but Gemini is slow on this network (${seconds(answer.ms)}). A stronger Wi-Fi or mobile signal will help."
            v6 != null && !v6.ok -> "Everything works. IPv6 is broken on this network, so DIPESH AI uses IPv4 first and is not affected."
            else -> "Everything works. If a reply still fails, send me the exact message it shows."
        }
    }
}
