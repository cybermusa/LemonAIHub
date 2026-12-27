package com.lemonai.hub

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import java.util.Locale

/** The small part of Markdown that AI answers use: code blocks, headings, bullets, bold, inline code. */
object MarkdownText {

    sealed interface Segment
    data class Text(val text: String) : Segment
    data class Code(val lang: String, val fileName: String?, val body: String) : Segment

    private val fence = Regex("(?m)^[ \\t]*(`{3,})([\\w+#.-]*)[^\\n]*\\n([\\s\\S]*?)^[ \\t]*\\1[ \\t]*$")
    private val fileHeader =
        Regex("^\\s*(?://|#|--|;|<!--|/\\*+)?\\s*(?:FILE|FILENAME|PATH)\\s*:\\s*(.+?)\\s*(?:-->|\\*/)?\\s*$")
    private val inline = Regex("\\*\\*(.+?)\\*\\*|`([^`\\n]+)`")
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

    private fun addText(out: MutableList<Segment>, text: String) {
        val t = text.trim()
        if (t.isNotEmpty()) out.add(Text(t))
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

    fun style(text: String, codeBackground: Int, mono: Typeface): CharSequence {
        val sb = SpannableStringBuilder()
        text.lines().forEachIndexed { i, line ->
            if (i > 0) sb.append('\n')
            val start = sb.length
            val heading = line.startsWith("#") && line.trimStart('#').startsWith(" ")
            val content = when {
                heading -> line.trimStart('#').trim()
                line.startsWith("- ") || line.startsWith("* ") -> "•  " + line.drop(2)
                else -> line
            }
            var pos = 0
            for (m in inline.findAll(content)) {
                sb.append(content, pos, m.range.first)
                val s = sb.length
                if (m.groupValues[1].isNotEmpty()) {
                    sb.append(m.groupValues[1])
                    sb.setSpan(StyleSpan(Typeface.BOLD), s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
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
                sb.setSpan(RelativeSizeSpan(1.1f), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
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
