package com.lemonai.hub

import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

/** A recap of a drama or film: what starts it, what the AIs are asked, and the plan that the PC cuts by. */
object Recap {

    private val link = Regex(
        "https?://(?:[\\w-]+\\.)*(?:youtube\\.com|youtu\\.be|facebook\\.com|fb\\.watch|tiktok\\.com|dailymotion\\.com|vimeo\\.com|drive\\.google\\.com)/[^\\s<>\"']+" +
            "|https?://[^\\s<>\"']+\\.(?:mp4|mkv|mov|webm)(?:\\?[^\\s<>\"']*)?",
        RegexOption.IGNORE_CASE
    )

    // Bangla letters can be written in two ways, so both sides are brought to one.
    private fun nfc(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC)

    private val subject = Regex(nfc("clip|recap|drama|movie|film|voice\\s*-?\\s*over|ক্লিপ|রিক্যাপ|ড্রামা|মুভি|সিনেমা|ভয়েস"), RegexOption.IGNORE_CASE)
    private val making = Regex(nfc("\\b(?:make|cut|edit|create|bana\\w*|banay\\w*|koro|kore)\\b|বানা|বানিয়|কাট|কেটে|এডিট|তৈরি|দাও|করো|clip|ক্লিপ|recap|রিক্যাপ|voice\\s*-?\\s*over|ভয়েস"), RegexOption.IGNORE_CASE)

    fun linkIn(text: String): String? = link.find(text)?.value?.trimEnd('.', ',', ')', ']', '।')

    /** Whether these words ask for a video to be cut from another one. */
    fun wanted(text: String): Boolean {
        val words = nfc(link.replace(text, " "))
        return subject.containsMatchIn(words) && making.containsMatchIn(words)
    }

    private val aboutPlan = Regex(nfc("\\b(?:plan|part|line|script|story|hindi|voice|start|end|shorter|longer)\\b|প্ল্যান|পার্ট|লাইন|স্ক্রিপ্ট|গল্প|ভয়েস|শুরু|শেষ|ছোট|বড়"), RegexOption.IGNORE_CASE)

    fun changes(text: String) = aboutPlan.containsMatchIn(nfc(text))

    /** Marks the message with the plan, so that "yes" later finds it. */
    const val MARK = "\"pcJob\""

    fun time(seconds: Double): String {
        val s = seconds.toInt()
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    }

    fun look(part: Int, parts: Int, start: Double, end: Double, sound: Boolean, subtitles: String) = buildString {
        append("We make a short recap video from a longer drama. The attached pictures are frames of part $part of $parts, ")
        append("from ${start.toInt()} to ${end.toInt()} seconds of the video. The time on each picture is hours:minutes:seconds of the video. ")
        if (sound) append("The sound file is the same part, and its second 0 is second ${start.toInt()} of the video. ")
        append("Look and listen closely, and list the strongest moments of this part, at most 10, one line each:\n")
        append("start-end in seconds of the video | who, what happens and what is said | how much it grips, 1 to 10\n")
        append("Then two sentences about the story in this part. Write only what is really there. Nothing else.")
        if (subtitles.isNotBlank()) append("\n\nThe subtitles of this part:\n").append(subtitles.take(3000))
    }

    fun plan(wish: String, seconds: Double, moments: List<String>) = buildString {
        append("You are the writer and editor of a Hindi recap of a drama, for vertical videos on Facebook Reels and YouTube Shorts.\n")
        append("The video is ${seconds.toInt()} seconds long. The user wrote: \"").append(wish.take(500)).append("\"\n")
        append("Make as many videos (\"parts\") as the user asks for, and otherwise one for every 15 minutes of the source, at most 3. ")
        append(if (seconds >= 420) "Each is 150 to 180 seconds long: about 350 to 420 Hindi words." else "Each is shorter than half of the source.")
        append("\nRules:\n- The narration is Hindi in Devanagari, spoken like a gripping storyteller. A line is one or two short sentences.\n")
        append("- The first line is the most gripping moment of the story, so that nobody scrolls on.\n")
        append("- Something new happens every 20 seconds. Each part ends open, at a question, so that people look for the next one.\n")
        append("- \"from\" and \"to\" are the seconds of the source that are shown while the line is spoken, and they fit what the line says.\n")
        append("- Tell only what really happens. \"mood\" is tense, sad, happy, romantic or action.\n")
        append("Answer with a short summary of the story and the parts in the language of the user, then one json code block, exactly like this:\n")
        append("```json\n{\"title\":\"...\",\"parts\":[{\"title\":\"Part 1\",\"mood\":\"tense\",\"lines\":[{\"say\":\"...\",\"from\":12,\"to\":18}]}]}\n```\n")
        append("\nThe moments of the source:\n")
        val room = 5200 / maxOf(1, moments.size)
        moments.forEach { append(it.trim().take(room)).append('\n') }
    }

    fun change(wish: String, plan: String) =
        "The user wants the plan of the recap changed: \"${wish.take(800)}\"\nSend the whole plan again, a short summary and then one json code block, in the same form as before.\n\nThe plan so far:\n${plan.take(6000)}"

    fun repair(problem: String) = "The computer could not use the plan: $problem\nSend the whole json code block again, corrected."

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

    /** The plan in an answer, or null. Sites wrap code in their own ways, so the braces count. */
    fun planIn(answer: String): JSONObject? {
        val end = answer.lastIndexOf('}')
        var at = answer.indexOf('{')
        while (at in 0 until end) {
            try {
                val o = org.json.JSONTokener(answer.substring(at, end + 1)).nextValue() as? JSONObject
                val parts = o?.optJSONArray("parts")
                if (parts != null && parts.length() > 0 && (0 until parts.length()).all { (parts.optJSONObject(it)?.optJSONArray("lines")?.length() ?: 0) > 0 }) return o
            } catch (_: JSONException) {
                // A brace in the words before the plan.
            }
            at = answer.indexOf('{', at + 1)
        }
        return null
    }

    /** What the user reads: the words of the AI, and every line of the narration with its time. */
    fun message(job: String, answer: String, plan: JSONObject): String {
        val words = answer.substringBefore("```").substringBefore("{\"").trim().take(1500)
        val parts = plan.getJSONArray("parts")
        val script = (0 until parts.length()).joinToString("\n\n") { i ->
            val part = parts.getJSONObject(i)
            val lines = part.getJSONArray("lines")
            "**${part.optString("title", "Part ${i + 1}")}**\n" + (0 until lines.length()).joinToString("\n") { n ->
                val line = lines.getJSONObject(n)
                "${n + 1}. ${line.optString("say")} _(${line.opt("from")}s)_"
            }
        }
        val kept = JSONObject(plan.toString()).put("pcJob", job)
        return (if (words.isEmpty()) "" else "$words\n\n") + script + "\n\n```json\n$kept\n```"
    }
}
