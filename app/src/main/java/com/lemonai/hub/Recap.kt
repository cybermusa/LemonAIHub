package com.lemonai.hub

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** A recap of a drama or film: what starts it, what the AIs are asked, and what the PC cuts by. */
object Recap {

    const val MAX_PARTS = 7

    private val link = Regex(
        "https?://(?:[\\w-]+\\.)*(?:youtube\\.com|youtu\\.be|facebook\\.com|fb\\.watch|tiktok\\.com|dailymotion\\.com|vimeo\\.com|drive\\.google\\.com)/[^\\s<>\"']+" +
            "|https?://[^\\s<>\"']+\\.(?:mp4|mkv|mov|webm)(?:\\?[^\\s<>\"']*)?",
        RegexOption.IGNORE_CASE
    )

    // Bangla letters can be written in two ways, so both sides are brought to one.
    private fun nfc(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC)

    private val subject = Regex(nfc("clip|recap|drama|movie|film|voice\\s*-?\\s*over|ক্লিপ|রিক্যাপ|ড্রামা|মুভি|সিনেমা|ভয়েস"), RegexOption.IGNORE_CASE)
    private val making = Regex(nfc("\\b(?:make|cut|edit|create|bana\\w*|banay\\w*|koro|kore)\\b|বানা|বানিয়|কাট|কেটে|এডিট|তৈরি|দাও|করো|clip|ক্লিপ|recap|রিক্যাপ|voice\\s*-?\\s*over|ভয়েস"), RegexOption.IGNORE_CASE)
    private val goOn = Regex(nfc("\\bcontinue\\b|\\bgo on\\b|\\bnext part\\b|\\bremaining\\b|\\bbaki\\b|\\bchaliye\\b|কন্টিনিউ|বাকি|পরের পার্ট|চালিয়ে|চালাও"), RegexOption.IGNORE_CASE)
    private val again = Regex(nfc("\\bagain\\b|\\bredo\\b|\\bremake\\b|\\babar\\b|আবার|নতুন করে|ঠিক করো|বদলা"), RegexOption.IGNORE_CASE)
    private val partNumber = Regex(nfc("(?:\\bpart|পার্ট)\\s*[-#]?\\s*([0-9০-৯]+)|([0-9০-৯]+)\\s*(?:নম্বর|নাম্বার|no\\.?|number)\\s*(?:part|পার্ট)"), RegexOption.IGNORE_CASE)

    fun linkIn(text: String): String? = link.find(text)?.value?.trimEnd('.', ',', ')', ']', '।')

    /** Whether these words ask for a video to be cut from another one. */
    fun wanted(text: String): Boolean {
        val words = nfc(link.replace(text, " "))
        return subject.containsMatchIn(words) && making.containsMatchIn(words)
    }

    /** Whether the parts that are still missing are wanted. */
    fun goesOn(text: String) = text.length <= 80 && goOn.containsMatchIn(nfc(text))

    /** The number of the part that is to be made once more, or null. */
    fun redo(text: String): Int? {
        val words = nfc(text)
        if (!again.containsMatchIn(words)) return null
        val found = partNumber.find(words) ?: return null
        val digits = found.groupValues[1].ifEmpty { found.groupValues[2] }
        return digits.map { Character.digit(it, 10) }.joinToString("").toIntOrNull()
    }

    fun time(seconds: Double): String {
        val s = seconds.toInt()
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    }

    fun look(part: Int, parts: Int, start: Double, end: Double, sound: Boolean, subtitles: String) = buildString {
        append("We make short recap videos from a longer drama. The attached pictures are frames of part $part of $parts, ")
        append("from ${start.toInt()} to ${end.toInt()} seconds of the video. The time on each picture is hours:minutes:seconds of the video. ")
        if (sound) append("The sound file is the same part, and its second 0 is second ${start.toInt()} of the video. ")
        append("Look and listen closely, and list the strongest moments of this part, at most 12, one line each:\n")
        append("start-end in seconds of the video | who, what happens and what is said | how much it grips, 1 to 10\n")
        append("Then two sentences about the story in this part. Write only what is really there.\n")
        append("The last line is BURNED_SUBTITLES: yes, when English subtitles are part of the pictures themselves, and otherwise BURNED_SUBTITLES: no.")
        if (subtitles.isNotBlank()) append("\n\nThe subtitle file of this part:\n").append(subtitles.take(3000))
    }

    /** Whether the video shows English subtitles of its own, going by what was seen in its parts. */
    fun burned(replies: List<String>): Boolean {
        val yes = Regex("BURNED_SUBTITLES\\W*yes", RegexOption.IGNORE_CASE)
        return replies.isNotEmpty() && replies.count { yes.containsMatchIn(it) } * 2 >= replies.size
    }

    /** So many parts a source of this length can fill. */
    fun maxParts(seconds: Double) = (seconds / 360).toInt().coerceIn(1, MAX_PARTS)

    /** A question for the writer. [notes] go along as a file when they are too long for the message. */
    class Ask(val text: String, val notes: String = "")

    /** Claude turns a very long message into a file of its own, and nothing may be cut off. */
    private const val ROOM = 4500

    private fun withNotes(head: String, notes: String) =
        if (notes.length <= ROOM) Ask("$head\nThe moments of the source:\n$notes")
        else Ask("$head\nThe moments of the source are in the attached file. Read all of it before you choose.", notes)

    fun outline(wish: String, seconds: Double, moments: List<String>): Ask = withNotes(buildString {
        append("You are the editor of Hindi recap videos of a drama, for Facebook Reels and YouTube Shorts.\n")
        append("The source is ${seconds.toInt()} seconds long. The user wrote: \"").append(wish.take(500)).append("\"\n")
        append("Decide yourself how many videos (\"parts\") it is worth, from 1 to ${maxParts(seconds)}: only as many as are really gripping. ")
        append("Do not ask. The parts follow the story in order, do not overlap, and each ends at an open question, except the last one. ")
        append("Each part later becomes a video of about 3 minutes.\n")
        append("Answer with one json code block and nothing else, exactly like this, with titles in English and from and to in seconds of the source:\n")
        append("```json\n{\"parts\":[{\"title\":\"...\",\"mood\":\"tense\",\"from\":0,\"to\":480,\"story\":\"what happens in this part\"}]}\n```\n")
        append("\"mood\" is tense, sad, happy, romantic or action.\n")
        append("Each moment below ends with how much it grips, 1 to 10. Build the parts around the highest of the whole video.\n")
    }, moments.joinToString("\n\n") { it.trim() })

    /** The moments of the source that lie in this stretch of it. */
    fun momentsFor(moments: List<String>, from: Double, to: Double): String {
        val line = Regex("^\\W*(\\d+)(?:\\.\\d+)?\\s*(?:s|sec)?\\s*[-–]")
        val inside = moments.flatMap { it.lines() }.filter { l -> line.find(l)?.groupValues?.get(1)?.toDouble()?.let { it >= from - 20 && it <= to + 20 } == true }
        return if (inside.isEmpty()) moments.joinToString("\n") else inside.joinToString("\n")
    }

    fun script(wish: String, parts: JSONArray, number: Int, moments: List<String>, seconds: Double, speed: Double): Ask {
        val part = parts.getJSONObject(number - 1)
        val from = part.optDouble("from", 0.0)
        val to = part.optDouble("to", seconds)
        val last = number == parts.length()
        val limits = limits(seconds, speed)
        // A faster narrator needs more words to fill the same time. A short video has less to tell.
        val words = if (limits != null) Math.round(speed * 370).toInt() / 10 * 10 else (seconds * 0.45 * speed * 2.3).toInt().coerceIn(60, 400)
        return withNotes(buildString {
            append("Write the narration of part $number of ${parts.length()} of the recap: \"${part.optString("title")}\".\n")
            append("Its story: ${part.optString("story").take(600)}\n")
            append("It uses the source from second ${from.toInt()} to second ${to.toInt()}. The user wrote: \"").append(wish.take(500)).append("\"\n")
            append("Rules:\n- About $words Hindi words in all, in lines of one short sentence each.\n")
            if (limits != null) append("- Spoken, it lasts two to three minutes: never fewer than ${limits.first} words and never more than ${limits.last}.\n")
            append("- \"say\" is Hindi in Devanagari, spoken like a gripping storyteller. \"sub\" is the same sentence in short, simple English.\n")
            append("- Only Hindi is heard. Write every word of \"say\" in Devanagari, also names and English words, and never a sentence in another language.\n")
            append("- The first line is the most gripping moment, so that nobody scrolls on. Something new happens every few lines.\n")
            append(if (last) "- It is the last part: end with how it turns out, and leave one thought behind.\n" else "- End at an open question, so that people look for the next part.\n")
            append("- \"from\" and \"to\" are the seconds of the source that are shown while the line is spoken. They fit what the line says.\n")
            append("- Tell only what really happens.\n")
            append("- \"caption\" is a Facebook caption in English, never in Hindi, of one or two short lines that does not give the ending away, and \"tags\" are 5 to 8 English hashtags that people search for.\n")
            append("Answer with one json code block and nothing else, exactly like this:\n")
            append("```json\n{\"parts\":[{\"title\":\"English title\",\"mood\":\"tense\",\"caption\":\"...\",\"tags\":[\"#...\"],\"lines\":[{\"say\":\"...\",\"sub\":\"...\",\"from\":12,\"to\":18}]}]}\n```\n")
        }, momentsFor(moments, from, to))
    }

    /** The fewest and most words of a narration that lasts two to three minutes. None for a video too short for that. */
    fun limits(seconds: Double, speed: Double): IntRange? =
        if (seconds < 240) null else Math.round(speed * 300).toInt()..Math.round(speed * 440).toInt()

    private fun spoken(plan: JSONObject): List<String> {
        val lines = plan.getJSONArray("parts").getJSONObject(0).getJSONArray("lines")
        return (0 until lines.length()).map { lines.optJSONObject(it)?.optString("say").orEmpty() }
    }

    /** The lines whose spoken words are not all written in Hindi letters. The voice would read them as English. */
    fun foreign(plan: JSONObject) = spoken(plan).count { Regex("[A-Za-z]{2}").containsMatchIn(it) }

    private fun words(plan: JSONObject) = spoken(plan).sumOf { line -> line.split(Regex("\\s+")).count { it.isNotEmpty() } }

    /** How far a script is from what was asked. Nothing is wrong at zero. */
    fun badness(plan: JSONObject, limits: IntRange?): Int {
        val words = words(plan)
        return foreign(plan) * 1000 + if (limits == null) 0 else maxOf(0, limits.first - words, words - limits.last)
    }

    /** What the writer is asked to correct, or null. */
    fun complaint(plan: JSONObject, limits: IntRange?): String? {
        val words = words(plan)
        val foreign = foreign(plan)
        return listOfNotNull(
            if (foreign > 0) "\"say\" of $foreign lines has English in it. All of \"say\" is Hindi in Devanagari, also names." else null,
            if (limits != null && words < limits.first) "The narration has only $words words, so the video would be too short. Write at least ${limits.first + 40}, with more lines that tell more of what happens." else null,
            if (limits != null && words > limits.last) "The narration has $words words, so the video would be too long. Write at most ${limits.last - 20}." else null,
        ).joinToString(" ").ifEmpty { null }
    }

    fun repair(problem: String) = "The computer could not use the answer: $problem\nSend the whole json code block again, corrected."

    /** The lines of an SRT file that lie in this stretch of the video, each with its second. */
    fun subtitles(srt: String, start: Double, end: Double): String {
        val time = Regex("(\\d+):(\\d\\d):(\\d\\d)[,.]\\d+\\s*-->")
        var said = ""
        return buildString {
            for (block in srt.replace("\r", "").split("\n\n")) {
                val lines = block.lines()
                val at = lines.indexOfFirst { time.containsMatchIn(it) }
                if (at < 0) continue
                val (h, m, sec) = time.find(lines[at])!!.destructured
                val second = h.toInt() * 3600 + m.toInt() * 60 + sec.toInt()
                val words = lines.drop(at + 1).joinToString(" ").replace(Regex("<[^>]*>"), "").trim()
                // Automatic subtitles say every line twice.
                if (second >= start && second < end && words.isNotEmpty() && words != said) append(second).append(' ').append(words).append('\n')
                if (words.isNotEmpty()) said = words
            }
        }
    }

    /** The first json in an answer that has a list of parts which all pass [good]. Sites wrap code in their own ways, so the braces count. */
    private fun partsIn(answer: String, good: (JSONObject) -> Boolean): JSONObject? {
        val end = answer.lastIndexOf('}')
        var at = answer.indexOf('{')
        while (at in 0 until end) {
            try {
                val o = org.json.JSONTokener(answer.substring(at, end + 1)).nextValue() as? JSONObject
                val parts = o?.optJSONArray("parts")
                if (parts != null && parts.length() > 0 && (0 until parts.length()).all { i -> parts.optJSONObject(i)?.let(good) == true }) return o
            } catch (_: JSONException) {
                // A brace in the words before the json.
            }
            at = answer.indexOf('{', at + 1)
        }
        return null
    }

    fun outlineIn(answer: String): JSONArray? = partsIn(answer) { it.has("from") && it.has("to") }?.getJSONArray("parts")?.let { all ->
        JSONArray((0 until minOf(all.length(), MAX_PARTS)).map { all.getJSONObject(it) })
    }

    fun planIn(answer: String): JSONObject? = partsIn(answer) { (it.optJSONArray("lines")?.length() ?: 0) > 0 }

    /** What the chat still shows of a recap, for when the app has lost its own notes about it. */
    class Shown(val wish: String, val parts: JSONArray, val done: Set<Int>, val titles: List<String>, val videos: List<String>, val captions: Boolean) {
        val missing: List<Int> get() = (1..parts.length()).filter { it !in done }
    }

    fun shown(messages: List<ChatMessage>): Shown? {
        val at = messages.indexOfLast { !it.isUser && it.details == "Recap" && it.text.startsWith("**Making ") }
        if (at < 0) return null
        val line = Regex("(?m)^\\d+\\. (.*) \\((\\d+):(\\d\\d):(\\d\\d) to (\\d+):(\\d\\d):(\\d\\d)\\)$")
        val parts = JSONArray()
        for (m in line.findAll(messages[at].text)) {
            fun second(first: Int) = m.groupValues[first].toInt() * 3600 + m.groupValues[first + 1].toInt() * 60 + m.groupValues[first + 2].toInt()
            parts.put(JSONObject().put("title", m.groupValues[1]).put("from", second(2)).put("to", second(5)))
        }
        val asked = messages.take(at).lastOrNull { it.isUser }?.text ?: return null
        val later = messages.drop(at + 1)
        // Another video was asked for since then. The chat has moved on to it.
        if (parts.length() == 0 || later.any { m -> m.isUser && wanted(m.text) && linkIn(m.text).let { it != null && it != linkIn(asked) } }) return null
        val head = Regex("^\\*\\*Part (\\d+) of \\d+: (.*)\\*\\* \\(")
        val made = later.filter { !it.isUser && it.details == "Recap" }.mapNotNull { head.find(it.text) }
        val videos = later.filter { !it.isUser && it.details == "Recap" }.mapNotNull { Regex("\\(vid:([0-9a-f]{40})\\)").find(it.text)?.groupValues?.get(1) }
        return Shown(asked, parts, made.map { it.groupValues[1].toInt() }.toSet(), made.map { it.groupValues[2] }, videos, "English subtitles of its own" !in messages[at].text)
    }

    /**
     * The video of [shown] among those on the PC. A video that the PC made and the phone still has, byte for
     * byte as long, tells it for sure. Without one, the titles do. [sizes] are those of the phone's videos.
     */
    fun jobFor(shown: Shown, jobs: JSONArray, sizes: Set<Long>): String? {
        val end = (0 until shown.parts.length()).maxOf { shown.parts.getJSONObject(it).optDouble("to") }
        val long = (0 until jobs.length()).map { jobs.getJSONObject(it) }.filter { it.optDouble("duration") >= end - 30 }.sortedByDescending { it.optLong("created") }
        fun JSONArray?.all() = if (this == null) emptyList() else (0 until length()).map { get(it) }
        val found = long.firstOrNull { job -> job.optJSONArray("sizes").all().any { (it as Number).toLong() in sizes } }
            ?: long.firstOrNull { job -> shown.titles.isEmpty() || job.optJSONArray("titles").all().any { it != "" && it in shown.titles } }
        return found?.getString("id")
    }

    /** What is kept of a recap, so that its parts can be made one after the other, also later. */
    class Saved(private val file: File, val data: JSONObject) {
        val job: String get() = data.getString("job")
        val parts: JSONArray get() = data.getJSONArray("parts")
        val wish: String get() = data.optString("wish")
        val seconds: Double get() = data.optDouble("seconds")
        val captions: Boolean get() = data.optBoolean("captions", true)
        val moments: List<String> get() = data.getJSONArray("moments").let { m -> (0 until m.length()).map { m.getString(it) } }

        private val done: Set<Int> get() = data.optJSONArray("done")?.let { d -> (0 until d.length()).map { d.getInt(it) }.toSet() }.orEmpty()

        val missing: List<Int> get() = (1..parts.length()).filter { it !in done }

        fun made(number: Int) {
            data.put("done", JSONArray((done + number).sorted()))
            save()
        }

        /** For a recap that was taken up again: the pieces of the video that were looked at since. Null when all notes were kept. */
        val looked: Set<Int>? get() = data.optJSONArray("looked")?.let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() }

        fun takenUp(made: Set<Int>) {
            data.put("done", JSONArray(made.sorted())).put("looked", JSONArray())
            save()
        }

        fun saw(piece: Int, note: String) {
            data.getJSONArray("looked").put(piece)
            data.getJSONArray("moments").put(note)
            save()
        }

        fun save() {
            file.parentFile?.mkdirs()
            file.writeText(data.toString())
        }

        companion object {
            private fun at(filesDir: File, chat: String) = File(File(filesDir, "recaps"), "$chat.json")

            fun forget(filesDir: File, chat: String) {
                at(filesDir, chat).delete()
            }

            fun of(filesDir: File, chat: String): Saved? =
                runCatching { at(filesDir, chat).takeIf { it.exists() }?.let { Saved(it, JSONObject(it.readText())) } }.getOrNull()

            fun create(filesDir: File, chat: String, job: String, wish: String, seconds: Double, captions: Boolean, parts: JSONArray, moments: List<String>) =
                Saved(at(filesDir, chat), JSONObject().put("job", job).put("wish", wish).put("seconds", seconds).put("captions", captions)
                    .put("parts", parts).put("moments", JSONArray(moments))).also { it.save() }
        }
    }
}
