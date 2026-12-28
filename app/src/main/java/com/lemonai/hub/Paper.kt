package com.lemonai.hub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import androidx.core.content.res.ResourcesCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes an answer as a PDF or Word document, with its headings, lists, tables, code and pictures. */
object Paper {
    sealed interface Block
    data class Words(val markdown: String) : Block
    data class Code(val text: String) : Block
    data class Table(val rows: List<List<String>>) : Block
    data class Image(val file: File) : Block
    data object Line : Block

    fun blocks(context: Context, text: String): List<Block> = MarkdownText.parse(text).flatMap { of(context, it) }

    private fun of(context: Context, s: MarkdownText.Segment): List<Block> = when (s) {
        is MarkdownText.Text -> words(s.text)
        is MarkdownText.Code -> if (s.lang == MarkdownText.WRITING) words(s.body) else words(s.fileName?.let { "**$it**" }.orEmpty()) + Code(s.body)
        is MarkdownText.Table -> listOf(Table(s.rows))
        is MarkdownText.Gallery -> s.pictures.flatMap { picture(context, it) }
        is MarkdownText.Row -> picture(context, s.picture) + s.body.flatMap { of(context, it) }
        is MarkdownText.Ask -> words("**${s.question}**\n" + s.options.joinToString("\n") { "- $it" })
        is MarkdownText.Choices -> words("**${s.question}**\n" + s.choices.joinToString("\n") { "- ${it.label}" })
        is MarkdownText.Form -> words(s.fields.joinToString("\n\n") { f -> (listOf("**${f.label}**") + f.options.map { "- $it" }).joinToString("\n") })
        is MarkdownText.App -> words("**${s.title}**")
        is MarkdownText.Browser -> words(listOf("**${s.title}**", s.url).joinToString("\n"))
        is MarkdownText.Attachment -> words("**${s.name}**")
        is MarkdownText.Divider -> listOf(Line)
        is MarkdownText.Elsewhere -> emptyList()
    }

    private fun words(text: String) = text.trim('\n').let { if (it.isBlank() || it.trim() == "****") emptyList() else listOf(Words(it)) }

    private fun picture(context: Context, p: MarkdownText.Picture): List<Block> {
        val file = if (p.video) null else Pictures.file(context, p.id)
        return if (file != null) listOf(Image(file)) else words(p.alt)
    }

    /** Not bigger than paper needs. */
    private fun read(file: File): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        o.inSampleSize = 1
        while (maxOf(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= 1600) o.inSampleSize *= 2
        o.inJustDecodeBounds = false
        BitmapFactory.decodeFile(file.path, o)?.let { Pictures.upright(it) { android.media.ExifInterface(file.path) } }
    } catch (_: OutOfMemoryError) {
        null
    } catch (_: java.io.IOException) {
        null
    }

    // ---------------------------------------------------------------- PDF

    /** The points of an A4 page. Text is laid out four times as big, so that rounding does not show. */
    private const val WIDE = 595
    private const val HIGH = 842
    private const val EDGE = 52
    private const val FINE = 4
    private const val INK = 0xFF1A1A18.toInt()
    private const val SOFT = 0xFFF3F3F0.toInt()
    private const val EDGES = 0xFFD9D9D4.toInt()
    private const val BLUE = 0xFF2F6FDE.toInt()

    fun pdf(context: Context, blocks: List<Block>, out: OutputStream) {
        val doc = PdfDocument()
        try {
            var page: PdfDocument.Page? = null
            var number = 0
            draw(context, blocks, next = {
                page?.let(doc::finishPage)
                doc.startPage(PdfDocument.PageInfo.Builder(WIDE, HIGH, ++number).create()).also { page = it }.canvas
            })
            page?.let(doc::finishPage)
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    /** Draws on one page after the other. [next] gives a new one. */
    fun draw(context: Context, blocks: List<Block>, next: () -> Canvas) {
        val width = (WIDE - 2 * EDGE) * FINE
        val height = (HIGH - 2 * EDGE) * FINE
        val sans = ResourcesCompat.getFont(context, R.font.geist) ?: Typeface.DEFAULT
        val mono = ResourcesCompat.getFont(context, R.font.geist_mono) ?: Typeface.MONOSPACE
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = sans
            color = INK
            linkColor = BLUE
            textSize = 11.5f * FINE
        }
        val small = TextPaint(paint).apply { textSize = 10f * FINE }
        val code = TextPaint(paint).apply { typeface = mono; textSize = 9f * FINE }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        fun fresh() = next().apply {
            scale(1f / FINE, 1f / FINE)
            translate(EDGE.toFloat() * FINE, EDGE.toFloat() * FINE)
        }
        var canvas = fresh()
        var y = 0
        fun turn() {
            canvas = fresh()
            y = 0
        }
        fun layout(text: CharSequence, p: TextPaint, w: Int) =
            StaticLayout.Builder.obtain(text, 0, text.length, p, maxOf(w, 1)).setLineSpacing(0f, 1.3f).build()

        /** Text that is longer than the page goes on at the next one. */
        fun flow(l: StaticLayout, x: Int, back: Int?) {
            var line = 0
            while (line < l.lineCount) {
                val top = l.getLineTop(line)
                var end = line
                while (end < l.lineCount && y + l.getLineBottom(end) - top <= height) end++
                if (end == line) {
                    if (y > 0) {
                        turn()
                        continue
                    }
                    end++
                }
                val part = l.getLineBottom(end - 1) - top
                if (back != null) {
                    fill.color = back
                    canvas.drawRect(0f, y - 4f * FINE, width.toFloat(), y + part + 4f * FINE, fill)
                }
                canvas.save()
                canvas.translate(x.toFloat(), (y - top).toFloat())
                canvas.clipRect(-x.toFloat(), top.toFloat(), width.toFloat(), (top + part).toFloat())
                l.draw(canvas)
                canvas.restore()
                y += part
                line = end
                if (line < l.lineCount) turn()
            }
        }
        for (b in blocks) when (b) {
            is Words -> {
                flow(layout(MarkdownText.style(b.markdown, SOFT, mono, 14 * FINE), paint, width), 0, null)
                y += 6 * FINE
            }
            is Code -> {
                y += 8 * FINE
                if (y > height - 40 * FINE) turn()
                flow(layout(b.text, code, width - 20 * FINE), 10 * FINE, SOFT)
                y += 14 * FINE
            }
            is Table -> {
                y += 4 * FINE
                val columns = b.rows.maxOfOrNull { it.size } ?: 0
                if (columns > 0) {
                    val wide = widths(b.rows, columns, width)
                    val pad = 6 * FINE
                    for ((i, row) in b.rows.withIndex()) {
                        val cells = (0 until columns).map { c ->
                            val text = row.getOrNull(c).orEmpty().replace(Regex("(?i)<br\\s*/?>"), "\n")
                            layout(MarkdownText.style(if (i == 0 && text.isNotBlank() && "**" !in text) "**$text**" else text, SOFT, mono, 0), small, wide[c] - 2 * pad)
                        }
                        // A single row higher than a page is cut, which no real table has.
                        val high = minOf(cells.maxOf { it.height } + 2 * pad, height)
                        if (y + high > height) turn()
                        var x = 0
                        cells.forEachIndexed { c, l ->
                            if (i == 0) {
                                fill.color = SOFT
                                canvas.drawRect(x.toFloat(), y.toFloat(), (x + wide[c]).toFloat(), (y + high).toFloat(), fill)
                            }
                            fill.color = EDGES
                            fill.style = Paint.Style.STROKE
                            fill.strokeWidth = 0.7f * FINE
                            canvas.drawRect(x.toFloat(), y.toFloat(), (x + wide[c]).toFloat(), (y + high).toFloat(), fill)
                            fill.style = Paint.Style.FILL
                            canvas.save()
                            canvas.translate((x + pad).toFloat(), (y + pad).toFloat())
                            canvas.clipRect(0, 0, wide[c] - 2 * pad, high - 2 * pad)
                            l.draw(canvas)
                            canvas.restore()
                            x += wide[c]
                        }
                        y += high
                    }
                }
                y += 10 * FINE
            }
            is Image -> read(b.file)?.let { bitmap ->
                y += 4 * FINE
                // One and a half pixels for each point look sharp. Small pictures do not get blown up.
                val scale = minOf(width / bitmap.width.toFloat(), height * 0.7f / bitmap.height, FINE / 1.5f)
                val w = bitmap.width * scale
                val h = bitmap.height * scale
                if (y + h > height) turn()
                canvas.drawBitmap(bitmap, null, RectF(0f, y.toFloat(), w, y + h), Paint(Paint.FILTER_BITMAP_FLAG))
                y += h.toInt() + 10 * FINE
            }
            is Line -> {
                y += 6 * FINE
                if (y > height) turn()
                fill.color = EDGES
                canvas.drawRect(0f, y.toFloat(), width.toFloat(), y + 0.7f * FINE, fill)
                y += 10 * FINE
            }
        }
    }

    /** Columns with more text get more room, but every one enough for its longest word. */
    private fun widths(rows: List<List<String>>, columns: Int, width: Int): List<Int> {
        val cells = (0 until columns).map { c -> rows.map { it.getOrNull(c).orEmpty() } }
        val least = cells.map { c -> c.maxOf { cell -> cell.split(' ', '\n').maxOf { it.length } }.coerceIn(3, 24) + 3 }
        val more = cells.mapIndexed { i, c -> (c.maxOf { it.length }.coerceAtMost(60) - least[i]).coerceAtLeast(0) }
        val free = (LETTERS - least.sum()).coerceAtLeast(0)
        val part = if (more.sum() > free) free.toFloat() / more.sum() else 1f
        val need = least.zip(more) { a, b -> a + b * part }
        return need.map { (width * it / need.sum()).toInt() }
    }

    /** So many letters of a table are about as wide as the page. */
    private const val LETTERS = 82

    // ---------------------------------------------------------------- Word

    fun word(context: Context, blocks: List<Block>, out: OutputStream) {
        val body = StringBuilder()
        val media = mutableListOf<Pair<String, ByteArray>>()
        val links = mutableListOf<String>()
        for (b in blocks) when (b) {
            is Words -> b.markdown.lines().forEach { body.append(paragraph(it, links)) }
            is Code -> body.append("<w:p><w:pPr><w:pStyle w:val=\"Code\"/></w:pPr><w:r>")
                .append(b.text.lines().joinToString("<w:br/>") { "<w:t xml:space=\"preserve\">${safe(it)}</w:t>" }).append("</w:r></w:p>")
            is Table -> body.append(table(b, links))
            is Image -> read(b.file)?.let { bitmap ->
                val bytes = ByteArrayOutputStream()
                val png = bitmap.hasAlpha()
                bitmap.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, bytes)
                media += "image${media.size + 1}.${if (png) "png" else "jpeg"}" to bytes.toByteArray()
                body.append(image(media.size, bitmap.width, bitmap.height))
            }
            is Line -> body.append("<w:p><w:pPr><w:pBdr><w:bottom w:val=\"single\" w:sz=\"4\" w:space=\"1\" w:color=\"D9D9D4\"/></w:pBdr></w:pPr></w:p>")
        }
        val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val rels = "http://schemas.openxmlformats.org/package/2006/relationships"
        val head = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
        ZipOutputStream(out).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            fun put(name: String, text: String) = put(name, (head + text).toByteArray())
            put(
                "[Content_Types].xml", "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                    "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                    "<Default Extension=\"png\" ContentType=\"image/png\"/><Default Extension=\"jpeg\" ContentType=\"image/jpeg\"/>" +
                    "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
                    "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/></Types>"
            )
            put("_rels/.rels", "<Relationships xmlns=\"$rels\"><Relationship Id=\"rId1\" Type=\"$office/officeDocument\" Target=\"word/document.xml\"/></Relationships>")
            put(
                "word/_rels/document.xml.rels", "<Relationships xmlns=\"$rels\"><Relationship Id=\"styles\" Type=\"$office/styles\" Target=\"styles.xml\"/>" +
                    media.indices.joinToString("") { "<Relationship Id=\"image${it + 1}\" Type=\"$office/image\" Target=\"media/${media[it].first}\"/>" } +
                    links.indices.joinToString("") { "<Relationship Id=\"link$it\" Type=\"$office/hyperlink\" Target=\"${safe(links[it])}\" TargetMode=\"External\"/>" } + "</Relationships>"
            )
            put("word/styles.xml", STYLES)
            put(
                "word/document.xml", "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"$office\" " +
                    "xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" " +
                    "xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><w:body>$body<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>" +
                    "<w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>"
            )
            media.forEach { (name, bytes) -> put("word/media/$name", bytes) }
        }
    }

    /** XML knows no control characters, not even written as numbers. */
    private fun safe(text: String) = text.filter { it == '\t' || it >= ' ' && it != '\uFFFE' && it != '\uFFFF' && !it.isSurrogate() || it.isSurrogate() && paired(text) }
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun paired(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            if (text[i].isLowSurrogate() || text[i].isHighSurrogate() && text.getOrNull(i + 1)?.isLowSurrogate() != true) return false
            i += if (text[i].isHighSurrogate()) 2 else 1
        }
        return true
    }

    private fun paragraph(line: String, links: MutableList<String>, small: Boolean = false): String {
        val plain = line.trimStart()
        val level = plain.takeWhile { it == '#' }.length
        val heading = level in 1..6 && plain.drop(level).startsWith(" ")
        val item = Regex("^([-*+]|\\d{1,3}[.)]) ").find(plain)?.value.orEmpty()
        val properties = when {
            heading -> "<w:pStyle w:val=\"Heading${minOf(level, 3)}\"/>"
            plain.startsWith("> ") -> "<w:pStyle w:val=\"Quote\"/>"
            item.isNotEmpty() -> ((line.length - plain.length) / 2 * 283 + 397).let { "<w:tabs><w:tab w:val=\"left\" w:pos=\"$it\"/></w:tabs><w:ind w:left=\"$it\" w:hanging=\"397\"/>" }
            small -> "<w:spacing w:after=\"40\"/>"
            else -> ""
        }
        val sign = if (item.isEmpty()) "" else "<w:r><w:t>${if (item[0].isDigit()) item.trim() else "•"}</w:t><w:tab/></w:r>"
        val rest = when {
            heading -> plain.drop(level).trim().removeSurrounding("**")
            item.isNotEmpty() -> plain.drop(item.length)
            plain.startsWith("> ") -> plain.drop(2)
            else -> line
        }
        return "<w:p>${if (properties.isEmpty()) "" else "<w:pPr>$properties</w:pPr>"}$sign${runs(rest, links)}</w:p>"
    }

    /** The bold, italic and other parts of a line, as the chat finds them. */
    private fun runs(line: String, links: MutableList<String>): String {
        // Nothing but the marks inside of the line counts here. What stands at the start was used above.
        val text = MarkdownText.style("\u200B$line", 0, Typeface.MONOSPACE) as Spanned
        val out = StringBuilder()
        var at = 1
        while (at < text.length) {
            val end = text.nextSpanTransition(at, text.length, Any::class.java)
            val spans = text.getSpans(at, end, Any::class.java)
            val looks = buildString {
                if (spans.any { it is URLSpan }) append("<w:rStyle w:val=\"Hyperlink\"/>")
                if (spans.any { it is TypefaceSpan }) append("<w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\"/>")
                if (spans.any { it is StyleSpan && it.style == Typeface.BOLD }) append("<w:b/><w:bCs/>")
                if (spans.any { it is StyleSpan && it.style == Typeface.ITALIC }) append("<w:i/><w:iCs/>")
                if (spans.any { it is StrikethroughSpan }) append("<w:strike/>")
            }
            val run = "<w:r>${if (looks.isEmpty()) "" else "<w:rPr>$looks</w:rPr>"}<w:t xml:space=\"preserve\">${safe(text.substring(at, end))}</w:t></w:r>"
            val link = spans.firstNotNullOfOrNull { it as? URLSpan }?.url
            if (link != null) {
                links += link
                out.append("<w:hyperlink r:id=\"link${links.size - 1}\">$run</w:hyperlink>")
            } else out.append(run)
            at = end
        }
        return out.toString()
    }

    private fun table(t: Table, links: MutableList<String>): String {
        val columns = t.rows.maxOfOrNull { it.size } ?: return ""
        val wide = widths(t.rows, columns, 9638)
        return "<w:tbl><w:tblPr><w:tblStyle w:val=\"TableGrid\"/><w:tblW w:w=\"9638\" w:type=\"dxa\"/></w:tblPr><w:tblGrid>" +
            wide.joinToString("") { "<w:gridCol w:w=\"$it\"/>" } + "</w:tblGrid>" +
            t.rows.withIndex().joinToString("") { (i, row) ->
                "<w:tr>" + (if (i == 0) "<w:trPr><w:tblHeader/></w:trPr>" else "") + (0 until columns).joinToString("") { c ->
                    val lines = row.getOrNull(c).orEmpty().split(Regex("(?i)<br\\s*/?>|\n"))
                    "<w:tc><w:tcPr><w:tcW w:w=\"${wide[c]}\" w:type=\"dxa\"/>${if (i == 0) "<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"F3F3F0\"/>" else ""}</w:tcPr>" +
                        lines.joinToString("") { paragraph(if (i == 0 && it.isNotBlank() && "**" !in it) "**$it**" else it, links, small = true) } + "</w:tc>"
                } + "</w:tr>"
            } + "</w:tbl><w:p/>"
    }

    private fun image(number: Int, w: Int, h: Int): String {
        // 9525 units are one pixel of a screen. The page has room for 6120000 of them.
        val scale = minOf(9525.0, 6120000.0 / w, 7000000.0 / h)
        val size = "cx=\"${(w * scale).toLong()}\" cy=\"${(h * scale).toLong()}\""
        return "<w:p><w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent $size/><wp:docPr id=\"$number\" name=\"Picture $number\"/>" +
            "<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:pic><pic:nvPicPr><pic:cNvPr id=\"$number\" name=\"Picture $number\"/><pic:cNvPicPr/></pic:nvPicPr>" +
            "<pic:blipFill><a:blip r:embed=\"image$number\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>" +
            "<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext $size/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>"
    }

    private fun heading(n: Int, size: Int) = "<w:style w:type=\"paragraph\" w:styleId=\"Heading$n\"><w:name w:val=\"heading $n\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/>" +
        "<w:pPr><w:keepNext/><w:spacing w:before=\"240\" w:after=\"100\"/><w:outlineLvl w:val=\"${n - 1}\"/></w:pPr><w:rPr><w:b/><w:bCs/><w:sz w:val=\"$size\"/><w:szCs w:val=\"$size\"/></w:rPr></w:style>"

    /** Nirmala UI is the Bangla font of Windows. */
    private val STYLES = "<w:styles xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:docDefaults><w:rPrDefault><w:rPr>" +
        "<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:eastAsia=\"Calibri\" w:cs=\"Nirmala UI\"/><w:sz w:val=\"23\"/><w:szCs w:val=\"23\"/></w:rPr></w:rPrDefault>" +
        "<w:pPrDefault><w:pPr><w:spacing w:after=\"100\" w:line=\"276\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults>" +
        "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/></w:style>" + heading(1, 34) + heading(2, 29) + heading(3, 25) +
        "<w:style w:type=\"paragraph\" w:styleId=\"Quote\"><w:name w:val=\"Quote\"/><w:basedOn w:val=\"Normal\"/><w:pPr><w:pBdr><w:left w:val=\"single\" w:sz=\"18\" w:space=\"10\" w:color=\"D9D9D4\"/></w:pBdr><w:ind w:left=\"284\"/></w:pPr></w:style>" +
        "<w:style w:type=\"paragraph\" w:customStyle=\"1\" w:styleId=\"Code\"><w:name w:val=\"Code\"/><w:basedOn w:val=\"Normal\"/><w:pPr><w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"F3F3F0\"/><w:spacing w:before=\"100\" w:after=\"160\" w:line=\"250\" w:lineRule=\"auto\"/></w:pPr>" +
        "<w:rPr><w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\"/><w:sz w:val=\"18\"/><w:szCs w:val=\"18\"/></w:rPr></w:style>" +
        "<w:style w:type=\"character\" w:styleId=\"Hyperlink\"><w:name w:val=\"Hyperlink\"/><w:rPr><w:color w:val=\"2F6FDE\"/><w:u w:val=\"single\"/></w:rPr></w:style>" +
        "<w:style w:type=\"table\" w:styleId=\"TableGrid\"><w:name w:val=\"Table Grid\"/><w:tblPr><w:tblBorders>" +
        listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") { "<w:$it w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"D9D9D4\"/>" } +
        "</w:tblBorders><w:tblCellMar><w:top w:w=\"60\" w:type=\"dxa\"/><w:left w:w=\"110\" w:type=\"dxa\"/><w:bottom w:w=\"40\" w:type=\"dxa\"/><w:right w:w=\"110\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr></w:style></w:styles>"
}
