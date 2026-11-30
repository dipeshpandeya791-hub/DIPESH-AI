package com.dipesh.ai.studio

import android.content.Context
import com.dipesh.ai.Persona.Mood
import org.json.JSONArray

/** One mood note: the day number, the feeling, and how much it counts (a check-in counts more than a detected mention). */
data class MoodEntry(val day: Long, val mood: Mood, val weight: Int)

/**
 * A private mood journal that stays on the phone: daily check-ins from the Home screen plus feelings the assistant
 * notices when you talk to it. Pure functions here so they can be unit-tested; [MoodStore] keeps them on disk.
 */
object Moods {
    const val MAX_ENTRIES = 400
    const val CHECK_IN = 3

    /** A feeling noticed in conversation. Neutral is never recorded. */
    fun add(list: List<MoodEntry>, day: Long, mood: Mood): List<MoodEntry> =
        if (mood == Mood.NEUTRAL) list else (list + MoodEntry(day, mood, 1)).takeLast(MAX_ENTRIES)

    /** An explicit check-in replaces the earlier check-in of the same day. */
    fun checkIn(list: List<MoodEntry>, day: Long, mood: Mood): List<MoodEntry> =
        (list.filterNot { it.day == day && it.weight >= CHECK_IN } + MoodEntry(day, mood, CHECK_IN)).takeLast(MAX_ENTRIES)

    /** The feeling that best describes one day: highest total weight, ties go to the one mentioned last. */
    fun dominant(list: List<MoodEntry>, day: Long): Mood? {
        val score = HashMap<Mood, Int>()
        val lastAt = HashMap<Mood, Int>()
        list.forEachIndexed { i, e ->
            if (e.day == day) {
                score[e.mood] = (score[e.mood] ?: 0) + e.weight
                lastAt[e.mood] = i
            }
        }
        return score.keys.maxWithOrNull(compareBy<Mood>({ score[it] ?: 0 }, { lastAt[it] ?: 0 }))
    }

    /** Seven days, oldest first, ending today; null for days with no mood note. */
    fun week(list: List<MoodEntry>, today: Long): List<Mood?> = (6 downTo 0).map { dominant(list, today - it) }

    fun label(m: Mood): String = when (m) {
        Mood.NEUTRAL -> "okay"
        Mood.SAD -> "sad"
        Mood.STRESSED -> "stressed"
        Mood.TIRED -> "tired"
        Mood.ANGRY -> "frustrated"
        Mood.HAPPY -> "happy"
    }

    fun icon(m: Mood): String = when (m) {
        Mood.NEUTRAL -> "🙂"
        Mood.SAD -> "😔"
        Mood.STRESSED -> "😟"
        Mood.TIRED -> "😴"
        Mood.ANGRY -> "😠"
        Mood.HAPPY -> "😊"
    }

    /** A short, kind reply to an explicit check-in. No AI needed, so it is instant. */
    fun checkInReply(m: Mood): String = when (m) {
        Mood.HAPPY -> "Wonderful! I'm glad you're feeling happy today."
        Mood.NEUTRAL -> "Thanks for checking in. A calm day is a good day."
        Mood.SAD -> "I'm sorry you're feeling low. I'm here, and we can talk about it whenever you like."
        Mood.STRESSED -> "That sounds like a lot. Let's take it one small step at a time. Want a 5 minute focus timer?"
        Mood.TIRED -> "You sound worn out. Rest if you can, and tell me if you want me to handle anything."
        Mood.ANGRY -> "That sounds frustrating. Take a slow breath. I'm here if you want to vent or fix something."
    }

    /** The answer to "how was my mood this week?". */
    fun summary(list: List<MoodEntry>, today: Long): String {
        val days = week(list, today).filterNotNull()
        if (days.isEmpty()) return "I don't have any mood notes for this week yet. Tell me how you feel, or tap a mood on the home screen."
        val counts = days.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
        val parts = counts.map { "${label(it.key)} on ${it.value} ${if (it.value == 1) "day" else "days"}" }
        val joined = when (parts.size) {
            1 -> parts[0]
            2 -> parts.joinToString(" and ")
            else -> parts.dropLast(1).joinToString(", ") + " and " + parts.last()
        }
        val heavy = days.count { it == Mood.SAD || it == Mood.STRESSED || it == Mood.TIRED || it == Mood.ANGRY }
        val happy = days.count { it == Mood.HAPPY }
        val close = when {
            heavy >= 4 -> "It has been a heavy week. Be gentle with yourself. I'm here if you want to talk, or I can start a 5 minute calm timer."
            happy >= 3 -> "Looks like a good week. Keep it going!"
            else -> "Thanks for sharing. I'm always here to listen."
        }
        return "This week you felt $joined. $close"
    }

    private val ask = Regex(
        "(my )?mood (this week|history|log|lately|so far|summary|report|trend|journal)|" +
            "how (was|has been|have i been|did i feel|am i doing).{0,24}(week|lately|recently|mood)|mood check|" +
            "मेरो मुड|मेरा मूड|(this week|हप्ता).{0,14}(mood|मुड)"
    )

    /** True for "how was my mood this week", "mood history" and similar. */
    fun isSummaryRequest(text: String): Boolean = ask.containsMatchIn(text.lowercase())

    fun toJson(list: List<MoodEntry>): String {
        val a = JSONArray()
        list.forEach { a.put(JSONArray().put(it.day).put(it.mood.name).put(it.weight)) }
        return a.toString()
    }

    fun fromJson(s: String): List<MoodEntry> = try {
        val a = JSONArray(s)
        (0 until a.length()).mapNotNull { i ->
            val r = a.optJSONArray(i) ?: return@mapNotNull null
            val m = runCatching { Mood.valueOf(r.getString(1)) }.getOrNull() ?: return@mapNotNull null
            MoodEntry(r.getLong(0), m, r.optInt(2, 1))
        }
    } catch (_: Exception) {
        emptyList()
    }
}

class MoodStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("moods", Context.MODE_PRIVATE)
    fun load(): List<MoodEntry> = prefs.getString("json", null)?.let { Moods.fromJson(it) } ?: emptyList()
    fun save(list: List<MoodEntry>) { prefs.edit().putString("json", Moods.toJson(list)).apply() }
}
