package com.lemonai.hub

import java.text.Normalizer
import java.util.Locale

/**
 * How the AIs of a team help each other. An AI that cannot make something itself asks for it in its
 * answer, and one that cannot go on leaves its unfinished work to another one.
 */
object Crew {

    enum class Kind { PICTURE, VIDEO, HELP }

    /** Something that an AI needs from the others. [by] is the AI it would like to have it from, or -1. */
    data class Need(val kind: Kind, val name: String, val what: String, val by: Int = -1)

    /** The last line of a complete answer. An answer that stops at a limit does not have it. */
    const val END = "[[END OF ANSWER]]"
    /** Under a plan. The user has to agree before the others start. */
    const val PLAN_QUESTION = "Shall the team make it like this?"
    const val PLAN_YES = "Yes, make it"
    const val PLAN_CARD = "\n\n<LimeAsk question=\"$PLAN_QUESTION\"><LimeOption label=\"$PLAN_YES\"/></LimeAsk>"
    const val MAX_NEEDS = 8
    /** So many lines of unfinished code are said again, to find the place where it goes on. */
    private const val OVERLAP = 3

    const val HOW_TO_ASK = "\nIf the job really needs something that you cannot make well yourself, such as a picture, ask for it on a line of its own in exactly this form, " +
        "and LimeAI gets it from another AI as a file with that name:\n" +
        "[[NEED picture: scene-1.png: everything that is in the picture, its style, colours, light and shape]]\n" +
        "Write \"video: clip-1.mp4\" for a short clip, and \"help: a-short-name\" with a question for an answer in words. " +
        "\"NEED picture by Muse\", \"by Gemini\" or \"by ChatGPT\" asks a certain one. Every request has to make sense by itself, because the other AI does not see this chat. " +
        "Ask for at most $MAX_NEEDS things, and for nothing that code can draw well."
    const val HOW_TO_END = "\nWrite $END alone on the very last line of your answer, so that it is clear that nothing is missing."

    private const val VOICE = "If the user sent a voiceover, an SRT file or times, every scene and every word on the screen follows those exact times, and no word is seen before it is spoken. "
    private const val PLAN = "You are the director of a professional motion graphics video. Plan all of it: the size and the length, the style with exact colours and fonts, " +
        "and for every scene its start and end in seconds, what is seen, how each thing moves and with what easing, the exact words on the screen, and how it goes over to the next scene. " + VOICE +
        "Plan it so well that another AI can write the code without a question. Ask for every picture that the video needs, all in one style. Write no code yourself. The user sees your plan before the work goes on."
    private const val CODE = "Write the complete code of the video as one HTML page with everything in it, exactly as planned and at a professional level: rich layers, smooth easing, light, depth and exact timing. " + VOICE +
        "Draw every moment from one time only: window.duration is the length in seconds, and window.renderAt(seconds) draws the picture of that moment, always the same for the same time, without timers or CSS animations that run by themselves. " +
        "The page plays by itself with requestAnimationFrame and fits the screen. Use the pictures by their exact file names, as files beside the page, and wait until they are loaded."
    private const val CHECK = "Check whether every scene of the plan is there with its times, words, pictures and movements, whether it looks professional, and whether the code runs without a mistake. Name only what really has to change."

    /** What an AI has to know for its part in a motion graphics video. */
    fun videoBrief(step: TeamOrder.Step, first: Boolean): String = if (step.checks) CHECK else if (first) PLAN else CODE

    /** These steps make a motion graphics video, whoever does them. */
    fun isVideoTeam(plan: List<TeamOrder.Step>) = plan.size > 1 && !plan[1].checks && plan.any { motion.containsMatchIn(nfc(it.part)) }

    private val need = Regex(
        "\\\\?\\[\\\\?\\[\\s*NEED\\s+(picture|image|photo|video|clip|help)(?:\\s+(?:by|from)\\s+(\\w+))?\\s*:\\s*([^:\\n\\]]{1,60}?)\\s*:\\s*([\\s\\S]{3,2000}?)\\s*\\\\?]\\\\?]",
        RegexOption.IGNORE_CASE
    )
    private val onlyNeeds = Regex("(?m)^[ \\t]*`{3,}[^\\n]*\\n((?:\\s*\\[\\[\\s*NEED\\b[\\s\\S]*?]]\\s*?\\n)+)[ \\t]*`{3,}[ \\t]*$")
    private val end = Regex("[ \\t>*_]*\\\\?\\[\\\\?\\[\\s*END OF ANSWER\\s*\\\\?]\\\\?][ \\t*_]*", RegexOption.IGNORE_CASE)
    private val tag = Regex("<LimeNeed kind=\"(\\w+)\" name=\"([^\"]*)\" by=\"(-?\\d+)\" what=\"([^\"]*)\"/>")

    private val gap = Regex("(<LimeNeed [^>]*/>)\\s+(?=<LimeNeed )")

    fun isWhole(answer: String) = end.containsMatchIn(answer)
    fun withoutEnd(answer: String) = end.replace(answer, "").trimEnd()

    /** The requests of an answer become tags, which look like a list in the chat. */
    fun tagged(answer: String): String {
        val names = mutableSetOf<String>()
        return need.replace(onlyNeeds.replace(answer) { it.groupValues[1] }) { m ->
            val kind = when (m.groupValues[1].lowercase(Locale.US)) {
                "video", "clip" -> Kind.VIDEO
                "help" -> Kind.HELP
                else -> Kind.PICTURE
            }
            val by = TeamOrder.engineOf(m.groupValues[2])
            val name = nameFor(kind, m.groupValues[3])
            if (!names.add(name)) "" else "\n<LimeNeed kind=\"$kind\" name=\"${quote(name)}\" by=\"$by\" what=\"${quote(m.groupValues[4].replace(Regex("\\s+"), " "))}\"/>\n"
        }
    }

    fun needsIn(text: String): List<Need> = tag.findAll(text).mapNotNull { m ->
        val kind = Kind.entries.firstOrNull { it.name == m.groupValues[1] } ?: return@mapNotNull null
        Need(kind, unquote(m.groupValues[2]), unquote(m.groupValues[4]), m.groupValues[3].toIntOrNull() ?: -1)
    }.take(MAX_NEEDS).toList()

    /** The requests as lines to read. */
    fun readable(text: String): String = if ("<LimeNeed" !in text) text else tag.replace(gap.replace(text, "$1\n")) { "- **${unquote(it.groupValues[2])}**: ${unquote(it.groupValues[4])}" }

    /** An answer that is still being written, without the marks that are only for the app. */
    fun whileWriting(text: String): String {
        if ("[[" !in text) return text
        val done = readable(tagged(withoutEnd(text)))
        // The beginning of a mark that is not complete yet.
        return done.replace(Regex("\\[\\[[^\\]]{0,2100}$"), "").trimEnd()
    }

    /** A name that can be a file beside a page, whatever the AI wrote. */
    private fun nameFor(kind: Kind, wanted: String): String {
        val plain = wanted.trim().trim('`', '"', '\'', '*').substringAfterLast('/').replace(Regex("[^\\p{L}\\p{M}\\p{N}._-]+"), "-").trim('-', '.').take(60).ifEmpty { "item" }
        val ending = plain.substringAfterLast('.', "").lowercase(Locale.US)
        return when (kind) {
            Kind.PICTURE -> if (ending in setOf("png", "jpg", "jpeg", "webp")) plain else "${plain.substringBeforeLast('.')}.png"
            Kind.VIDEO -> if (ending in setOf("mp4", "webm")) plain else "${plain.substringBeforeLast('.')}.mp4"
            Kind.HELP -> plain
        }
    }

    private fun quote(s: String) = s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
    private fun unquote(s: String) = s.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    /** What the AI that makes it gets to read. */
    fun order(n: Need): String = when (n.kind) {
        Kind.PICTURE -> "Make this picture now, and show the picture itself in your answer. Do not ask anything back.\n\n${n.what}\n\n(Its name is ${n.name}.)"
        Kind.VIDEO -> "Make this short video now, and show the video itself in your answer. Do not ask anything back.\n\n${n.what}\n\n(Its name is ${n.name}.)"
        Kind.HELP -> "${n.what}\n\nAnswer in full, and do not ask anything back.\n\n(${n.name})"
    }

    // ---------------------------------------------------------------- work that somebody else goes on with

    private val block = Regex("(?m)^[ \\t]*(`{3,})([^\\n]*)\\n([\\s\\S]*?)^[ \\t]*\\1[ \\t]*$")
    private val pageStart = Regex("^\\s*(?:<!--[\\s\\S]*?-->\\s*|//[^\\n]*\\n\\s*)*(?:<!doctype html|<html[\\s>])", RegexOption.IGNORE_CASE)
    private val onlyLimit = Regex("limit|try again|upgrade|সীমা|লিমিট", RegexOption.IGNORE_CASE)

    /** The code of an answer stops in the middle, whatever the page of the AI says. */
    fun isCut(answer: String): Boolean {
        val last = block.findAll(answer).lastOrNull()?.groupValues?.get(3) ?: return false
        return pageStart.containsMatchIn(last) && !last.contains("</html>", true) && "</body>" !in last
    }

    /** What can be used of an answer that stopped, or nothing when it is only the notice about the limit. */
    fun usable(partial: String): String = withoutEnd(partial).trim().let { if (it.length < 400 && "```" !in it && (it.length < 40 || onlyLimit.containsMatchIn(it))) "" else it }

    /** Tells an AI to go on with [left], which [who] did not finish. */
    fun goOn(who: String, left: String): String {
        val code = block.findAll(left).lastOrNull()?.groupValues?.get(3)?.trimEnd()
        val start = if (who.isEmpty()) "\n\nYour last answer stopped before it was complete." else "\n\n$who could not finish this job. What it has done so far is the last thing in the chat above."
        return if (code == null || isEnded(code)) "$start Do not start over. Keep what is good, and send the finished whole."
        else "$start Do not start over and do not send again what is there. The code goes on after these lines:\n\n```\n${code.lines().takeLast(OVERLAP + 9).joinToString("\n")}\n```\n\n" +
            "Begin your code block with the last $OVERLAP of these lines exactly as they are, and write only the rest, up to the end of the work. LimeAI puts the two pieces together."
    }

    /** Puts the unfinished [left] and its [rest] together. When the rest is a complete new version, only that one counts. */
    fun join(left: String, rest: String): String {
        val a = block.findAll(left).lastOrNull() ?: return if ("```" in rest || rest.length > left.length) rest else "$left\n\n$rest".trim()
        val b = block.find(rest) ?: return if (rest.isBlank()) left else "$left\n\n$rest"
        val old = a.groupValues[3].trimEnd()
        val new = b.groupValues[3].trimEnd()
        if (header(new) != null && header(new) != header(old) || isEnded(old) && !pageStart.containsMatchIn(new)) return "$left\n\n$rest"
        val whole = if (pageStart.containsMatchIn(new) || header(new) != null && header(new) == header(old)) new else stitch(old.lines(), new.lines())
        return left.substring(0, a.range.first) + a.groupValues[1] + a.groupValues[2] + "\n" + whole + "\n" + a.groupValues[1] + rest.substring(b.range.last + 1)
    }

    private fun isEnded(code: String) = code.trimEnd().endsWith("</html>", true)

    private fun header(code: String) = Regex("^\\s*\\S{0,4}\\s*(?:FILE|FILENAME|PATH)\\s*:\\s*(\\S+)").find(code)?.groupValues?.get(1)

    private fun stitch(old: List<String>, new: List<String>): String {
        fun same(a: String, b: String) = a.trim() == b.trim()
        // The last line can have stopped in the middle, so the search also tries without it.
        for (drop in 0..2) {
            val kept = old.dropLast(drop)
            for (n in minOf(kept.size, new.size, 60) downTo 1) {
                val lines = new.take(n)
                if (lines.all { it.isBlank() } || n == 1 && lines[0].trim().length < 6) continue
                if (lines.indices.all { same(kept[kept.size - n + it], lines[it]) }) return (kept + new.drop(n)).joinToString("\n")
            }
        }
        // It may have finished the broken line itself.
        val broken = old.last().trim()
        if (broken.isNotEmpty() && new.first().trim().let { it.startsWith(broken) && it != broken }) return (old.dropLast(1) + new).joinToString("\n")
        return (old + new).joinToString("\n")
    }

    // ---------------------------------------------------------------- what the user says

    private val yesWords = (
        "yes yeah yep ok okay go on start make it looks good perfect great fine nice please now do the plan is all right thanks sure begin continue " +
            "হ্যাঁ হ্যা হা জি জ্বি ওকে অকে ঠিক আছে ভালো ভাল সুন্দর পারফেক্ট দারুণ শুরু করো কর করে দাও দেও ফেলো ফেল বানাও বানিয়ে তাহলে এবার এখন এটা এটাই প্ল্যান চলবে হবে কাজ তুমি হইছে হয়েছে " +
            "চালিয়ে যাও যাক চালাও বাকি বাকিটা শেষ আগের থেকে সেখান from there finish rest where it stopped " +
            "ha hae ji thik ache valo bhalo shuru suru koro kore dao banao baniye"
        ).split(' ').map(::nfc).toSet()

    private fun nfc(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)

    /** The user agrees with a plan, and says nothing that would change it. */
    fun isYes(text: String): Boolean {
        val words = nfc(text).lowercase(Locale.US).split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }
        return words.size in 1..10 && words.all { it in yesWords }
    }

    private val motion = Regex(nfc("motion\\s*-?\\s*(?:graphics?|video)|graphics?\\s*-?\\s*motion|(?:animated|animation|explainer)\\s+video|মোশন|গ্রাফিক্স?\\s*(?:মোশন|ভিডিও)|(?:অ্যানিমেশন|এনিমেশন|অ্যানিমেটেড|এনিমেটেড)\\s*ভিডিও"), RegexOption.IGNORE_CASE)
    private val making = Regex(nfc("\\b(?:make|create|build|produce|generate|render|need|want|banao|baniye|banai|koro)\\b|বানা|বানি|তৈরি|তৈরী|লাগবে|চাই|করে\\s*দ|করো"), RegexOption.IGNORE_CASE)
    private val aboutOnly = Regex(nfc("\\b(?:what is|how (?:do|to|can)|difference|ideas? for|script only|title|caption)\\b|কী\\s*$|কি\\s*\\?|কীভাবে|কিভাবে|আইডিয়া|শুধু\\s*স্ক্রিপ্ট"), RegexOption.IGNORE_CASE)

    private val planning = Regex(nfc("\\bplan|storyboard|প্ল্যান|প্লান|পরিকল্পনা"), RegexOption.IGNORE_CASE)
    fun isPlan(part: String) = planning.containsMatchIn(nfc(part))

    /** The message asks for a video that is made with code, which is a job for the whole team. */
    fun wantsMotionVideo(prompt: String): Boolean = nfc(prompt).let { motion.containsMatchIn(it) && making.containsMatchIn(it) && !aboutOnly.containsMatchIn(it) }

    /** The place where the code expects the file [name]. */
    fun placeOf(name: String, code: String): String =
        Regex("[\"'(`]\\s*(?:\\./|/)?((?:[\\w.-]+/)*)" + Regex.escape(name)).findAll(code).map { it.groupValues[1] }.firstOrNull { ".." !in it }.orEmpty() + name
}
