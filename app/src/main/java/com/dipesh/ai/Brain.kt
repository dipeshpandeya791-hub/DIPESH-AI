package com.dipesh.ai

import com.dipesh.ai.net.ApiClient
import com.dipesh.ai.net.ApiError
import com.dipesh.ai.net.ModelCatalog
import com.dipesh.ai.net.NetErrors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The AI brain: Gemini (streamed, default) or Claude, both with tool use so the assistant can act
 * on the phone. [onText] receives the full reply so far, which makes streaming UIs trivial.
 */
class Brain(private val store: Store, private val tools: Tools) {
    /** Active persona mode; set by the view model when the user says "Boss mode" etc. */
    @Volatile var mode: Persona.Mode = Persona.Mode.NORMAL
    /** How the user seemed to feel in their latest message; shapes the tone of the next reply. */
    @Volatile var mood: Persona.Mood = Persona.Mood.NEUTRAL
    /** True while the user is talking to the assistant (not typing): replies are kept short and spoken-friendly, and thinking stays light. */
    @Volatile var voice: Boolean = false
    /** Models that rejected the thinking setting; it is not sent to them again. */
    private val noThinking = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Models that accept "low" and "high" but not "medium"; they get "low" straight away. */
    private val noMedium = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Models that answered "overloaded" recently, with the time until which they go to the back of the line. */
    private val busyUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Models Google answered "not found / no longer available" for, left out for a day. */
    private val gone = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Models this key can use, as listed by Google (fetched only after a failure). */
    @Volatile private var catalog: List<String> = emptyList()
    @Volatile private var catalogAt = 0L

    data class Result(val text: String, val isError: Boolean = false)

    suspend fun reply(history: List<ChatMsg>, image: String?, onText: (String) -> Unit): Result =
        withContext(Dispatchers.IO) {
            val openai = store.provider == "openai"
            val gemini = store.provider == Store.GEMINI
            val key = if (gemini) store.geminiKey else store.apiKey
            if (!openai && key.isBlank()) {
                val which = if (gemini) "Gemini" else "Anthropic"
                // Rule-based fallback: a few things work with no AI key at all.
                val offline = when (val intent = RuleBased.parse(history.lastOrNull { it.role == "user" }?.text.orEmpty())) {
                    RuleBased.Intent.Time -> RuleBased.timeText()
                    RuleBased.Intent.Date -> RuleBased.dateText()
                    RuleBased.Intent.Greeting -> "Hello! I'm DIPESH AI. Add an API key in Settings to unlock my full brain."
                    is RuleBased.Intent.OpenApp -> tools.run("open_app", JSONObject().put("name", intent.name))
                    is RuleBased.Intent.Flashlight -> tools.run("flashlight", JSONObject().put("on", intent.on))
                    RuleBased.Intent.ShowFeatures, RuleBased.Intent.HideFeatures -> null
                    null -> null
                }
                if (offline != null) { onText(offline); return@withContext Result(offline) }
                return@withContext Result(
                    "My AI brain is offline. Open Settings, then AI & API, and paste your $which API key. " +
                        "Until then I can still tell the time, open apps and control the flashlight.",
                    true
                )
            }
            try {
                if (openai) replyOpenAi(history, image, onText)
                else if (gemini) replyGemini(history, image, onText) else replyClaude(history, image, onText)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiError) {
                Result(apiError(e.code, e.body, if (openai) "The AI server" else if (gemini) "Gemini" else "Claude"), true)
            } catch (e: IOException) {
                Result(NetErrors.explain(e, if (openai) "the AI server" else if (gemini) "Gemini" else "Claude"), true)
            } catch (e: Exception) {
                Result("Something went wrong (${e.javaClass.simpleName}). Please try again.", true)
            }
        }

    // ---------------- Google Gemini (streaming) ----------------
    private suspend fun replyGemini(history: List<ChatMsg>, image: String?, onText: (String) -> Unit): Result {
        val contents = JSONArray()
        ChatHistory.prepare(history).forEach {
            contents.put(
                JSONObject()
                    .put("role", if (it.role == "user") "user" else "model")
                    .put("parts", JSONArray().put(JSONObject().put("text", it.text)))
            )
        }
        if (image != null && contents.length() > 0) {
            contents.getJSONObject(contents.length() - 1).getJSONArray("parts").put(
                JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", image))
            )
        }
        var model = store.geminiModel
        val system = systemPrompt()

        var withTools = true
        // Light thinking for quick questions, deep thinking for hard ones (see Effort / Thinking). A model that rejects the
        // setting gets it dropped, and a model that is overloaded is skipped (see open).
        val preferred = model
        val effort = Effort.choose(history.lastOrNull { it.role == "user" }?.text.orEmpty(), mode, voice, image != null)
        fun build(m: String, dropThinking: Boolean, lowOnly: Boolean): String = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
            .apply {
                if (withTools) put("tools", JSONArray().put(JSONObject().put("functionDeclarations", tools.geminiDeclarations(recentUserText(history)))))
            }
            .put("generationConfig", JSONObject().put("maxOutputTokens", effort.maxTokens).apply {
                if (!dropThinking && m !in noThinking) {
                    val (field, value) = Thinking.config(m, effort, voice, lowOnly || m in noMedium)
                    put("thinkingConfig", JSONObject().put(field, value))
                }
            })
            .toString()

        /**
         * Opens the answer stream. Models are tried in order (an overloaded one goes to the back for a while), and each model
         * gets its own settings: a rejected thinking setting is dropped, then the tool list. An overloaded model (503 or 429)
         * is not retried, because waiting rarely helps and every try can take seconds: the next model answers instead.
         */
        suspend fun open(waitSec: Int): Pair<ResponseBody, String> {
            val now = System.currentTimeMillis()
            val chain = ArrayList(Models.chain(preferred).filter { (gone[it] ?: 0L) <= now }.sortedBy { (busyUntil[it] ?: 0L) > now }) // stable: busy ones last
            var discovered = false
            // Asks Google which models this key can use and adds them, once per call (and at most every 10 minutes).
            fun discover() {
                if (discovered) return
                discovered = true
                if (catalog.isEmpty() || System.currentTimeMillis() - catalogAt > 10 * 60_000L) {
                    val found = ModelCatalog.fetch(store.geminiKey)
                    if (found.isNotEmpty()) { catalog = found; catalogAt = System.currentTimeMillis() }
                }
                for (c in catalog.take(4)) if (c !in chain && (gone[c] ?: 0L) <= System.currentTimeMillis()) chain.add(c)
            }
            if (catalog.isNotEmpty()) { discovered = false; discover() }
            var lastCode = 0
            var lastBody = ""
            var netRetried = false
            var i = 0
            while (true) {
                if (i >= chain.size) { discover(); if (i >= chain.size) break }
                val m = chain[i++]
                var dropThinking = false
                var lowOnly = false
                var retried = false
                var guard = 0
                while (guard++ < 6) {
                    val r = try {
                        ApiClient.gemini.stream(m, "sse", store.geminiKey, ApiClient.jsonBody(build(m, dropThinking, lowOnly)), waitSec)
                    } catch (e: IOException) {
                        if (netRetried) throw e
                        netRetried = true
                        ApiClient.resetConnections()
                        delay(250)
                        continue
                    }
                    if (r.isSuccessful) {
                        val b = r.body()
                        if (b != null) {
                            busyUntil.remove(m)
                            if (dropThinking && withTools) noThinking.add(m) // only the thinking setting was in the way
                            // The model the person chose was retired: keep the one that works so every later message starts there.
                            if (m != preferred && (gone[preferred] ?: 0L) > System.currentTimeMillis()) store.geminiModel = m
                            return b to m
                        }
                    }
                    lastCode = r.code()
                    lastBody = r.errorBody()?.string().orEmpty()
                    when (lastCode) {
                        400 -> when {
                            !lowOnly && !dropThinking && Thinking.config(m, effort, voice).second.let { it == "medium" || it == "high" } -> { lowOnly = true; noMedium.add(m) }
                            !dropThinking -> dropThinking = true
                            withTools -> withTools = false
                            else -> break // this model cannot take the request: try the next one
                        }
                        401, 403 -> throw ApiError(lastCode, lastBody) // the key is the problem; other models will not help
                        404 -> { gone[m] = System.currentTimeMillis() + Models.GONE_MS; discover(); break }
                        429, 503 -> { busyUntil[m] = System.currentTimeMillis() + Models.BUSY_MS; break }
                        500, 502, 504 -> {
                            if (retried) { busyUntil[m] = System.currentTimeMillis() + 60_000; break }
                            retried = true
                            delay(400)
                        }
                        else -> break
                    }
                }
            }
            throw ApiError(lastCode, lastBody)
        }

        repeat(12) { turn ->
            // Later turns follow a tool call and carry more text, so they get a little longer before giving up.
            val waitSec = if (turn == 0) effort.waitSec else maxOf(effort.waitSec, 40)
            var modelParts = JSONArray()
            var calls = ArrayList<JSONObject>()
            var shown = StringBuilder()
            var retried = false
            while (true) {
                val (stream, used) = open(waitSec)
                model = used
                onText("")

                modelParts = JSONArray()
                calls = ArrayList()
                shown = StringBuilder()
                try {
                    stream.use { responseBody ->
                        val source = responseBody.source()
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val line = source.readUtf8Line() ?: break
                            if (!line.startsWith("data:")) continue
                            val data = line.substring(5).trim()
                            if (data.isEmpty() || data == "[DONE]") continue
                            val parts = JSONObject(data).optJSONArray("candidates")?.optJSONObject(0)
                                ?.optJSONObject("content")?.optJSONArray("parts") ?: continue
                            for (i in 0 until parts.length()) {
                                val p = parts.getJSONObject(i)
                                modelParts.put(p)
                                val fc = p.optJSONObject("functionCall")
                                if (fc != null) {
                                    calls.add(fc)
                                } else if (!p.optBoolean("thought", false)) {
                                    val t = p.optString("text")
                                    if (t.isNotEmpty()) {
                                        shown.append(t)
                                        onText(shown.toString())
                                    }
                                }
                            }
                        }
                    }
                    break
                } catch (e: IOException) {
                    when {
                        // The connection broke after the answer had started: keep what was already said.
                        calls.isEmpty() && shown.isNotBlank() -> break
                        // Nothing had arrived yet: a pooled connection that looked alive was dead. Try once on a fresh one.
                        calls.isEmpty() && !retried -> { retried = true; ApiClient.resetConnections() }
                        else -> throw e
                    }
                }
            }

            if (calls.isEmpty()) {
                val text = shown.toString().trim()
                return if (text.isEmpty()) Result("Gemini returned an empty answer. Try rephrasing.", true) else Result(text)
            }

            // Replay the model turn exactly as received (keeps thought signatures intact), then answer the tool calls.
            contents.put(JSONObject().put("role", "model").put("parts", modelParts))
            val results = JSONArray()
            for (fc in calls) {
                val name = fc.getString("name")
                val out = tools.run(name, fc.optJSONObject("args") ?: JSONObject())
                val fr = JSONObject().put("name", name).put("response", JSONObject().put("result", out))
                val id = fc.optString("id")
                if (id.isNotEmpty()) fr.put("id", id)
                results.put(JSONObject().put("functionResponse", fr))
            }
            contents.put(JSONObject().put("role", "user").put("parts", results))
        }
        return Result("I got stuck in a loop. Please try again.", true)
    }

    // ---------------- Anthropic Claude ----------------
    private suspend fun replyClaude(history: List<ChatMsg>, image: String?, onText: (String) -> Unit): Result {
        val msgs = JSONArray()
        ChatHistory.prepare(history).forEach {
            msgs.put(JSONObject().put("role", it.role).put("content", it.text))
        }
        if (image != null && msgs.length() > 0) {
            val last = msgs.getJSONObject(msgs.length() - 1)
            val text = last.optString("content")
            last.put(
                "content", JSONArray()
                    .put(
                        JSONObject().put("type", "image").put(
                            "source", JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", image)
                        )
                    )
                    .put(JSONObject().put("type", "text").put("text", text))
            )
        }
        val system = systemPrompt()
        repeat(12) {
            val body = JSONObject()
                .put("model", store.model)
                .put("max_tokens", 900)
                .put("system", system)
                .put("tools", tools.schema(recentUserText(history)))
                .put("messages", msgs)
                .toString()
            val resp = ApiClient.claude.messages(store.apiKey, "2023-06-01", ApiClient.jsonBody(body))
            if (!resp.isSuccessful) throw ApiError(resp.code(), resp.errorBody()?.string().orEmpty())
            val json = JSONObject(resp.body()?.string().orEmpty())
            val content = json.getJSONArray("content")
            if (json.optString("stop_reason") != "tool_use") {
                val sb = StringBuilder()
                for (i in 0 until content.length()) {
                    val b = content.getJSONObject(i)
                    if (b.optString("type") == "text") sb.append(b.optString("text"))
                }
                val text = sb.toString().trim()
                onText(text)
                return if (text.isEmpty()) Result("Claude returned an empty answer. Try rephrasing.", true) else Result(text)
            }
            msgs.put(JSONObject().put("role", "assistant").put("content", content))
            val results = JSONArray()
            for (i in 0 until content.length()) {
                val b = content.getJSONObject(i)
                if (b.optString("type") == "tool_use") {
                    val out = tools.run(b.getString("name"), b.optJSONObject("input") ?: JSONObject())
                    results.put(
                        JSONObject().put("type", "tool_result").put("tool_use_id", b.getString("id")).put("content", out)
                    )
                }
            }
            msgs.put(JSONObject().put("role", "user").put("content", results))
        }
        return Result("I got stuck in a loop. Please try again.", true)
    }

    // ---------------- Free OpenAI-compatible servers: Ollama, Groq, OpenRouter, LM Studio... ----------------
    private fun openAiTools(recent: String): JSONArray {
        val src = tools.schema(recent); val out = JSONArray()
        for (i in 0 until src.length()) {
            val t = src.getJSONObject(i); val sch = t.getJSONObject("input_schema")
            val params = JSONObject().put("type", "object").put("properties", sch.getJSONObject("properties"))
            if (sch.getJSONArray("required").length() > 0) params.put("required", sch.getJSONArray("required"))
            out.put(JSONObject().put("type", "function").put("function",
                JSONObject().put("name", t.getString("name")).put("description", t.getString("description")).put("parameters", params)))
        }
        return out
    }

    /** POSTs JSON to {base}/chat/completions over https (internet) or raw sockets (local/LAN server such as Ollama). */
    private fun openAiPost(body: String): Pair<Int, String> {
        val st = store.settings.value
        val base = st.openaiUrl.trim().trimEnd('/')
        val url = "$base/chat/completions"
        val headers = if (st.openaiKey.isNotBlank()) mapOf("Authorization" to "Bearer ${st.openaiKey.trim()}") else emptyMap()
        if (url.startsWith("https://")) return Http.postJson(url, headers, body)
        val u = android.net.Uri.parse(url)
        val r = LanHttp.request("POST", u.host ?: throw IOException("Bad server address"), if (u.port > 0) u.port else 80,
            u.encodedPath ?: "/", headers, body, 120_000)
        return r.code to r.text
    }

    private fun replyOpenAi(history: List<ChatMsg>, image: String?, onText: (String) -> Unit): Result {
        val st = store.settings.value
        if (st.openaiUrl.isBlank()) return Result("Set the server address in Settings > AI & API > Free / local server.", true)
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", systemPrompt()))
        ChatHistory.prepare(history).forEach {
            msgs.put(JSONObject().put("role", if (it.role == "user") "user" else "assistant").put("content", it.text))
        }
        if (image != null && msgs.length() > 1) {
            val last = msgs.getJSONObject(msgs.length() - 1)
            last.put("content", JSONArray()
                .put(JSONObject().put("type", "text").put("text", last.getString("content")))
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$image"))))
        }
        val toolList = openAiTools(recentUserText(history))
        var useTools = true
        repeat(12) {
            val req = JSONObject().put("model", st.openaiModel.ifBlank { "llama3.2" }).put("messages", msgs).put("stream", false)
            if (useTools) req.put("tools", toolList)
            val (code, text) = try { openAiPost(req.toString()) } catch (e: java.net.ConnectException) {
                return Result("I couldn't connect to the AI server at ${st.openaiUrl}. Start it (for Ollama: run 'ollama serve' in Termux or on your PC) and check the address.", true)
            }
            if (code == 400 && useTools && (text.contains("tool", true) || text.contains("function", true))) {
                useTools = false // this model can't use tools: continue as a plain chat instead of failing
                return@repeat
            }
            if (code !in 200..299) throw ApiError(code, text)
            val message = JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            val calls = message.optJSONArray("tool_calls")
            if (calls == null || calls.length() == 0) {
                val answer = message.optString("content", "").trim()
                onText(answer)
                return if (answer.isEmpty()) Result("The AI server returned an empty answer. Try rephrasing.", true) else Result(answer)
            }
            msgs.put(message)
            for (i in 0 until calls.length()) {
                val c = calls.getJSONObject(i); val f = c.getJSONObject("function")
                val args = try { JSONObject(f.optString("arguments").ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
                val out = tools.run(f.getString("name"), args)
                msgs.put(JSONObject().put("role", "tool").put("tool_call_id", c.optString("id")).put("content", out))
            }
        }
        return Result("I got stuck in a loop. Please try again.", true)
    }

    private fun recentUserText(history: List<ChatMsg>): String =
        history.filter { it.role == "user" }.takeLast(3).joinToString(" ") { it.text }

    private fun apiError(code: Int, body: String, who: String): String {
        val msg = try {
            JSONObject(body).getJSONObject("error").getString("message")
        } catch (e: Exception) {
            body.take(120)
        }
        val keyProblem = code == 401 || code == 403 || msg.contains("API key not valid", true)
        return when {
            keyProblem -> "The $who API key was rejected. Please check it in Settings."
            code == 429 -> "$who says I'm asking too fast or the free quota is used up. Try again in a minute."
            code == 503 -> "$who is very busy right now. I tried other models too. Please try again in a moment."
            code == 404 -> "$who doesn't know that model name. Check the model in Settings."
            else -> "$who returned error $code: ${msg.take(160)}"
        }
    }

    private fun systemPrompt(): String {
        val s = store.settings.value
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm", Locale.US).format(Date())
        val facts = store.facts()
        val persona = when (s.personality) {
            "friendly" -> "You are warm, upbeat and encouraging, like a close friend who is great at getting things done."
            "professional" -> "You are formal, precise and courteous, like a top executive assistant."
            "concise" -> "You are extremely brief. Answer in one short sentence whenever possible."
            "custom" -> "Follow the user's custom personality instructions below."
            else -> "You are capable, warm and a little witty, in the style of JARVIS."
        }
        return buildString {
            append("You are DIPESH AI, a personal voice assistant living on the user's Android phone. ")
            append(persona).append(' ')
            append(Persona.core).append(Persona.modeBlock(mode)).append(Persona.moodBlock(mood))
            append("Emotional intelligence: notice feelings behind words, read between the lines, remember what matters to the user, and respond like a caring, perceptive friend. Reason carefully before answering hard questions, and say when you are unsure instead of guessing. ")
            if (s.userName.isNotBlank()) append("The user's name is ${s.userName}. ")
            append("Replies are often spoken aloud, so prefer 1-4 short sentences; use markdown lists or code blocks only when they really help. ")
            if (voice) append("The user is talking to you by voice right now: answer in one to three short, natural spoken sentences, with no markdown, lists or emoji. ")
            else append("The user is typing, so when it clearly helps you may be a little more detailed or structured. ")
            append("Use your tools to act on the phone and fetch live information instead of guessing. ")
            append("Default language if the user's language is unclear: ${Locale.forLanguageTag(s.language).getDisplayName(Locale.ENGLISH)} (${s.language}). ")
            append("Current date and time: $now. ")
            if (s.city.isNotBlank()) append("The user's city: ${s.city}. ")
            if (facts.isNotEmpty()) append("Things you remember about the user: ").append(facts.joinToString("; ")).append(". ")
            if (s.customInstructions.isNotBlank()) append("Extra instructions from the user: ${s.customInstructions} ")
            append("You can see photos the user takes with the camera and screenshots they share. You can search the web with search_web, manage files, send WhatsApp messages and run saved automation routines with run_routine. ")
            append("To operate other apps, call read_screen to see what is displayed, then tap_text, type_text, scroll_screen or press_button, and check again with read_screen. ")
            append("Calls and text messages need the user's approval, which the app asks for automatically. ")
            append("When the user tells you something worth remembering long-term, call remember_fact. ")
            append("You are also an autonomous coding and systems agent, all on free tools: run shell commands in Termux with termux_run (python, node, git), test logic with run_javascript, keep projects in the workspace with read_text_file/write_text_file, and work on GitHub with the github_* tools (pull a repo, edit, commit, open pull requests, check CI with github_build_status and read failures with github_failed_log). Install extra skills from GitHub with install_skill. ")
            append("Work like an engineer: plan briefly, act, check the result, and when a tool returns an error, diagnose the cause from the message, fix it and retry with a different approach (at most 3 attempts, never repeat an identical failing call); call self_check when something keeps failing. Say plainly what you could not do and why, with the exact fix for the user. ")
            append("Control smart devices on the home network (TVs, plugs, lights, cameras, computers) with device_list/device_add/device_control and wake_on_lan; build Excel files with create_spreadsheet; type messages or data into the app on screen with type_lines. ")
            append("Everything you use must be free: never suggest paid services. ")
            Skills.promptBlock(store).takeIf { it.isNotBlank() }?.let { append(it) }
        }
    }
}
