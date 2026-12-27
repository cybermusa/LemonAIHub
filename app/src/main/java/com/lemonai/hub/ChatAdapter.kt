package com.lemonai.hub

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.RecyclerView
import com.lemonai.hub.databinding.ItemChatMessageBinding
import com.lemonai.hub.databinding.ItemChoiceBinding
import com.lemonai.hub.databinding.ItemCodeBlockBinding
import com.lemonai.hub.databinding.ItemProgressBinding
import java.io.File

enum class StepState { WAITING, BUSY, DONE }

data class ProgressStep(val title: String, val sub: String, val state: StepState)

/** What the AIs are doing right now, shown under the last message. At most three steps. */
data class Progress(val steps: List<ProgressStep>, val canSkip: Boolean)

@SuppressLint("NotifyDataSetChanged")
class ChatAdapter(
    private val items: List<ChatMessage>,
    private val onZipClicked: (File) -> Unit,
    private val onPushZip: (File) -> Unit,
    private val onShare: (String) -> Unit,
    private val onRedo: () -> Unit,
    private val onChoice: (String) -> Unit,
    private val onSkip: () -> Unit,
    private val onPicture: (String, String) -> Unit,
    private val onOpenSite: (Int) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private class MessageHolder(val b: ItemChatMessageBinding) : RecyclerView.ViewHolder(b.root)
    private class ProgressHolder(val b: ItemProgressBinding) : RecyclerView.ViewHolder(b.root)

    private val expanded = mutableSetOf<Long>()
    private var progress: Progress? = null

    fun setProgress(value: Progress?) {
        val had = progress != null
        progress = value
        when {
            had && value != null -> notifyItemChanged(items.size, Unit)
            had -> {
                notifyItemRemoved(items.size)
                if (items.isNotEmpty()) notifyItemChanged(items.size - 1)
            }
            value != null -> {
                notifyItemInserted(items.size)
                if (items.isNotEmpty()) notifyItemChanged(items.size - 1)
            }
        }
    }

    override fun getItemCount(): Int = items.size + if (progress != null) 1 else 0

    override fun getItemViewType(position: Int): Int = if (position < items.size) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 0) MessageHolder(ItemChatMessageBinding.inflate(inflater, parent, false))
        else ProgressHolder(ItemProgressBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is MessageHolder -> bindMessage(holder.b, items[position], position == items.size - 1)
            is ProgressHolder -> progress?.let { bindProgress(holder.b, it) }
        }
    }

    private fun bindProgress(b: ItemProgressBinding, p: Progress) {
        val rows = listOf(b.step0, b.step1, b.step2)
        val done = listOf(b.stepDone0, b.stepDone1, b.stepDone2)
        val busy = listOf(b.stepBusy0, b.stepBusy1, b.stepBusy2)
        val wait = listOf(b.stepWait0, b.stepWait1, b.stepWait2)
        val titles = listOf(b.stepTitle0, b.stepTitle1, b.stepTitle2)
        val subs = listOf(b.stepSub0, b.stepSub1, b.stepSub2)
        rows.forEachIndexed { i, row ->
            val step = p.steps.getOrNull(i)
            row.isVisible = step != null
            if (step == null) return@forEachIndexed
            done[i].isVisible = step.state == StepState.DONE
            busy[i].isVisible = step.state == StepState.BUSY
            wait[i].isVisible = step.state == StepState.WAITING
            titles[i].text = step.title
            titles[i].setTextColor(
                ContextCompat.getColor(row.context, if (step.state == StepState.WAITING) R.color.muted else R.color.ink)
            )
            subs[i].text = step.sub
            subs[i].isVisible = step.sub.isNotEmpty()
        }
        b.btnSkip.isVisible = p.canSkip
        b.btnSkip.setOnClickListener { onSkip() }
    }

    private fun bindMessage(b: ItemChatMessageBinding, msg: ChatMessage, isLast: Boolean) {
        b.userContainer.isVisible = msg.isUser
        b.tvStatus.isVisible = msg.isStatus
        b.aiContainer.isVisible = !msg.isUser && !msg.isStatus
        when {
            msg.isUser -> b.tvUserText.text = msg.text
            msg.isStatus -> b.tvStatus.text = msg.text
            else -> bindAnswer(b, msg, isLast)
        }
    }

    private fun bindAnswer(b: ItemChatMessageBinding, msg: ChatMessage, isLast: Boolean) {
        val hasDetails = msg.details.isNotBlank()
        val open = msg.id in expanded
        b.summaryRow.isVisible = msg.summary.isNotBlank()
        b.tvSummary.text = msg.summary
        b.ivSummary.isVisible = msg.summary.endsWith("reviewed") && !msg.summary.contains("not")
        b.ivExpand.isVisible = hasDetails
        b.ivExpand.rotation = if (open) 90f else 0f
        b.tvDetails.isVisible = hasDetails && open
        b.tvDetails.text = msg.details
        b.summaryRow.setOnClickListener {
            if (!hasDetails) return@setOnClickListener
            if (!expanded.add(msg.id)) expanded.remove(msg.id)
            val nowOpen = msg.id in expanded
            b.tvDetails.isVisible = nowOpen
            b.ivExpand.animate().rotation(if (nowOpen) 90f else 0f).setDuration(150).start()
        }

        renderBody(b, msg)

        val zip = msg.zipFile?.takeIf { it.exists() }
        b.zipCard.isVisible = zip != null
        b.btnPushZip.isVisible = zip != null
        if (zip != null) {
            b.tvZipTitle.text = zip.name
            val count = if (msg.zipFileCount == 1) "1 file" else "${msg.zipFileCount} files"
            b.tvZipSubtitle.text = if (msg.zipSaved) "$count, saved to Downloads" else count
            b.zipCard.setOnClickListener { onZipClicked(zip) }
            b.btnPushZip.setOnClickListener { onPushZip(zip) }
        }
        b.btnCopyMsg.setOnClickListener { copy(it.context, MarkdownText.readable(msg.text)) }
        b.btnShareMsg.setOnClickListener { onShare(MarkdownText.readable(msg.text)) }
        b.btnRedo.isVisible = isLast && progress == null
        b.btnRedo.setOnClickListener { onRedo() }
    }

    /** What the user has chosen and typed in the forms of an answer. Rows are drawn again all the time. */
    private class FormState(val chosen: MutableMap<Int, MutableSet<Int>>, val typed: MutableMap<Int, String>)
    private val forms = mutableMapOf<String, FormState>()

    private fun renderBody(b: ItemChatMessageBinding, msg: ChatMessage) {
        val ctx = b.root.context
        val mono = ResourcesCompat.getFont(ctx, R.font.geist_mono) ?: Typeface.MONOSPACE
        b.bodyContainer.removeAllViews()
        addSegments(b.bodyContainer, MarkdownText.parse(msg.text), mono, msg)
    }

    private fun addSegments(box: LinearLayout, segments: List<MarkdownText.Segment>, mono: Typeface, msg: ChatMessage) {
        val ctx = box.context
        val inflater = LayoutInflater.from(ctx)
        segments.forEachIndexed { at, segment ->
            when (segment) {
                is MarkdownText.Text -> box.addView(bodyText(ctx, segment.text, mono))
                is MarkdownText.Table -> box.addView(table(ctx, segment, mono))
                is MarkdownText.Gallery -> box.addView(gallery(ctx, segment.pictures))
                is MarkdownText.Row -> box.addView(LinearLayout(ctx).apply {
                    setPadding(0, dp(ctx, 10), 0, dp(ctx, 10))
                    val side = minOf(segment.picture.width.takeIf { it > 0 } ?: 110, 118)
                    addView(picture(ctx, segment.picture, side, side))
                    val text = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                    addSegments(text, segment.body, mono, msg)
                    addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(ctx, 14) })
                })
                is MarkdownText.Form -> box.addView(form(ctx, segment, "${msg.id}/$at"))
                is MarkdownText.Divider -> box.addView(View(ctx).apply {
                    setBackgroundColor(ContextCompat.getColor(ctx, R.color.line))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1)).apply {
                        topMargin = dp(ctx, 14)
                        bottomMargin = dp(ctx, 14)
                    }
                })
                is MarkdownText.Elsewhere -> if (msg.engine >= 0) {
                    val row = ItemChoiceBinding.inflate(inflater, box, false)
                    row.tvChoice.text = ctx.getString(R.string.open_on_site, EngineConfigStore.defaults[msg.engine].name)
                    row.root.setOnClickListener { onOpenSite(msg.engine) }
                    box.addView(row.root)
                }
                is MarkdownText.Choices -> {
                    if (segment.question.isNotEmpty()) {
                        box.addView(bodyText(ctx, segment.question, mono).apply {
                            textSize = 18f
                            typeface = ResourcesCompat.getFont(ctx, R.font.geist_medium)
                            setPadding(0, dp(ctx, 14), 0, dp(ctx, 6))
                        })
                    }
                    for (choice in segment.choices) {
                        val row = ItemChoiceBinding.inflate(inflater, box, false)
                        row.tvChoice.text = choice.label
                        row.root.setOnClickListener { onChoice(choice.query) }
                        box.addView(row.root)
                    }
                }
                is MarkdownText.Code -> {
                    val code = ItemCodeBlockBinding.inflate(inflater, box, false)
                    code.tvCodeName.text = segment.fileName ?: segment.lang.ifBlank { "Code" }
                    val lines = segment.body.lines()
                    val shown = if (lines.size <= MAX_LINES) segment.body
                    else lines.take(MAX_LINES).joinToString("\n") + "\n\n${lines.size - MAX_LINES} more lines. Copy to get all."
                    code.tvCode.text = MarkdownText.highlight(shown, ContextCompat.getColor(ctx, R.color.accent))
                    code.btnCopyCode.setOnClickListener { copy(ctx, segment.body) }
                    box.addView(code.root)
                }
            }
        }
    }

    // ---------------------------------------------------------------- pictures

    /** The sizes are in dp, like on the AI's page. */
    private fun picture(ctx: Context, p: MarkdownText.Picture, width: Int, height: Int) = ImageView(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(dp(ctx, width), dp(ctx, height))
        scaleType = ImageView.ScaleType.CENTER_CROP
        contentDescription = p.alt.ifEmpty { "Picture" }
        setBackgroundResource(R.drawable.bg_picture)
        clipToOutline = true
        Pictures.show(this, p.id, if (width > 200) 1200 else 600)
        setOnClickListener { onPicture(p.id, p.alt) }
    }

    private fun gallery(ctx: Context, pictures: List<MarkdownText.Picture>): View {
        val room = (ctx.resources.displayMetrics.widthPixels / ctx.resources.displayMetrics.density).toInt() - 48
        val row = LinearLayout(ctx).apply { setPadding(0, dp(ctx, 8), 0, dp(ctx, 8)) }
        if (pictures.size == 1) {
            val p = pictures[0]
            val shape = if (p.width > 0 && p.height > 0) p.height.toFloat() / p.width else 0.66f
            // A picture that filled the page fills the chat as well.
            val width = if (p.width == 0 || p.width >= 240) room else p.width
            row.addView(picture(ctx, p, width, (width * shape).toInt().coerceIn(40, 520)))
            return row
        }
        val height = pictures.maxOf { it.height }.coerceIn(110, 190)
        pictures.forEachIndexed { i, p ->
            val shape = if (p.width > 0 && p.height > 0) p.width.toFloat() / p.height else 1f
            val view = picture(ctx, p, (height * shape).toInt().coerceIn(80, room), height)
            if (i > 0) (view.layoutParams as LinearLayout.LayoutParams).marginStart = dp(ctx, 8)
            row.addView(view)
        }
        return HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    // ---------------------------------------------------------------- forms

    private fun form(ctx: Context, form: MarkdownText.Form, key: String): View {
        val state = forms.getOrPut(key) {
            FormState(form.fields.indices.associateWith { form.fields[it].chosen.toMutableSet() }.toMutableMap(), mutableMapOf())
        }
        val medium = ResourcesCompat.getFont(ctx, R.font.geist_medium)
        fun text(value: String, size: Float) = TextView(ctx).apply {
            this.text = value
            textSize = size
            setTextColor(ContextCompat.getColor(ctx, R.color.ink))
            typeface = ResourcesCompat.getFont(ctx, R.font.geist)
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_input)
            setPadding(dp(ctx, 18), dp(ctx, 16), dp(ctx, 18), dp(ctx, 18))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(ctx, 10)
                bottomMargin = dp(ctx, 10)
            }
        }
        form.fields.forEachIndexed { i, field ->
            if (field.label.isNotEmpty()) card.addView(text(field.label, 16f).apply {
                typeface = medium
                setPadding(0, if (i == 0) 0 else dp(ctx, 16), 0, dp(ctx, 8))
            })
            if (field.kind == MarkdownText.Kind.TEXT) {
                card.addView(EditText(ctx).apply {
                    setText(state.typed[i].orEmpty())
                    hint = field.hint
                    contentDescription = field.label
                    textSize = 15.5f
                    minLines = 2
                    gravity = Gravity.TOP
                    setTextColor(ContextCompat.getColor(ctx, R.color.ink))
                    setHintTextColor(ContextCompat.getColor(ctx, R.color.muted))
                    typeface = ResourcesCompat.getFont(ctx, R.font.geist)
                    setBackgroundResource(R.drawable.bg_outline)
                    setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12))
                    doAfterTextChanged { state.typed[i] = it.toString() }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                return@forEachIndexed
            }
            val chosen = state.chosen.getOrPut(i) { mutableSetOf() }
            val marks = mutableListOf<View>()
            fun paint() = marks.forEachIndexed { n, mark ->
                mark.setBackgroundResource(if (n in chosen) R.drawable.bg_radio_on else R.drawable.bg_radio_off)
                (mark.parent as? View)?.isSelected = n in chosen
            }
            field.options.forEachIndexed { n, option ->
                val row = LinearLayout(ctx).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(ctx, 46)
                    isClickable = true
                    isFocusable = true
                }
                val mark = View(ctx)
                marks += mark
                row.addView(mark, LinearLayout.LayoutParams(dp(ctx, 22), dp(ctx, 22)))
                row.addView(text(option, 16f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(ctx, 14) })
                row.setOnClickListener {
                    if (field.kind == MarkdownText.Kind.ONE) {
                        chosen.clear()
                        chosen.add(n)
                    } else if (!chosen.add(n)) chosen.remove(n)
                    paint()
                }
                card.addView(row)
            }
            paint()
        }
        card.addView(text(form.button.ifEmpty { "Send" }, 15.5f).apply {
            typeface = medium
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 48)
            setTextColor(ContextCompat.getColor(ctx, R.color.on_button))
            setBackgroundResource(R.drawable.bg_button)
            setOnClickListener {
                val answers = form.fields.mapIndexedNotNull { i, f ->
                    val value = if (f.kind == MarkdownText.Kind.TEXT) state.typed[i].orEmpty().trim()
                    else state.chosen[i].orEmpty().sorted().mapNotNull { f.options.getOrNull(it) }.joinToString(", ")
                    if (value.isEmpty()) null else if (form.fields.size == 1 || f.label.isEmpty()) value else "${f.label.trimEnd(':', ' ')}: $value"
                }
                if (answers.isEmpty()) Toast.makeText(ctx, "Choose or write an answer first", Toast.LENGTH_SHORT).show()
                else onChoice(answers.joinToString("\n"))
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(ctx, 16) })
        return card
    }

    private fun dp(ctx: Context, value: Int) = (value * ctx.resources.displayMetrics.density).toInt()

    private fun bodyText(ctx: Context, source: String, mono: Typeface) = TextView(ctx).apply {
        text = MarkdownText.style(source, ContextCompat.getColor(ctx, R.color.surface), mono, dp(ctx, 18))
        textSize = 16f
        setLineSpacing(0f, 1.25f)
        setTextColor(ContextCompat.getColor(ctx, R.color.ink))
        setLinkTextColor(ContextCompat.getColor(ctx, R.color.accent))
        typeface = ResourcesCompat.getFont(ctx, R.font.geist)
        setTextIsSelectable(true)
        if ((text as? Spanned)?.getSpans(0, text.length, URLSpan::class.java)?.isNotEmpty() == true) {
            movementMethod = LinkMovementMethod.getInstance()
        }
        setPadding(0, dp(ctx, 4), 0, dp(ctx, 4))
    }

    private fun table(ctx: Context, table: MarkdownText.Table, mono: Typeface): View {
        val grid = TableLayout(ctx).apply {
            setBackgroundResource(R.drawable.bg_outline)
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = ContextCompat.getDrawable(ctx, R.drawable.divider)
        }
        table.rows.forEachIndexed { i, cells ->
            val row = TableRow(ctx)
            cells.forEach { cell ->
                row.addView(bodyText(ctx, cell.replace(Regex("(?i)<br\\s*/?>"), "\n"), mono).apply {
                    textSize = 14.5f
                    maxWidth = dp(ctx, 220)
                    if (i == 0) typeface = ResourcesCompat.getFont(ctx, R.font.geist_medium)
                    setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10))
                })
            }
            grid.addView(row)
        }
        return HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(ctx, 8), 0, dp(ctx, 8))
            addView(grid)
        }
    }

    private fun copy(context: Context, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("LimeAI", text))
        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val MAX_LINES = 200
    }
}
