package com.lemonai.hub

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import java.util.Locale

/**
 * The part of Markdown that AI answers use: code blocks, tables, headings, lists, quotes, bold,
 * italic, links and inline code. Also understands the tags that Gemini puts into its answers
 * for buttons and steps, so that they never show up as code.
 */
object MarkdownText {

    sealed interface Segment
    data class Text(val text: String) : Segment
    data class Code(val lang: String, val fileName: String?, val body: String) : Segment {
        /** A prompt, an email or another text to copy, and no code. */
        val isWriting get() = lang == WRITING
    }
    data class Table(val rows: List<List<String>>) : Segment

    /** A question with answers to tap. [Choice.query] is what gets sent. */
    data class Choices(val question: String, val choices: List<Choice>) : Segment
    data class Choice(val label: String, val query: String)

    /** The AI asks back and waits. The answers have numbers, or boxes when [many] can be chosen. */
    data class Ask(val question: String, val options: List<String>, val many: Boolean) : Segment

    /** A file name the way it can stand in the text for a picture. */
    fun nameIn(name: String) = name.replace(Regex("[\\[\\]()\"\\n<>]"), " ").replace(Regex("\\s+"), " ").trim()

    /** [id] is a file of [Pictures], and of [Videos] if it is a [video]. The size is the one on the AI's page. */
    data class Picture(val id: String, val alt: String, val width: Int, val height: Int, val video: Boolean = false)
    data class Gallery(val pictures: List<Picture>) : Segment
    data class Row(val picture: Picture, val body: List<Segment>) : Segment
    data class Form(val fields: List<Field>, val button: String) : Segment
    data class Field(val kind: Kind, val label: String, val hint: String, val options: List<String>, val chosen: Set<Int>)
    enum class Kind { ONE, MANY, TEXT }
    data object Divider : Segment

    /** A part of the answer that only works on the AI's own page, such as a small app. */
    data object Elsewhere : Segment

    /** An app or a document that the AI made. It opens on the AI's page. */
    data class App(val title: String) : Segment

    /** The browser of the AI's own computer, or a page that it shows there. [url] can be empty or only a name such as "example.com". */
    data class Browser(val title: String, val url: String) : Segment

    /** A file that the AI made. [id] is its number in [Files], or empty when the app does not have it yet. */
    data class Attachment(val name: String, val id: String) : Segment

    const val WRITING = "writing"
    private val fence = Regex("(?m)^[ \\t]*(`{3,})([\\w+#.-]*)[^\\n]*\\n([\\s\\S]*?)^[ \\t]*\\1[ \\t]*$")
    private val fileHeader =
        Regex("^\\s*(?://|#|--|;|<!--|/\\*+)?\\s*(?:FILE|FILENAME|PATH)\\s*:\\s*(.+?)\\s*(?:-->|\\*/)?\\s*$")
    private val inline = Regex(
        "\\*\\*(.+?)\\*\\*|`([^`\\n]+)`|\\[([^\\[\\]\\n]+)]\\((https?://[^\\s()]+(?:\\([^\\s()]*\\)[^\\s()]*)*)\\)|" +
            "(?<![*\\w])\\*([^*\\s](?:[^*\\n]*[^*\\s])?)\\*(?![*\\w])|~~(.+?)~~|" +
            // An address without a name.
            "(?<![\\w/\"'=]|]\\()(https?://[^\\s<>\"'`*|]*[\\w/=#&%+-])"
    )
    private val keyword = Regex(
        "\\b(?:fun|val|var|class|object|interface|import|package|return|if|else|for|while|when|null|true|false|" +
            "def|from|in|not|and|or|None|True|False|function|const|let|async|await|new|this|self|public|private|" +
            "static|void|int|try|catch|finally|except|with|as|is|export|default|extends|override)\\b"
    )

    fun parse(text: String): List<Segment> {
        val source = Crew.readable(text)
        val out = mutableListOf<Segment>()
        var pos = 0
        for (m in fence.findAll(source)) {
            addText(out, source.substring(pos, m.range.first))
            out.add(toCode(m.groupValues[2].lowercase(Locale.US), m.groupValues[3]))
            pos = m.range.last + 1
        }
        addText(out, source.substring(pos))
        return out
    }

    // Gemini's tags. An attribute value may hold any character, even ">".
    private const val ATTRS = "(?:[^<>\"']|\"[^\"]*\"|'[^']*')*?"
    private const val KNOWN = "lmdx|Sequence|Steps|Step|Timeline|TimelineEvent|ElicitationsGroup|Elicitations|Elicitation|" +
        "FollowUp|Questionnaire|Carousel|Image|TemplateWidget|LimeRow|LimeAsk|LimeForm|LimeField|LimeOption|LimeFrame|LimeApp|LimeFile|LimeBrowser"
    private val attr = Regex("([A-Za-z_][\\w-]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
    private val choiceTag = Regex(
        "<(ElicitationsGroup|Elicitations)\\b($ATTRS)(?:/>|>([\\s\\S]*?)</\\1\\s*>)|<FollowUp\\b($ATTRS)(?:/>|>[\\s\\S]*?</FollowUp\\s*>)"
    )
    private val optionTag = Regex("<Elicitation\\b($ATTRS)/?>")
    private val pictureTag = Regex("<(Image|Carousel|TemplateWidget)\\b$ATTRS(?:/>|>[\\s\\S]*?</\\1\\s*>)")
    private val stepTag = Regex("<(Step|TimelineEvent)\\b($ATTRS)(?:/>|>([\\s\\S]*?)</\\1\\s*>)")
    private val stepsTag = Regex("<(Sequence|Steps|Timeline)\\b$ATTRS>([\\s\\S]*?)</\\1\\s*>")
    private val ownTag = Regex("<LimeRow>\\n([\\s\\S]*?)\\n</LimeRow>|<LimeForm\\b($ATTRS)>([\\s\\S]*?)</LimeForm>|<LimeFrame/>|<LimeAsk\\b($ATTRS)>([\\s\\S]*?)</LimeAsk>|<LimeApp\\b($ATTRS)/>|<LimeFile\\b($ATTRS)/>|<LimeBrowser\\b($ATTRS)/>")
    private val appTag = Regex("<LimeApp\\b($ATTRS)/>")
    /** Older versions wrote the name of an app as a heading over an empty frame. */
    private val namedFrame = Regex("(?m)^#{1,6} ([^\\n]{2,140})\\n+<LimeFrame/>")
    /** Older versions took the user's own answer with its two buttons for a question. */
    private val answered = Regex("^(?:you )?responded to \\d+ question", RegexOption.IGNORE_CASE)
    private val fieldTag = Regex("<LimeField\\b($ATTRS)>([\\s\\S]*?)</LimeField>")
    private val formOption = Regex("<LimeOption\\b($ATTRS)/>")
    private val picture = Regex("!\\[([^\\]\\n]*)]\\((pic|vid):([0-9a-f]{40}|)(?: \"(\\d+)x(\\d+)\")?\\)")
    private val anyTag = Regex("</?(?:$KNOWN)\\b$ATTRS/?>")
    private val rule = Regex("^\\s*(?:-{3,}|\\*{3,}|_{3,})\\s*$")
    private val tableLine = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(?:\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

    fun hasTags(text: String): Boolean = '<' in text && anyTag.containsMatchIn(hide(fence.replace(text, "")))

    private fun attributes(tag: String): Map<String, String> = attr.findAll(tag).associate { m ->
        val raw = m.groupValues[2].ifEmpty { m.groupValues[3] }
        m.groupValues[1].lowercase(Locale.US) to raw.replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").trim()
    }

    private fun toChoice(tag: String): Choice? {
        val a = attributes(tag)
        val label = a["label"].orEmpty().ifEmpty { a["query"].orEmpty() }
        return if (label.isEmpty()) null else Choice(label, a["query"].orEmpty().ifEmpty { label })
    }

    private fun withoutTags(text: String): String {
        if ('<' !in text) return text
        val steps = stepsTag.replace(text) { group ->
            var no = 0
            stepTag.findAll(group.groupValues[2]).joinToString("\n\n", "\n\n", "\n\n") { m ->
                val a = attributes(m.groupValues[2])
                val lead = a["time"]?.let { "- **$it:**" } ?: "${++no}."
                val title = a["title"].orEmpty().let { if (it.isEmpty()) "" else if (a["time"] != null) " $it" else " **$it**" }
                val sub = a["subtitle"].orEmpty().let { if (it.isEmpty()) "" else " $it" }
                (lead + title + sub + "\n" + m.groupValues[3].trim()).trim()
            }
        }
        return anyTag.replace(pictureTag.replace(steps, ""), "").replace(Regex("\n{3,}"), "\n\n")
    }

    /** Tags inside `inline code` are meant to be read, so their "<" is hidden from the tag search. */
    private val inlineCode = Regex("`[^`\\n]+`")
    private fun hide(text: String) = if ('<' !in text) text else inlineCode.replace(text) { it.value.replace('<', HIDDEN) }
    private fun show(text: String) = text.replace(HIDDEN, '<')
    private const val HIDDEN = '\u0002'

    private fun toPicture(m: MatchResult) =
        Picture(m.groupValues[3], m.groupValues[1].trim(), m.groupValues[4].toIntOrNull() ?: 0, m.groupValues[5].toIntOrNull() ?: 0, m.groupValues[2] == "vid")

    private fun toAsk(m: MatchResult): Ask {
        val a = attributes(m.groupValues[4])
        return Ask(a["question"].orEmpty(), formOption.findAll(m.groupValues[5]).map { attributes(it.groupValues[1])["label"].orEmpty() }.toList(), a["many"] == "1")
    }

    private fun toForm(tag: String, body: String): Form {
        val fields = fieldTag.findAll(body).map { f ->
            val a = attributes(f.groupValues[1])
            val options = formOption.findAll(f.groupValues[2]).map { attributes(it.groupValues[1]) }.toList()
            val kind = when (a["kind"]) { "one" -> Kind.ONE; "many" -> Kind.MANY; else -> Kind.TEXT }
            Field(kind, a["label"].orEmpty(), a["hint"].orEmpty(), options.map { it["label"].orEmpty() }, options.indices.filter { options[it]["on"] == "1" }.toSet())
        }.toList()
        return Form(fields, attributes(tag)["button"].orEmpty())
    }

    private fun addText(out: MutableList<Segment>, source: String) {
        val text = namedFrame.replace(hide(source)) { "<LimeApp title=\"${it.groupValues[1].replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;").replace("*", "")}\"/>" }
        var pos = 0
        for (m in ownTag.findAll(text)) {
            addWithChoices(out, text.substring(pos, m.range.first))
            pos = m.range.last + 1
            if (m.value.startsWith("<LimeForm")) toForm(m.groupValues[2], m.groupValues[3]).let { if (it.fields.isNotEmpty()) out.add(it) }
            else if (m.value.startsWith("<LimeAsk")) toAsk(m).let { if (it.options.isNotEmpty() && !answered.containsMatchIn(it.question)) out.add(it) }
            else if (m.value.startsWith("<LimeApp")) out.add(App(attributes(m.groupValues[6])["title"].orEmpty()))
            else if (m.value.startsWith("<LimeFile")) attributes(m.groupValues[7]).let { a -> out.add(Attachment(a["name"].orEmpty(), a["id"].orEmpty())) }
            else if (m.value.startsWith("<LimeBrowser")) attributes(m.groupValues[8]).let { a -> out.add(Browser(a["title"].orEmpty(), a["url"].orEmpty())) }
            // The empty frame after an app is its preview.
            else if (m.value.startsWith("<LimeFrame")) { if (out.lastOrNull() != Elsewhere && out.lastOrNull() !is App) out.add(Elsewhere) }
            else {
                val image = picture.find(m.groupValues[1])
                val body = parse(show(if (image == null) m.groupValues[1] else m.groupValues[1].removeRange(image.range)))
                if (image == null) out.addAll(body) else out.add(Row(toPicture(image), body))
            }
        }
        addWithChoices(out, text.substring(pos))
    }

    private fun addWithChoices(out: MutableList<Segment>, text: String) {
        var pos = 0
        for (m in choiceTag.findAll(text)) {
            val group = m.groupValues[1].isNotEmpty()
            val choices = if (group) optionTag.findAll(m.groupValues[3]).mapNotNull { toChoice(it.groupValues[1]) }.toList()
            else listOfNotNull(toChoice(m.groupValues[4]))
            addPlain(out, text.substring(pos, m.range.first))
            pos = m.range.last + 1
            val question = if (group) attributes(m.groupValues[2]).let { it["message"] ?: it["title"] ?: it["question"] }.orEmpty() else ""
            val last = out.lastOrNull()
            // Single suggestions that follow each other become one list.
            if (!group && last is Choices && choices.isNotEmpty()) out[out.size - 1] = last.copy(choices = last.choices + choices)
            else if (choices.isNotEmpty()) out.add(Choices(question, choices))
            else if (question.isNotEmpty()) out.add(Text(question))
        }
        addPlain(out, text.substring(pos))
    }

    private fun addPlain(out: MutableList<Segment>, text: String) {
        val lines = withoutTags(text).lines()
        val plain = mutableListOf<String>()
        fun flush() {
            val t = plain.joinToString("\n")
                .replace(Regex("\\n(?:[ \\t]*\\n){2,}"), "\n\n").trim('\n', ' ', '\t', '\r')
            if (t.isNotEmpty()) out.add(Text(show(t)))
            plain.clear()
        }
        var i = 0
        while (i < lines.size) {
            if ('|' in lines[i] && i + 1 < lines.size && '|' in lines[i + 1] && tableLine.matches(lines[i + 1])) {
                flush()
                val rows = mutableListOf(cells(lines[i]))
                i += 2
                while (i < lines.size && '|' in lines[i] && lines[i].isNotBlank()) rows.add(cells(lines[i++]))
                val width = rows.maxOf { it.size }
                out.add(Table(rows.map { it + List(width - it.size) { "" } }))
            } else if (rule.matches(lines[i])) {
                flush()
                if (out.isNotEmpty() && out.last() != Divider) out.add(Divider)
                i++
            } else if (picture.containsMatchIn(lines[i])) {
                val found = picture.findAll(lines[i]).toList()
                val words = picture.replace(lines[i], "").trim()
                if (words.any { it.isLetterOrDigit() }) plain.add(words)
                flush()
                val last = out.lastOrNull()
                val added = found.map(::toPicture)
                if (last is Gallery && words.isEmpty()) out[out.size - 1] = Gallery(last.pictures + added) else out.add(Gallery(added))
                i++
            } else {
                plain.add(lines[i++])
            }
        }
        flush()
    }

    private fun cells(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split(Regex("(?<!\\\\)\\|"))
            .map { show(picture.replace(it, "$1").trim().replace("\\|", "|")) }

    /** The answer as clean text to copy or share. Code and tables stay as they are. */
    fun readable(text: String): String {
        val source = Crew.readable(text)
        if (!hasTags(source) && !picture.containsMatchIn(source)) return source
        val out = StringBuilder()
        var pos = 0
        fun add(text: String) {
            val forms = ownTag.replace(picture.replace(hide(text)) { if (it.groupValues[1].isBlank()) "" else "(${it.groupValues[1]})" }) { m ->
                if (m.value.startsWith("<LimeAsk")) toAsk(m).let { q -> "\n\n${q.question}\n${q.options.mapIndexed { i, o -> "${i + 1}. $o" }.joinToString("\n")}" }
                else if (m.value.startsWith("<LimeApp")) attributes(m.groupValues[6])["title"].orEmpty()
                else if (m.value.startsWith("<LimeFile")) attributes(m.groupValues[7])["name"].orEmpty()
                else if (m.value.startsWith("<LimeBrowser")) attributes(m.groupValues[8]).let { a -> listOf(a["title"].orEmpty(), a["url"].orEmpty().takeIf { it.startsWith("http") }.orEmpty()).filter { it.isNotEmpty() }.joinToString(": ") }
                else if (!m.value.startsWith("<LimeForm")) m.value
                else toForm(m.groupValues[2], m.groupValues[3]).fields.joinToString("\n\n", "\n\n", "\n\n") { f ->
                    (listOf(f.label) + f.options.map { "- $it" }).filter { it.isNotEmpty() }.joinToString("\n")
                }
            }
            val buttons = choiceTag.replace(forms) { m ->
                val parts = mutableListOf<Segment>()
                addText(parts, m.value)
                parts.joinToString("\n\n", "\n\n", "\n\n") { p ->
                    if (p is Choices) (listOf(p.question) + p.choices.map { "- ${it.label}" }).filter { it.isNotEmpty() }.joinToString("\n")
                    else (p as? Text)?.text.orEmpty()
                }
            }
            out.append(show(withoutTags(buttons)))
        }
        for (m in fence.findAll(source)) {
            add(source.substring(pos, m.range.first))
            out.append(m.value)
            pos = m.range.last + 1
        }
        add(source.substring(pos))
        return out.toString().trim()
    }

    /**
     * The saved Gemini answer has its own tags where the page shows pictures. This puts the pictures
     * of the page, [shown], back in their places.
     */
    fun withPictures(saved: String, shown: String): String {
        val groups = mutableListOf<MutableList<String>>()
        var end = -1
        for (m in picture.findAll(shown)) {
            if (end >= 0 && shown.substring(end, m.range.first).isBlank()) groups.last() += m.value else groups += mutableListOf(m.value)
            end = m.range.last + 1
        }
        if (groups.isEmpty()) return saved
        val left = groups.toMutableList()
        val text = pictureTag.replace(saved) { if (left.isEmpty()) "" else left.removeAt(0).joinToString("\n\n", "\n\n", "\n\n") }
        return (text + left.joinToString("") { "\n\n" + it.joinToString("\n\n") }).trim()
    }

    private val fileTag = Regex("<LimeFile\\b($ATTRS)/>")

    fun withoutApps(text: String) = fileTag.replace(appTag.replace(text, ""), "")

    /** The saved Gemini answer only knows that there are apps, and the page, [shown], knows their names. */
    fun withApps(saved: String, shown: String): String {
        val left = appTag.findAll(shown).map { it.value }.toMutableList()
        val text = appTag.replace(saved) { left.removeFirstOrNull() ?: it.value }
        val files = fileTag.findAll(shown).map { it.value }.filter { it !in text }.joinToString("") { "\n\n$it" }
        return (left.joinToString("") { "$it\n\n" } + text + files).trim()
    }

    private val whole = Regex("<LimeRow>[\\s\\S]*?</LimeRow>|<LimeForm\\b[\\s\\S]*?</LimeForm>|<LimeAsk\\b[\\s\\S]*?</LimeAsk>|<Elicitations>[\\s\\S]*?</Elicitations>|<LimeFrame/>|<LimeApp\\b[^\\n]*?/>|<LimeFile\\b[^\\n]*?/>|<LimeBrowser\\b[^\\n]*?/>|!?\\[[^\\]\\n]*]\\([^)\\n]*\\)")

    /**
     * The beginning of an answer that is still being written: about [length] characters, but never
     * half a picture, link or form. Returns how far it goes, and the text to show.
     */
    fun upTo(text: String, length: Int): Pair<Int, String> {
        if (length >= text.length) return text.length to closed(text)
        val cut = whole.findAll(text).takeWhile { it.range.first < length }.lastOrNull()?.takeIf { it.range.last >= length }
        val end = if (cut == null) length else cut.range.last + 1
        return end to closed(text.take(end))
    }

    private val fenceLine = Regex("(?m)^[ \\t]*(`{3,})")

    /** Code and bold text whose end is not there yet look like code and bold text already. */
    private fun closed(text: String): String {
        var open = ""
        for (m in fenceLine.findAll(text)) open = if (open.isEmpty()) m.groupValues[1] else if (m.groupValues[1] == open) "" else open
        if (open.isNotEmpty()) return if ('\n' in text.substringAfterLast(open)) "$text\n$open" else text.substringBeforeLast(open)
        val line = text.substringAfterLast('\n')
        return if (Regex("\\*\\*").findAll(line).count() % 2 == 1 && text.split("```").size % 2 == 1) {
            if (line.endsWith("**")) text.dropLast(2) else "$text**"
        } else text
    }

    private fun toCode(lang: String, raw: String): Code {
        if (lang == WRITING) return Code(lang, null, raw.trim())
        val lines = raw.trimEnd().lines()
        // The header is asked for on the first line, but a shebang or doctype may come before it.
        val at = lines.take(3).indexOfFirst { fileHeader.matches(it) }
        if (at < 0) return Code(lang, null, lines.joinToString("\n"))
        val name = fileHeader.find(lines[at])!!.groupValues[1].trim('`', '"', '\'', ' ')
        val body = lines.filterIndexed { i, _ -> i != at }.joinToString("\n").trimStart('\n')
        return Code(lang, name.ifBlank { null }, body)
    }

    /** [unit] is the width in pixels of one step to the right in a list. */
    fun style(text: String, codeBackground: Int, mono: Typeface, unit: Int = 0): CharSequence {
        val sb = SpannableStringBuilder()
        text.lines().forEachIndexed { i, line ->
            if (i > 0) sb.append('\n')
            val start = sb.length
            val trimmed = line.trimStart()
            val indent = line.length - trimmed.length
            val level = trimmed.takeWhile { it == '#' }.length
            val heading = level in 1..6 && trimmed.drop(level).startsWith(" ")
            val quote = trimmed.startsWith("> ")
            val bullet = trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ")
            val number = Regex("^\\d{1,3}[.)] ").find(trimmed)?.value.orEmpty()
            val content = when {
                heading -> trimmed.drop(level).trim().removeSurrounding("**")
                quote -> trimmed.drop(2)
                bullet -> (if (indent >= 2) "◦  " else "•  ") + trimmed.drop(2).trimStart()
                number.isNotEmpty() -> trimmed
                else -> line
            }
            addInline(sb, content, codeBackground, mono)
            if (heading) {
                sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val size = if (level == 1) 1.3f else if (level == 2) 1.2f else 1.1f
                sb.setSpan(RelativeSizeSpan(size), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            // Wrapped lines of a list item line up with its text, and nested items move in.
            val lead = indent / 2 * unit / 2
            val hang = if (bullet || number.isNotEmpty()) unit else 0
            if (quote) {
                sb.setSpan(QuoteBar(unit), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else if (lead + hang > 0) {
                sb.setSpan(LeadingMarginSpan.Standard(lead, lead + hang), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sb
    }

    /** The line beside a quote. */
    private class QuoteBar(private val unit: Int) : LeadingMarginSpan {
        override fun getLeadingMargin(first: Boolean) = unit

        override fun drawLeadingMargin(
            c: android.graphics.Canvas, p: android.graphics.Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
            text: CharSequence, start: Int, end: Int, first: Boolean, layout: android.text.Layout
        ) {
            val alpha = p.alpha
            p.alpha = alpha / 4
            val at = x + dir * unit / 8f
            c.drawRect(at, top.toFloat(), at + dir * unit / 6f, bottom.toFloat(), p)
            p.alpha = alpha
        }
    }

    private fun addInline(sb: SpannableStringBuilder, content: String, codeBackground: Int, mono: Typeface) {
        var pos = 0
        for (m in inline.findAll(content)) {
            sb.append(content, pos, m.range.first)
            val s = sb.length
            val (bold, code, label, url, italic) = m.destructured
            fun mark(span: Any) = sb.setSpan(span, s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            when {
                bold.isNotEmpty() -> { addInline(sb, bold, codeBackground, mono); mark(StyleSpan(Typeface.BOLD)) }
                m.groupValues[7].isNotEmpty() -> { sb.append(m.groupValues[7]); mark(URLSpan(m.groupValues[7])) }
                label.isNotEmpty() -> { sb.append(label.replace("**", "")); mark(URLSpan(url)) }
                italic.isNotEmpty() -> { addInline(sb, italic, codeBackground, mono); mark(StyleSpan(Typeface.ITALIC)) }
                code.isNotEmpty() -> {
                    sb.append(code)
                    mark(if (android.os.Build.VERSION.SDK_INT >= 28) TypefaceSpan(mono) else TypefaceSpan("monospace"))
                    mark(BackgroundColorSpan(codeBackground))
                    mark(RelativeSizeSpan(0.9f))
                }
                else -> { addInline(sb, m.groupValues[6], codeBackground, mono); mark(android.text.style.StrikethroughSpan()) }
            }
            pos = m.range.last + 1
        }
        sb.append(content, pos, content.length)
    }

    fun highlight(code: String, accent: Int): CharSequence {
        val sb = SpannableStringBuilder(code)
        keyword.findAll(code).take(400).forEach {
            sb.setSpan(ForegroundColorSpan(accent), it.range.first, it.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }
}
