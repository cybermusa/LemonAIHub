package com.lemonai.hub

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/**
 * Finds out from a message which AI should do what. "Plan it in ChatGPT, write the code with
 * Gemini and let Claude check it" gives three steps. A name that is only talked about, as in
 * "an app like ChatGPT", gives none.
 */
object TeamOrder {

    /** [part] is what the user wrote for this AI. A step that [checks] looks at the work before it. */
    data class Step(val engine: Int, val part: String = "", val checks: Boolean = false, /** The user agrees with it before the next one starts. */ val shows: Boolean = false)

    /** [only] is set for "only Gemini". [justRule] is set when the message has no work in it, only the order. */
    data class Order(val steps: List<Step>, val only: Boolean, val justRule: Boolean)

    const val MAX_STEPS = 6
    private const val START = "(?<![\\p{L}\\p{M}\\p{N}])"
    private const val END = "(?![\\p{L}\\p{M}\\p{N}])"

    // Speech recognition writes the names in many ways, above all their vowels: জেমেনায়, জিমিনাই, জ্যামিনি.
    private const val I = "[িীে]"
    private const val CHAT = "চ(?:্যা|া|ে|্যে)(?:র্)?ট\\s*-?\\s*"

    private val names = listOf(
        EngineConfigStore.IDX_CHATGPT to "chat\\s*-?\\s*g\\s*p\\s*t|$CHAT[জয]$I\\s*[পবফভ]$I\\s*[টডঠদত]$I|$CHAT[জয]$I\\s*[টডত]$I\\s*[পবফ]$I|[জয]${I}পি[টড]$I|gpt",
        EngineConfigStore.IDX_GEMINI to "[gj][ei]m[eia]?n(?:a?i|y|ie|e)|[জয](?:্যা|[েিীৈ])(?:ই|য়)?ম[েিীাৈ]ন(?:াই|ায়|েই|িই|ি|ী|ে|াি|া|য়|ই)|[জয][েিী]ম[িী]ন",
        EngineConfigStore.IDX_CLAUDE to "claude|ক্ল[োৌ]?ডি|ক্ল[োৌ]?[ডদ]|klod",
        EngineConfigStore.IDX_EXTRA to "muse(?:\\s*ai)?|মিউ[জসয]ি?\\s*(?:আ|য়া|া)?ই|মিউজ(?:\\s*এ\\s*আই)?|মিউস(?:\\s*এ\\s*আই)?|মেটা\\s*এ\\s*আই|meta\\s*ai"
    )

    // What speech recognition makes of the names. They count only next to a name that is sure.
    private val misheard = listOf(EngineConfigStore.IDX_GEMINI to "জিমেইল|জিমেল", EngineConfigStore.IDX_CLAUDE to "ক্লাউড|cloud")

    /** The AI with this name, or -1. */
    fun engineOf(word: String): Int = names.firstOrNull { (_, pattern) -> word.isNotEmpty() && Regex(nfc(pattern), RegexOption.IGNORE_CASE).matches(nfc(word)) }?.first ?: -1

    private fun nfc(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)
    private fun rx(s: String) = Regex(nfc(s), RegexOption.IGNORE_CASE)

    private val name = rx(names.joinToString("|", "$START(?:", ")([\\p{L}\\p{M}]*)") { "(${it.second})" })
    private val nameOrMisheard =
        rx((names + misheard).joinToString("|", "$START(?:", ")([\\p{L}\\p{M}]*)") { "(${it.second})" })

    private val aboutIt = rx(
        "^(?:[-\\s]*(?:এর|য়ের|র|'s|’s)$END|\\s*(?:মতো|মত|ছাড়া|বাদ|নয়|না|api|clone|app|apps|key|model|website|site|logo|account|extension|plugin|vs|versus|" +
            "এপিআই|অ্যাপ|এপ|মডেল|একাউন্ট|অ্যাকাউন্ট|লোগো|ক্লোন|সাইট|কি|কী|is|was|or|are|moto|chara)$END)"
    )
    private val notWanted = rx("(?:$START(?:like|about|than|not|without|versus|vs|don't use|dont use|never use|instead of|no)\\s+(?:the\\s+)?)$")
    private val given = rx(
        "^(?:\\s*[:：]|\\s*(?:→|->)|[-\\s]*(?:এ|তে|কে)\\s+(?:দিয়ে|বলো|দাও|দেখাও|জিজ্ঞ|পাঠাও|দেখতে|করতে|প্ল্যান|কোড|কাজ|লিখ|লেখ)|" +
            "[-\\s]*(?:দিয়ে|দিয়া|দ্বারা|কে দিয়ে|তুমি|diye|dia|tumi)$END|" +
            "\\s+(?:will|should|must|shall|to|plans?|writes?|codes?|builds?|makes?|checks?|reviews?|tests?|fixes|does|do|creates?|designs?|" +
            "translates?|answers?|finds?|explains?|summari[sz]es?|researche?s?|verif(?:y|ies))$END)"
    )
    private val givenBefore = rx("$START(?:use|using|ask|let|have|tell|via|through|শুধু|শুধুমাত্র|খালি|only|just|sudhu|প্রথমে|তারপর|তারপরে|এরপর|এরপরে)\\s+$")
    private val maybeBefore = rx("$START(?:with|by|in|on|to|from|then)\\s+$")
    /** "Gemini renames": any verb counts when another AI has a part as well. */
    private val anyVerb = rx("^\\s+(?!(?:is|was|has|vs|this|as|its|us)\\b)[a-z]{2,}s$END")
    /** "ChatGPT একটা প্রম্পট লিখে নাও": the same, when nothing but the verb tells it. */
    private val asked = rx(
        "(?:^\\s*|$START)(?:করো|কর|করে|করুন|লিখো|লেখো|লেখ|লিখে|লিখুন|বানাও|বানিয়ে|দাও|দিও|দেও|নাও|নিও|দেখো|দেখে|বলো|আঁকো|খুঁজো|খোঁজো|" +
            "koro|kore|likho|lekho|likhe|banao|baniye|dao|dio|nao|dekho|bolo)$END"
    )
    private val thirdPerson = rx("(?:করবে|লিখবে|দেখবে|বানাবে|বলবে|দিবে|দেবে|করুক|লিখুক|দেখুক|korbe|likhbe|dekhbe|banabe|dibe|debe)$END")
    private val together = rx("^\\s*(?:,|&|\\+|আর|ও|এবং|and|ar|o|ebong|then)\\s*$")
    private val checking = rx(
        "$START(?:check|review|verif|audit|test|proof|inspect)|চেক|রিভিউ|যাচাই|পরীক্ষা|বিশ্লেষণ|পর্যালোচনা|ঠিক\\s*আছে|ঠিকঠাক|ভুল|" +
            "$START(?:দেখো|দেখবে|দেখে|দেখাও|দেখুক|dekho|dekhbe|jachai|thik\\s*ache|vul|bhul)"
    )
    private val onlyIf = rx("থাকলে|হলে|পেলে|$START(?:if|when|jodi|thakle|hole|pele|যদি)$END")
    private val onlyWord = rx("$START(?:only|just|শুধু|শুধুমাত্র|খালি|কেবল|sudhu|shudhu)$END")
    private val standing = rx("এখন\\s*থেকে|সব\\s*সময়|সবসময়|প্রতিবার|$START(?:from now on|always|every time|ekhon theke|sob\\s*somoy)$END")
    private val filler = rx("$START(?:এখন|থেকে|সব|সময়|সবসময়|প্রতিবার|এই|চ্যাটে|চ্যাট|আচ্ছা|ওকে|তাহলে|তো|আর|এবং|ও|from|now|on|always|every|time|in|this|chat|ok|okay|please|and|then|so)$END")
    private val cut = Regex("[,;।\\n]|\\.(?=\\s|$)")

    private class Mention(val engine: Int, val from: Int, val nameEnd: Int, val to: Int, val suffix: String) { var sure = false; var maybe = false }

    private fun mentions(text: String, pattern: Regex, engines: List<Int>) = pattern.findAll(text).map { m ->
        val at = (1..engines.size).first { m.groups[it] != null }
        Mention(engines[at - 1], m.range.first, m.groups[at]!!.range.last + 1, m.range.last + 1, m.groupValues.last())
    }.toList()

    private fun judge(text: String, list: List<Mention>) {
        list.forEachIndexed { i, m ->
            val before = text.substring(0, m.from)
            val after = text.substring(m.to)
            val own = after.substring(0, minOf(after.length, (list.getOrNull(i + 1)?.from ?: text.length) - m.to)).split(cut)[0]
            if (m.suffix in ABOUT || aboutIt.containsMatchIn(after) || notWanted.containsMatchIn(before)) return@forEachIndexed
            if (m.suffix.isNotEmpty() && m.suffix !in CASES) return@forEachIndexed
            m.sure = m.suffix.isNotEmpty() || given.containsMatchIn(after) || givenBefore.containsMatchIn(before) || thirdPerson.containsMatchIn(own)
            m.maybe = maybeBefore.containsMatchIn(before) || anyVerb.containsMatchIn(after) || asked.containsMatchIn(own)
        }
        // "ChatGPT and Gemini should ..." is about both.
        for (i in list.size - 2 downTo 0) {
            val next = list[i + 1]
            if ((next.sure || next.maybe) && list[i].suffix.isEmpty() && together.matches(text.substring(list[i].to, next.from))) {
                list[i].sure = list[i].sure || next.sure
                list[i].maybe = true
            }
        }
    }

    private val ABOUT = listOf("র", "এর", "য়ের", "ের", "s").map(::nfc)
    private val CASES = listOf("ে", "এ", "তে", "কে", "টা", "টাকে", "ও", "ই", "য়", "য়ে", "রে", "te", "ke").map(::nfc)

    fun read(prompt: String): Order {
        // Names inside code are not instructions.
        val text = nfc(prompt.replace(Regex("```[\\s\\S]*?(?:```|$)")) { " ".repeat(it.value.length) })
        val sites = names.map { it.first }
        var found = mentions(text, name, sites).also { judge(text, it) }
        if (found.any { it.sure || it.maybe }) {
            val more = mentions(text, nameOrMisheard, sites + misheard.map { it.first }).also { judge(text, it) }
            if (more.count { it.sure || it.maybe } > found.count { it.sure || it.maybe }) found = more
        }
        val several = found.filter { it.sure || it.maybe }.map { it.engine }.distinct().size > 1
        val used = found.filter { it.sure || (it.maybe && several) }
        val steps = mutableListOf<Step>()
        var rest = text
        used.forEachIndexed { i, m ->
            // The words that belong to a name: its own part of the sentence, up to the next name.
            val left = maxOf(cut.findAll(text.substring(0, m.from)).lastOrNull()?.range?.last?.plus(1) ?: 0, used.getOrNull(i - 1)?.to ?: 0)
            val next = used.getOrNull(i + 1)?.from ?: text.length
            val ownEnd = m.to + (cut.find(text.substring(m.to, next))?.range?.first ?: (next - m.to))
            val part = text.substring(left, ownEnd).trim(' ', ',', '.', ':', '-')
            rest = rest.replaceRange(left, ownEnd, " ".repeat(ownEnd - left))
            val last = steps.lastOrNull()
            if (last?.engine == m.engine) {
                steps[steps.size - 1] = last.copy(part = "${last.part}. $part", checks = last.checks && checking.containsMatchIn(part))
            } else if (!(steps.any { it.checks } && steps.any { it.engine == m.engine } && onlyIf.containsMatchIn(part))) {
                // "If it finds mistakes, Gemini fixes them" is no step of its own: a check sends the work back by itself.
                steps += Step(m.engine, part.take(400), steps.isNotEmpty() && checking.containsMatchIn(part))
            }
        }
        val plan = steps.take(MAX_STEPS)
        val only = plan.size == 1 && onlyWord.containsMatchIn(plan[0].part)
        val left = filler.replace(standing.replace(rest, " "), " ").count { it.isLetter() }
        return Order(plan, only, plan.isNotEmpty() && standing.containsMatchIn(text) && left < 12)
    }

    /** The words of a step say that it looks at the work before it. */
    fun isCheck(part: String) = checking.containsMatchIn(nfc(part))

    fun encode(steps: List<Step>): String = JSONArray().apply {
        steps.forEach { put(JSONObject().put("e", it.engine).put("part", it.part).put("checks", it.checks).apply { if (it.shows) put("shows", true) }) }
    }.toString()

    fun decode(saved: String): List<Step> = try {
        val a = JSONArray(saved.ifEmpty { "[]" })
        (0 until a.length()).map { a.getJSONObject(it) }.map { Step(it.getInt("e"), it.optString("part"), it.optBoolean("checks"), it.optBoolean("shows")) }
            .filter { it.engine in 0..EngineConfigStore.IDX_EXTRA }
    } catch (_: org.json.JSONException) {
        emptyList()
    }
}
