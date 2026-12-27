package com.lemonai.hub

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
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
    private val onSkip: () -> Unit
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

        renderBody(b, msg.text)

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

    private fun renderBody(b: ItemChatMessageBinding, text: String) {
        val ctx = b.root.context
        val inflater = LayoutInflater.from(ctx)
        val mono = ResourcesCompat.getFont(ctx, R.font.geist_mono) ?: Typeface.MONOSPACE
        b.bodyContainer.removeAllViews()
        for (segment in MarkdownText.parse(text)) {
            when (segment) {
                is MarkdownText.Text -> b.bodyContainer.addView(bodyText(ctx, segment.text, mono))
                is MarkdownText.Table -> b.bodyContainer.addView(table(ctx, segment, mono))
                is MarkdownText.Choices -> {
                    if (segment.question.isNotEmpty()) {
                        b.bodyContainer.addView(bodyText(ctx, segment.question, mono).apply {
                            textSize = 18f
                            typeface = ResourcesCompat.getFont(ctx, R.font.geist_medium)
                            setPadding(0, dp(ctx, 14), 0, dp(ctx, 6))
                        })
                    }
                    for (choice in segment.choices) {
                        val row = ItemChoiceBinding.inflate(inflater, b.bodyContainer, false)
                        row.tvChoice.text = choice.label
                        row.root.setOnClickListener { onChoice(choice.query) }
                        b.bodyContainer.addView(row.root)
                    }
                }
                is MarkdownText.Code -> {
                    val code = ItemCodeBlockBinding.inflate(inflater, b.bodyContainer, false)
                    code.tvCodeName.text = segment.fileName ?: segment.lang.ifBlank { "Code" }
                    val lines = segment.body.lines()
                    val shown = if (lines.size <= MAX_LINES) segment.body
                    else lines.take(MAX_LINES).joinToString("\n") + "\n\n${lines.size - MAX_LINES} more lines. Copy to get all."
                    code.tvCode.text = MarkdownText.highlight(shown, ContextCompat.getColor(ctx, R.color.accent))
                    code.btnCopyCode.setOnClickListener { copy(ctx, segment.body) }
                    b.bodyContainer.addView(code.root)
                }
            }
        }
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
