package com.lemonai.hub

import java.text.Normalizer
import kotlin.math.abs

/**
 * Finds out whether a message asks for an upload to GitHub, and to which repository.
 * Understands English, Bengali and Bengali in Latin letters. The caller still asks for permission.
 */
object PushIntent {

    data class Result(
        /** The message asks to upload something. */
        val wants: Boolean = false,
        /** The message says not to upload. */
        val refuses: Boolean = false,
        /** About everything this chat makes from now on, not about something that exists already. */
        val future: Boolean = false,
        /** From a link, as owner/name. */
        val repo: String? = null,
        val branch: String? = null,
        private val makes: Boolean = false,
        private val otherWords: List<String> = emptyList()
    ) {
        /** True when the message is only the upload request, with no work for an AI in it. */
        fun isOnlyCommand(repoName: String? = null): Boolean {
            val name = repoName?.let { words(it.substringAfter('/')) }.orEmpty()
            return wants && (future || !makes) && otherWords.count { it !in name } <= 1
        }
    }

    private val code = Regex("```[\\s\\S]*?(?:```|$)")
    private val link = Regex(
        "(?:https?://)?(?:www\\.)?github\\.com/([A-Za-z0-9-]+)/([A-Za-z0-9._-]*[A-Za-z0-9_-])(?:/tree/([^\\s?#)\\]]+))?[^\\s)\\]]*",
        RegexOption.IGNORE_CASE
    )
    private val ownerName = "([A-Za-z0-9][A-Za-z0-9-]*/[A-Za-z0-9._-]*[A-Za-z0-9_-])"
    private val nameBesideRepo = Regex(
        "(?:repo|repository|রিপো\\S*)\\s*(?:is|name|নাম)?\\s*[:=]?\\s*[`\"']?$ownerName|$ownerName[`\"']?\\s+(?:repo|রিপো)",
        RegexOption.IGNORE_CASE
    )
    private val sentenceEnd = Regex("[\\n।!?;]+|\\.(?=\\s|$)")
    private val notWord = Regex("[^\\p{L}\\p{M}\\p{N}]+")

    private fun nfc(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)
    private fun list(s: String) = nfc(s).split(' ').filter { it.isNotEmpty() }
    private fun words(s: String) = nfc(s.lowercase()).split(notWord).filter { it.isNotEmpty() }
    private fun String.startsWithAny(list: List<String>) = list.any { startsWith(it) }

    private const val LINK_WORD = "githublink"
    private val gitHub = list("github গিটহাব")
    private val repoWords = list("repo রিপো $LINK_WORD")
    private val mention = gitHub + repoWords
    private val strong = list("push upload commit deploy publish update sync আপলোড আপ্লোড পুশ কমিট ডিপ্লয় পাবলিশ আপডেট")
    private val weak = list("দাও দিও দিবা দিবে দিবেন দেবে দেবেন দিয়ে রাখ পাঠা send put save dao dio diba dibe diye")
    private val done = list("করেছ করছিলাম হয়েছ হয়ে করলাম korechi hoyeche")
    private val place = list("to on in into e te a এ তে")
    private val question = list("how why explain কীভাবে কিভাবে কেন kivabe kibhabe keno বুঝাও বুঝিয়ে ব্যাখ্যা")
    private val notBefore = list("don dont not never without stop")
    private val notAfter = list("না নাই na")
    private val forget = list("forget ভুল bhul vul miss")
    private val always = list("whatever everything always যেগুলো যেগুলা যা যাই সবসময় যখনই jegulo")
    private val make = list("make build create write add fix change remove design convert বানা তৈরি ফিক্স যোগ লেখ লিখ ডিজাইন banao toiri")
    private val filler = list(
        "this that it its to my the a an in on at and please now zip file files code project all branch main master ok okay yes " +
            "do does you your i of for from is be with account then name named link here will should every time " +
            "কর কোর করে দাও দিও দিব দেব দিয় এটা এটি এই ওই সেই যে আমার আমি তুমি তোমার আমাকে জিপ ফাইল কোড প্রজেক্ট সব এখন ওকে হ্যাঁ ঠিক আছে প্লিজ " +
            "তো একটু ভালোভাবে ভালো নাম লিংক লিঙ্ক হচ্ছে মধ্যে মাঝে টা টাকে কে এ তে ও এবং আর তারপর তারপরে থেকে একাউন্ট অ্যাকাউন্ট হবে যেন কাজ চ্যাট এখানে " +
            "koro kore dao dio diba amar ei eta ta te e dont forget ভুল না"
    )
    // Short words must match as they are. Only the Bengali "do" also counts with every ending.
    private val shortFiller = filler.filter { it.length <= 2 }.toSet()
    private val longFiller = filler.filter { it.length > 2 } + nfc("কর")

    fun read(prompt: String): Result {
        val plain = nfc(prompt.replace(code, "\n"))
        val linked = link.find(plain)
        val beside = nameBesideRepo.find(plain)?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }
        val repo = linked?.let { "${it.groupValues[1]}/${it.groupValues[2].removeSuffix(".git")}" } ?: beside
        val branch = linked?.groupValues?.get(3)?.trim('/', '.', ',')?.ifEmpty { null }

        var text = plain.replace(link, " $LINK_WORD ").lowercase()
        if (beside != null) text = text.replace(beside.lowercase(), " ")
        text = text.replace("git hub", "github").replace("গিট হাব", "গিটহাব")

        var wants = false
        var refuses = false
        val all = mutableListOf<String>()
        for (sentence in text.split(sentenceEnd)) {
            val w = words(sentence)
            all += w
            if (w.isEmpty() || linked == null && w.none { it.startsWithAny(mention) }) continue
            val at = w.indices.firstOrNull { i ->
                w[i].startsWithAny(strong) && !w[i].endsWith("ed") && w.getOrNull(i + 1)?.startsWithAny(done) != true
            } ?: if (saysWhere(w)) w.indexOfLast { it.startsWithAny(weak) } else -1
            if (at < 0) continue
            if (w.first() == "what" || w.indices.any { it != at && w[it].startsWithAny(question) && abs(it - at) <= 6 }) continue
            val forgets = w.any { it.startsWithAny(forget) }
            val no = !forgets && (w.subList(maxOf(0, at - 4), at).any { it in notBefore } ||
                w.subList(at + 1, minOf(w.size, at + 4)).any { it in notAfter })
            if (no) refuses = true else wants = true
        }
        if (refuses) wants = false
        val other = all.filterNot {
            it in shortFiller || it.startsWithAny(longFiller) || it.startsWithAny(mention) || it.startsWithAny(strong) ||
                it.startsWithAny(weak) || it in always || it.startsWithAny(make)
        }
        val fixes = all.zipWithNext().any { (a, b) -> a == nfc("ঠিক") && b.startsWith(nfc("কর")) }
        return Result(
            wants = wants,
            refuses = refuses,
            future = all.any { it in always } || "from now" in text || nfc("এখন থেকে") in text,
            repo = repo,
            branch = branch,
            makes = fixes || all.any { it.startsWithAny(make) },
            otherWords = other
        )
    }

    /** "to GitHub" or its Bengali forms, which "give" and "send" need to mean an upload. */
    private fun saysWhere(w: List<String>): Boolean = w.indices.any { i ->
        if (!w[i].startsWithAny(mention)) return@any false
        nfc("হাবে") in w[i] || w[i].endsWith(nfc("তে")) || w.getOrNull(i + 1) in place.drop(4) ||
            w.subList(maxOf(0, i - 3), i).any { it in place.take(4) }
    }

    /** One of the user's own repositories, when its name stands next to the word "repo" or "GitHub". */
    fun namedRepo(prompt: String, repos: List<String>): String? {
        val w = words(prompt.replace(code, "\n"))
        fun beside(from: Int, to: Int) = w.indices.any { i ->
            val gap = if (i < from) from - i else i - to
            (i < from || i > to) && (gap <= 3 && w[i].startsWithAny(repoWords) || gap <= 1 && w[i].startsWithAny(gitHub))
        }
        return repos.filter { full ->
            val name = words(full.substringAfter('/'))
            name.isNotEmpty() && (0..w.size - name.size).any { w.subList(it, it + name.size) == name && beside(it, it + name.size - 1) }
        }.maxByOrNull { it.substringAfter('/').length }
    }
}
