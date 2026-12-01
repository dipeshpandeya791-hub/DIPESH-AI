package com.dipesh.ai.net

import okhttp3.Request
import org.json.JSONObject

/**
 * Asks Google which Gemini models this API key can actually use. Google retires models for new keys ("no longer available
 * to new users"), so a hard-coded list goes stale. [parse] and [rank] are pure and unit-tested; [fetch] uses the network.
 */
object ModelCatalog {
    private val skip = Regex("tts|image|live|audio|embed|aqa|imagen|veo|robotics|computer|gemma|learnlm|vision|deep-research|customtools|search|-exp|exp-")
    private val versionRegex = Regex("gemini-(\\d+(?:\\.\\d+)?)")

    /** Names of text models that can generate answers, from the ListModels response. */
    fun parse(json: String): List<String> {
        val arr = try { JSONObject(json).optJSONArray("models") } catch (_: Exception) { null } ?: return emptyList()
        val out = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").removePrefix("models/")
            if (!name.startsWith("gemini-") || skip.containsMatchIn(name)) continue
            val methods = o.optJSONArray("supportedGenerationMethods")
            if (methods != null) {
                var ok = false
                for (j in 0 until methods.length()) if (methods.optString(j) == "generateContent") ok = true
                if (!ok) continue
            }
            out.add(name)
        }
        return out.toList()
    }

    private fun group(n: String) = when {
        n.contains("flash") && !n.contains("lite") -> 0
        n.contains("flash") -> 1
        n.contains("pro") -> 2
        else -> 3
    }

    private fun version(n: String) = versionRegex.find(n)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0

    /** Fast models first, newest first. */
    fun rank(names: List<String>): List<String> =
        names.distinct().sortedWith(compareBy<String>({ group(it) }, { -version(it) }, { it }))

    /** Blocking; call from a background thread. Returns an empty list when the request fails. */
    fun fetch(key: String): List<String> = try {
        val req = Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=100").header("x-goog-api-key", key).get().build()
        ApiClient.okHttp.newCall(req).execute().use { r -> if (r.isSuccessful) rank(parse(r.body?.string().orEmpty())) else emptyList() }
    } catch (_: Exception) {
        emptyList()
    }
}
