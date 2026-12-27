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
    data class Code(val lang: String, val fileName: String?, val body: String) : Segment
    data class Table(val rows: List<List<String>>) : Segment

    /** A question with answers to tap. [Choice.query] is what gets sent. */
    data class Choices(val question: String, val choices: List<Choice>) : Segment
    data class Choice(val label: String, val query: String)

    private val fence = Regex("(?m)^[ \\t]*(`{3,})([\\w+#.-]*)[^\\n]*\\n([\\s\\S]*?)^[ \\t]*\\1[ \\t]*$")
    private val fileHeader =
        Regex("^\\s*(?://|#|--|;|<!--|/\\*+)?\\s*(?:FILE|FILENAME|PATH)\\s*:\\s*(.+?)\\s*(?:-->|\\*/)?\\s*$")
    private val inline = Regex(
        "\\*\\*(.+?)\\*\\*|`([^`\\n]+)`|\\[([^\\[\\]\\n]+)]\\((https?://[^\\s()]+(?:\\([^\\s()]*\\)[^\\s()]*)*)\\)|" +
            "(?<![*\\w])\\*([^*\\s](?:[^*\\n]*[^*\\s])?)\\*(?![*\\w])"
    )
    private val keyword = Regex(
        "\\b(?:fun|val|var|class|object|interface|import|package|return|if|else|for|while|when|null|true|false|" +
            "def|from|in|not|and|or|None|True|False|function|const|let|async|await|new|this|self|public|private|" +
            "static|void|int|try|catch|finally|except|with|as|is|export|default|extends|override)\\b"
    )

    fun parse(source: String): List<Segment> {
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
        "FollowUp|Questionnaire|Carousel|Image|TemplateWidget"
    private val attr = Regex("([A-Za-z_][\\w-]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
    private val choiceTag = Regex(
        "<(ElicitationsGroup|Elicitations)\\b($ATTRS)(?:/>|>([\\s\\S]*?)</\\1\\s*>)|<FollowUp\\b($ATTRS)(?:/>|>[\\s\\S]*?</FollowUp\\s*>)"
    )
    private val optionTag = Regex("<Elicitation\\b($ATTRS)/?>")
    private val pictureTag = Regex("<(Image|Carousel|TemplateWidget)\\b$ATTRS(?:/>|>[\\s\\S]*?</\\1\\s*>)")
    private val stepTag = Regex("<(Step|TimelineEvent)\\b($ATTRS)(?:/>|>([\\s\\S]*?)</\\1\\s*>)")
    private val stepsTag = Regex("<(Sequence|Steps|Timeline)\\b$ATTRS>([\\s\\S]*?)</\\1\\s*>")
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

    private fun addText(out: MutableList<Segment>, source: String) {
        val text = hide(source)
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
            val t = plain.joinToString("\n") { if (rule.matches(it)) "" else it }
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
            } else {
                plain.add(lines[i++])
            }
        }
        flush()
    }

    private fun cells(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split(Regex("(?<!\\\\)\\|")).map { show(it.trim().replace("\\|", "|")) }

    /** The answer as clean text to copy or share. Code and tables stay as they are. */
    fun readable(source: String): String {
        if (!hasTags(source)) return source
        val out = StringBuilder()
        var pos = 0
        fun add(text: String) {
            val buttons = choiceTag.replace(hide(text)) { m ->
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

    private fun toCode(lang: String, raw: String): Code {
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
            var pos = 0
            for (m in inline.findAll(content)) {
                sb.append(content, pos, m.range.first)
                val s = sb.length
                if (m.groupValues[1].isNotEmpty()) {
                    sb.append(m.groupValues[1].replace("`", ""))
                    sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                } else if (m.groupValues[3].isNotEmpty()) {
                    sb.append(m.groupValues[3].replace("**", ""))
                    sb.setSpan(URLSpan(m.groupValues[4]), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                } else if (m.groupValues[5].isNotEmpty()) {
                    sb.append(m.groupValues[5])
                    sb.setSpan(StyleSpan(Typeface.ITALIC), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                } else {
                    sb.append(m.groupValues[2])
                    if (android.os.Build.VERSION.SDK_INT >= 28) {
                        sb.setSpan(TypefaceSpan(mono), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    } else {
                        sb.setSpan(TypefaceSpan("monospace"), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    sb.setSpan(BackgroundColorSpan(codeBackground), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(RelativeSizeSpan(0.9f), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                pos = m.range.last + 1
            }
            sb.append(content, pos, content.length)
            if (heading) {
                sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val size = if (level == 1) 1.3f else if (level == 2) 1.2f else 1.1f
                sb.setSpan(RelativeSizeSpan(size), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            // Wrapped lines of a list item line up with its text, and nested items move in.
            val lead = if (quote) unit else indent / 2 * unit / 2
            val hang = if (bullet || number.isNotEmpty()) unit else 0
            if (lead + hang > 0) {
                sb.setSpan(LeadingMarginSpan.Standard(lead, lead + hang), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sb
    }

    fun highlight(code: String, accent: Int): CharSequence {
        val sb = SpannableStringBuilder(code)
        keyword.findAll(code).take(400).forEach {
            sb.setSpan(ForegroundColorSpan(accent), it.range.first, it.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }
}
