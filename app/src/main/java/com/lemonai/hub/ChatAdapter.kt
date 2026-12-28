package com.lemonai.hub

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.text.Spannable
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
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
import com.lemonai.hub.databinding.ItemAppBinding
import com.lemonai.hub.databinding.ItemBrowserBinding
import com.lemonai.hub.databinding.ItemChatMessageBinding
import com.lemonai.hub.databinding.ItemChoiceBinding
import com.lemonai.hub.databinding.ItemCodeBlockBinding
import com.lemonai.hub.databinding.ItemFilmBinding
import com.lemonai.hub.databinding.ItemFileBinding
import com.lemonai.hub.databinding.ItemLiveBinding
import com.lemonai.hub.databinding.ItemProgressBinding
import com.lemonai.hub.databinding.ItemWritingBinding
import java.io.File
import java.util.Locale

enum class StepState { WAITING, BUSY, DONE }

data class ProgressStep(val title: String, val sub: String, val state: StepState)

/** What the AIs are doing right now, shown under the last message. At most three steps. */
data class Progress(val steps: List<ProgressStep>, val canSkip: Boolean)

/** An answer while it is being written. [steps] is what the AI said about its work, and [now] what it does at this moment. */
data class Live(
    val engine: Int, val name: String, val text: String = "", val steps: List<String> = emptyList(), val now: String = "",
    val next: String = "", val canSkip: Boolean = false
)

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
    private val onOpenSite: (Int) -> Unit,
    private val onOpenApp: (Int, String) -> Unit,
    private val onBrowser: (Int, MarkdownText.Browser) -> Unit,
    private val onLink: (Int, String) -> Unit,
    private val onOpenCode: (MarkdownText.Code, List<MarkdownText.Code>) -> Unit,
    private val onFile: (MarkdownText.Attachment, Int, Boolean) -> Unit,
    private val onLiveDrawn: () -> Unit,
    private val onSavePicture: (String) -> Unit,
    private val videoHost: VideoCard.Host,
    private val onWriteAnswer: () -> Unit,
    private val onMore: (View, ChatMessage) -> Unit,
    private val onStopReading: () -> Unit,
    private val onHoldMessage: (View, ChatMessage) -> Unit,
    private val tabs: Tabs
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** One AI of a comparison. */
    class Tab(val engine: Int, val name: String, val open: Boolean, val working: Boolean, val new: Boolean)

    /** The names over the answers of a comparison. */
    interface Tabs {
        fun of(group: Long): List<Tab>
        fun pick(group: Long, engine: Int)
        /** The answer has its name on a tab. */
        fun named(msg: ChatMessage): Boolean
        /** The AI the user can go on with from this answer, or null when it is no comparison. */
        fun continueWith(msg: ChatMessage): String?
        fun goOn(msg: ChatMessage)
    }

    private class MessageHolder(val b: ItemChatMessageBinding) : RecyclerView.ViewHolder(b.root)
    private class ProgressHolder(val b: ItemProgressBinding) : RecyclerView.ViewHolder(b.root)

    /** Draws the answer bit by bit, although the page is only read about twice a second. */
    private inner class LiveHolder(val b: ItemLiveBinding) : RecyclerView.ViewHolder(b.root) {
        private var live: Live? = null
        private var shown = 0
        private var drawn: List<MarkdownText.Segment> = emptyList()
        private val step = Runnable { write() }

        fun bind(value: Live) {
            val before = live
            live = value
            b.tvLiveName.text = value.name
            b.tvLiveName.isVisible = value.name.isNotEmpty()
            val writing = value.text.isNotEmpty()
            // Notes such as "Attaching a file" are part of the list while they last.
            val steps = if (writing || value.now.isBlank() || value.now in value.steps || Thoughts.isGeneral(value.now)) value.steps else value.steps + value.now
            b.liveThinking.isVisible = !writing || steps.isNotEmpty()
            b.liveThinking.show(THINKING, steps, working = !writing, preview = !writing, open = liveOpen)
            b.liveThinking.onToggle = { liveOpen = it }
            b.liveTail.isVisible = writing
            b.tvLiveNow.text = value.now
            b.tvLiveNext.text = value.next
            b.tvLiveNext.isVisible = value.next.isNotEmpty()
            b.btnLiveSkip.isVisible = value.canSkip
            b.btnLiveSkip.setOnClickListener { onSkip() }
            if (before == null || before.engine != value.engine || value.text.isEmpty()) {
                b.root.removeCallbacks(step)
                shown = 0
                drawn = emptyList()
                b.liveBody.removeAllViews()
            }
            if (before?.text != value.text) {
                b.root.removeCallbacks(step)
                write()
            }
        }

        private fun write() {
            val text = live?.text.orEmpty()
            shown = minOf(shown, text.length)
            val left = text.length - shown
            // Long answers come in whole pieces, because drawing them many times costs too much.
            val wanted = if (text.length > MAX_TYPED) text.length else shown + maxOf(8, left / 4)
            val part = MarkdownText.upTo(text, wanted)
            shown = part.first
            draw(part.second)
            onLiveDrawn()
            if (shown < text.length) b.root.postDelayed(step, TYPE_EVERY)
        }

        /** Only the parts that changed get new views. The last one changes nearly every time. */
        private fun draw(text: String) {
            val now = shortened(MarkdownText.parse(text))
            val same = now.zip(drawn).takeWhile { (a, c) -> a == c }.size
            val box = b.liveBody
            while (box.childCount > same) box.removeViewAt(box.childCount - 1)
            val mono = ResourcesCompat.getFont(box.context, R.font.geist_mono) ?: Typeface.MONOSPACE
            val msg = ChatMessage(id = 0, isUser = false, senderLabel = "", text = "", engine = live?.engine ?: -1)
            for (segment in now.drop(same)) {
                // One view for each part, so that the count above stays right.
                val holder = LinearLayout(box.context).apply { orientation = LinearLayout.VERTICAL }
                addSegments(holder, listOf(segment), mono, msg)
                box.addView(holder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            drawn = now
        }

        /** While long code is written, only its end is in view. All of it at every change would keep the phone hot. */
        private fun shortened(parts: List<MarkdownText.Segment>): List<MarkdownText.Segment> {
            val code = parts.lastOrNull() as? MarkdownText.Code ?: return parts
            val lines = if (code.body.length < LONG_CODE) return parts else code.body.lines()
            return parts.dropLast(1) + code.copy(body = lines.takeLast(LINES_IN_VIEW).joinToString("\n") { it.takeLast(400) })
        }

        fun stop() {
            b.root.removeCallbacks(step)
        }
    }

    /** How big the text is, compared to the rest of the app. The caller sets the list again after a change. */
    var textSize = 1f

    /** The answer that is read aloud now. */
    var reading: Long? = null
        set(value) {
            val rows = listOf(field, value).mapNotNull { id -> items.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
            field = value
            rows.distinct().forEach(::notifyItemChanged)
        }

    private val expanded = mutableSetOf<Long>()
    /** Answers whose steps are open, and whether those of the answer in progress are. */
    private val stepsOpen = mutableSetOf<Long>()
    private var liveOpen = false
    private var progress: Progress? = null
    private var live: Live? = null
    private var liveHolder: LiveHolder? = null

    /** The finished answer was just added and takes the row. Returns false when nothing was being written. */
    fun endLive(): Boolean {
        if (live == null) return false
        live = null
        if (liveOpen) items.lastOrNull()?.let { stepsOpen += it.id }
        liveOpen = false
        notifyItemChanged(items.size - 1)
        if (items.size > 1) notifyItemChanged(items.size - 2)
        return true
    }

    /** Another chat is shown now. The caller draws the list again. */
    fun clearWork() {
        stopVideo()
        progress = null
        live = null
        liveOpen = false
    }

    /** The answer so far takes the place of the steps. */
    fun setLive(value: Live) {
        val wasLive = live != null
        live = value
        val holder = liveHolder
        when {
            wasLive && holder != null -> holder.bind(value)
            wasLive -> notifyItemChanged(items.size, Unit)
            progress != null -> notifyItemChanged(items.size)
            else -> {
                notifyItemInserted(items.size)
                if (items.isNotEmpty()) notifyItemChanged(items.size - 1)
            }
        }
    }

    fun setProgress(value: Progress?) {
        val had = progress != null || live != null
        val wasLive = live != null
        progress = value
        live = null
        when {
            had && value != null -> if (wasLive) notifyItemChanged(items.size) else notifyItemChanged(items.size, Unit)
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

    override fun getItemCount(): Int = items.size + if (progress != null || live != null) 1 else 0

    override fun getItemViewType(position: Int): Int = if (position < items.size) 0 else if (live == null) 1 else 2

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val normal = parent.context
        // The whole configuration goes along, because it also says whether the app is dark.
        // The theme is made again, because the one of the screen would measure text in its own way.
        val inflater = LayoutInflater.from(
            if (textSize == 1f) normal
            else ContextThemeWrapper(normal, R.style.Theme_LimeAI).apply {
                applyOverrideConfiguration(android.content.res.Configuration(normal.resources.configuration).apply { fontScale *= textSize })
            }
        )
        return when (viewType) {
            0 -> MessageHolder(ItemChatMessageBinding.inflate(inflater, parent, false))
            1 -> ProgressHolder(ItemProgressBinding.inflate(inflater, parent, false))
            else -> LiveHolder(ItemLiveBinding.inflate(inflater, parent, false))
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is LiveHolder) holder.stop()
        if (holder === liveHolder) liveHolder = null
    }

    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        if (holder === liveHolder) liveHolder = null
    }

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        if (holder is LiveHolder && live != null) {
            liveHolder = holder
            live?.let(holder::bind)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is MessageHolder -> bindMessage(holder.b, items[position], position == items.size - 1, items.subList(position + 1, items.size).any { it.isUser })
            is ProgressHolder -> progress?.let { bindProgress(holder.b, it) }
            is LiveHolder -> live?.let(holder::bind)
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

    private fun bindMessage(b: ItemChatMessageBinding, msg: ChatMessage, isLast: Boolean, answered: Boolean) {
        b.userContainer.isVisible = msg.isUser
        b.tvStatus.isVisible = msg.isStatus
        b.aiContainer.isVisible = !msg.isUser && !msg.isStatus && !msg.isTabs
        b.answerTabs.isVisible = msg.isTabs
        when {
            msg.isTabs -> bindTabs(b.answerTabs, msg.group)
            msg.isUser -> bindUser(b, msg)
            msg.isStatus -> b.tvStatus.text = msg.text
            else -> bindAnswer(b, msg, isLast, answered)
        }
    }

    private fun bindTabs(box: LinearLayout, group: Long) {
        val ctx = box.context
        box.removeAllViews()
        for (tab in tabs.of(group)) {
            // A green point: this AI is still writing, or its answer was not looked at yet.
            val point = !tab.open && (tab.working || tab.new)
            val name = TextView(ctx).apply {
                text = tab.name
                textSize = 14f
                maxLines = 1
                gravity = Gravity.CENTER_VERTICAL
                typeface = ResourcesCompat.getFont(ctx, R.font.geist_medium)
                setTextColor(ContextCompat.getColor(ctx, if (tab.open) R.color.ink else R.color.muted))
                if (point) setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.dot_new, 0)
                compoundDrawablePadding = dp(ctx, 5)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            box.addView(FrameLayout(ctx).apply {
                addView(name, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                setBackgroundResource(if (tab.open) R.drawable.bg_segment_on else 0)
                isSelected = tab.open
                contentDescription = tab.name + if (!point) "" else if (tab.working) ", still answering" else ", new answer"
                setOnClickListener { if (!tab.open) tabs.pick(group, tab.engine) }
            }, LinearLayout.LayoutParams(0, dp(ctx, 40), 1f))
        }
    }

    /** Pictures and videos stand over the text, and other files are small signs. */
    private fun bindUser(b: ItemChatMessageBinding, msg: ChatMessage) {
        val ctx = b.root.context
        val cut = msg.text.lastIndexOf(ATTACHED).takeIf { it >= 0 && msg.text.endsWith("]") }
        val text = if (cut == null) msg.text else msg.text.take(cut).trim()
        val names = if (cut == null) emptyList() else msg.text.substring(cut + ATTACHED.length, msg.text.length - 1).split(", ")
        val media = if (msg.media.isEmpty()) emptyList() else MarkdownText.parse(msg.media).flatMap { (it as? MarkdownText.Gallery)?.pictures.orEmpty() }
        b.tvUserText.text = text
        b.tvUserText.isVisible = text.isNotEmpty()
        listOf(b.tvUserText, b.userContainer).forEach { it.setOnLongClickListener { _ -> onHoldMessage(b.tvUserText.takeIf { text.isNotEmpty() } ?: b.userMedia, msg); true } }
        b.userMedia.removeAllViews()
        if (media.isNotEmpty()) b.userMedia.addView(
            gallery(ctx, media, msg.id, room(ctx) - 60, sent = true),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        val shown = media.map { it.alt }.toMutableList()
        names.filterNot { shown.remove(MarkdownText.nameIn(it)) }.forEach { name ->
            b.userMedia.addView(TextView(ctx).apply {
                this.text = name
                textSize = 14f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setTextColor(ContextCompat.getColor(ctx, R.color.ink))
                setBackgroundResource(R.drawable.bg_chip)
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_file, 0, 0, 0)
                compoundDrawablePadding = dp(ctx, 8)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(ctx, 14), dp(ctx, 9), dp(ctx, 16), dp(ctx, 9))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(ctx, 8) }
            })
        }
        b.userMedia.isVisible = b.userMedia.childCount > 0
    }

    private fun bindAnswer(b: ItemChatMessageBinding, msg: ChatMessage, isLast: Boolean, answered: Boolean) {
        val hasDetails = msg.details.isNotBlank()
        val open = msg.id in expanded
        b.summaryRow.isVisible = msg.summary.isNotBlank() && !tabs.named(msg)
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

        b.thinking.isVisible = msg.steps.isNotEmpty()
        if (msg.steps.isNotEmpty()) {
            val title = msg.heading.ifEmpty { if (msg.steps.size == 1) "Thought it through in 1 step" else "Thought it through in ${msg.steps.size} steps" }
            b.thinking.show(title, msg.steps, working = false, preview = false, open = msg.id in stepsOpen)
            b.thinking.onToggle = { if (it) stepsOpen += msg.id else stepsOpen -= msg.id }
        }

        renderBody(b, msg, answered)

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
        val next = if (isLast && progress == null && live == null) tabs.continueWith(msg) else null
        b.btnContinue.isVisible = next != null
        b.btnContinue.text = b.root.context.getString(R.string.continue_with, next.orEmpty())
        b.btnContinue.setOnClickListener { tabs.goOn(msg) }
        b.btnRedo.isVisible = isLast && progress == null && live == null
        b.btnRedo.setOnClickListener { onRedo() }
        b.btnMoreMsg.setOnClickListener { onMore(it, msg) }
        b.btnStopReading.isVisible = msg.id == reading
        b.btnStopReading.setOnClickListener { onStopReading() }
    }

    /** What the user has chosen and typed in the forms of an answer. Rows are drawn again all the time. */
    private class FormState(val chosen: MutableMap<Int, MutableSet<Int>>, val typed: MutableMap<Int, String>)
    private val forms = mutableMapOf<String, FormState>()

    private fun renderBody(b: ItemChatMessageBinding, msg: ChatMessage, answered: Boolean) {
        val ctx = b.root.context
        val mono = ResourcesCompat.getFont(ctx, R.font.geist_mono) ?: Typeface.MONOSPACE
        b.bodyContainer.removeAllViews()
        val parts = MarkdownText.parse(msg.text).map {
            // A question that has its answer is only there to read.
            if (answered && it is MarkdownText.Ask) MarkdownText.Text("**${it.question}**\n" + it.options.joinToString("\n") { o -> "- $o" }) else it
        }
        addSegments(b.bodyContainer, parts, mono, msg)
    }

    private fun addSegments(box: LinearLayout, segments: List<MarkdownText.Segment>, mono: Typeface, msg: ChatMessage) {
        val ctx = box.context
        val inflater = LayoutInflater.from(ctx)
        segments.forEachIndexed { at, segment ->
            when (segment) {
                is MarkdownText.Text -> box.addView(bodyText(ctx, segment.text, mono))
                is MarkdownText.Table -> box.addView(table(ctx, segment, mono))
                is MarkdownText.Gallery -> box.addView(gallery(ctx, segment.pictures, msg.id))
                is MarkdownText.Row -> box.addView(LinearLayout(ctx).apply {
                    setPadding(0, dp(ctx, 10), 0, dp(ctx, 10))
                    val side = minOf(segment.picture.width.takeIf { it > 0 } ?: 110, 118)
                    val view = picture(ctx, segment.picture, side, side)
                    addView(if (segment.picture.video) videoCard(ctx, segment.picture, msg.id, room(ctx)) else view)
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
                is MarkdownText.App -> if (msg.engine >= 0) {
                    val card = ItemAppBinding.inflate(inflater, box, false)
                    card.tvAppName.text = segment.title.ifEmpty { "App by ${EngineConfigStore.defaults[msg.engine].name}" }
                    card.root.setOnClickListener { onOpenApp(msg.engine, segment.title) }
                    card.btnOpenApp.setOnClickListener { onOpenApp(msg.engine, segment.title) }
                    box.addView(card.root)
                }
                is MarkdownText.Browser -> if (msg.engine >= 0) {
                    val card = ItemBrowserBinding.inflate(inflater, box, false)
                    val place = segment.url.removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/')
                    val name = segment.title.ifEmpty { "${EngineConfigStore.defaults[msg.engine].name}'s browser" }
                    card.tvBrowserName.text = name
                    card.tvBrowserPlace.text = place
                    card.tvBrowserPlace.isVisible = place.isNotEmpty() && place !in name
                    card.root.setOnClickListener { onBrowser(msg.engine, segment) }
                    card.btnOpenBrowser.setOnClickListener { onBrowser(msg.engine, segment) }
                    box.addView(card.root)
                }
                is MarkdownText.Attachment -> {
                    val card = ItemFileBinding.inflate(inflater, box, false)
                    val file = Files.file(ctx, segment.id)
                    card.tvFileName.text = segment.name
                    val kind = Files.extension(segment.name).uppercase(Locale.US).ifEmpty { "File" }
                    card.tvFileKind.text = if (file == null) kind else "$kind, ${Storage.text(file.length())}"
                    card.root.setOnClickListener { onFile(segment, msg.engine, false) }
                    card.btnSaveFile.setOnClickListener { onFile(segment, msg.engine, true) }
                    box.addView(card.root)
                }
                is MarkdownText.Ask -> box.addView(ask(ctx, segment, "${msg.id}/$at"))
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
                is MarkdownText.Code -> if (segment.isWriting) {
                    val writing = ItemWritingBinding.inflate(inflater, box, false)
                    writing.writingText.addView(bodyText(ctx, segment.body, mono))
                    writing.btnCopyWriting.setOnClickListener { copy(ctx, segment.body) }
                    box.addView(writing.root)
                } else if (Film.isFilm(segment.body)) {
                    // Its code is behind "Play", because nobody wants to scroll through it.
                    val film = ItemFilmBinding.inflate(inflater, box, false)
                    film.tvFilmName.text = Preview.nameOf(segment).removeSuffix(".html").ifEmpty { "Video" }
                    film.tvFilmFacts.text = Film.facts(segment.body)
                    listOf(film.root, film.btnPlayFilm).forEach { it.setOnClickListener { onOpenCode(segment, emptyList()) } }
                    box.addView(film.root)
                } else {
                    val code = ItemCodeBlockBinding.inflate(inflater, box, false)
                    code.tvCodeName.text = segment.fileName ?: segment.lang.ifBlank { "Code" }
                    val lines = segment.body.lines()
                    val shown = if (lines.size <= MAX_LINES) segment.body
                    else lines.take(MAX_LINES).joinToString("\n") + "\n\n${lines.size - MAX_LINES} more lines. Open to see all."
                    code.tvCode.text = MarkdownText.highlight(shown, ContextCompat.getColor(ctx, R.color.accent))
                    code.btnOpenCode.setOnClickListener { onOpenCode(segment, segments.filterIsInstance<MarkdownText.Code>().filter { it !== segment && !it.isWriting }) }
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
        contentDescription = p.alt.ifEmpty { if (p.video) "Video" else "Picture" }
        setBackgroundResource(R.drawable.bg_picture)
        clipToOutline = true
        if (p.id.isEmpty()) return@apply
        Pictures.show(this, p.id, dp(ctx, width), dp(ctx, height))
        if (!p.video) setOnClickListener { onPicture(p.id, p.alt) }
    }

    /** Puts the button over a picture that has the room for it. A video without a number is still on its way. */
    private fun withButtons(ctx: Context, picture: ImageView, p: MarkdownText.Picture) = FrameLayout(ctx).apply {
        addView(picture)
        if (p.video) addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_play)
            setBackgroundResource(R.drawable.bg_over_picture)
            scaleType = ImageView.ScaleType.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(dp(ctx, 56), dp(ctx, 56), Gravity.CENTER))
        if (p.id.isEmpty() || p.video || picture.layoutParams.width < dp(ctx, 110)) return@apply
        addView(ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_download)
            setBackgroundResource(R.drawable.bg_over_picture)
            contentDescription = "Download picture"
            setOnClickListener { onSavePicture(p.id) }
        }, FrameLayout.LayoutParams(dp(ctx, 42), dp(ctx, 42), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(ctx, 10), dp(ctx, 10)) })
    }

    /** The width of the text of an answer in dp. */
    private fun room(ctx: Context) = (ctx.resources.displayMetrics.widthPixels / ctx.resources.displayMetrics.density).toInt() - 48

    /** Height for a width of 1. The file knows it better than the page, which often cuts a part off. */
    private fun shapeOf(ctx: Context, p: MarkdownText.Picture, other: Float): Float {
        val (w, h) = Pictures.shape(ctx, p.id) ?: (p.width to p.height)
        return if (w > 0 && h > 0) (h.toFloat() / w).coerceIn(0.2f, 4f) else other
    }

    /** The one video that was started. Its card stays the same while its row is drawn again. */
    private var activeVideo: VideoCard? = null
    private var activeRow = 0L

    /** Called by the card that starts to play. */
    fun videoStarted(card: VideoCard) {
        if (activeVideo === card) return
        activeVideo?.stop()
        activeVideo = card
        activeRow = card.tag as? Long ?: 0L
    }

    fun pauseVideo() {
        activeVideo?.pause()
    }

    fun stopVideo() {
        activeVideo?.stop()
        activeVideo = null
    }

    private fun videoCard(ctx: Context, p: MarkdownText.Picture, row: Long, room: Int): View {
        val shape = shapeOf(ctx, p, 0.5625f)
        // The buttons need some width.
        val width = minOf(room, (520 / shape).toInt()).coerceAtLeast(minOf(room, 240))
        val height = (width * shape).toInt().coerceIn(150, 520)
        val card = activeVideo?.takeIf { it.id == p.id && activeRow == row }?.also { (it.parent as? ViewGroup)?.removeView(it) }
            ?: VideoCard(ctx, p.id, p.alt, videoHost).also { it.tag = row }
        card.layoutParams = LinearLayout.LayoutParams(dp(ctx, width), dp(ctx, height))
        card.still(dp(ctx, width), dp(ctx, height))
        return card
    }

    /** Pictures in one row, and videos one under the other. [sent] ones come from the user, who has them already. */
    private fun gallery(ctx: Context, pictures: List<MarkdownText.Picture>, id: Long, room: Int = room(ctx), sent: Boolean = false): View {
        val videos = pictures.filter { it.video && it.id.isNotEmpty() }
        val others = pictures - videos.toSet()
        if (videos.isEmpty()) return pictureRow(ctx, others, room, sent)
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (sent) Gravity.END else Gravity.START
            if (others.isNotEmpty()) addView(pictureRow(ctx, others, room, sent))
            videos.forEach {
                val card = videoCard(ctx, it, id, room)
                (card.layoutParams as LinearLayout.LayoutParams).setMargins(0, dp(ctx, 8), 0, dp(ctx, 8))
                addView(card)
            }
        }
    }

    private fun pictureRow(ctx: Context, pictures: List<MarkdownText.Picture>, room: Int, sent: Boolean): View {
        val row = LinearLayout(ctx).apply { setPadding(0, dp(ctx, if (sent) 0 else 8), 0, dp(ctx, 8)) }
        fun add(p: MarkdownText.Picture, width: Int, height: Int) =
            row.addView(picture(ctx, p, width, height).let { if (sent) it else withButtons(ctx, it, p) })
        if (pictures.size == 1) {
            val p = pictures[0]
            val shape = shapeOf(ctx, p, 0.66f)
            // A picture that filled the page fills the chat as well.
            val most = if (sent) minOf(room, 280) else if (p.width == 0 || p.width >= 200) room else p.width
            val high = if (sent) 340 else 560
            // A tall one gets narrower, so that no part of it is cut off.
            val width = minOf(most, (high / shape).toInt()).coerceAtLeast(minOf(most, 60))
            add(p, width, (width * shape).toInt().coerceIn(40, high))
            return row
        }
        val height = if (sent) 150 else pictures.maxOf { it.height }.coerceIn(180, 260)
        pictures.forEachIndexed { i, p ->
            if (i > 0) row.addView(View(ctx), LinearLayout.LayoutParams(dp(ctx, 8), 1))
            add(p, (height / shapeOf(ctx, p, 1f)).toInt().coerceIn(80, room), height)
        }
        return HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    // ---------------------------------------------------------------- questions and forms

    /** Looks like the card on the AI's page. A tap answers at once, unless several can be chosen. */
    private fun ask(ctx: Context, ask: MarkdownText.Ask, key: String): View {
        val medium = ResourcesCompat.getFont(ctx, R.font.geist_medium)
        val chosen = if (ask.many) forms.getOrPut(key) { FormState(mutableMapOf(0 to mutableSetOf()), mutableMapOf()) }.chosen.getValue(0) else mutableSetOf()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_input)
            setPadding(dp(ctx, 8), dp(ctx, 16), dp(ctx, 8), dp(ctx, 10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(ctx, 10)
                bottomMargin = dp(ctx, 6)
            }
        }
        fun label(value: String, color: Int = R.color.ink) = TextView(ctx).apply {
            text = value
            textSize = 16f
            setTextColor(ContextCompat.getColor(ctx, color))
            typeface = ResourcesCompat.getFont(ctx, R.font.geist)
            setPadding(0, dp(ctx, 10), 0, dp(ctx, 10))
        }
        fun row(mark: View, text: TextView, onClick: () -> Unit) = card.addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(ctx, 56)
            setPadding(dp(ctx, 10), 0, dp(ctx, 10), 0)
            isFocusable = true
            foreground = android.util.TypedValue().let { v ->
                ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, v, true)
                ContextCompat.getDrawable(ctx, v.resourceId)
            }
            addView(mark, LinearLayout.LayoutParams(dp(ctx, 32), dp(ctx, 32)))
            addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(ctx, 14) })
            setOnClickListener { onClick() }
        })
        card.addView(label(ask.question).apply {
            textSize = 17f
            typeface = medium
            setPadding(dp(ctx, 10), 0, dp(ctx, 10), dp(ctx, 8))
        })
        ask.options.forEachIndexed { i, option ->
            val mark = TextView(ctx).apply {
                gravity = Gravity.CENTER
                textSize = 14.5f
                typeface = medium
            }
            fun paint() {
                val on = i in chosen
                mark.text = if (on) "✓" else "${i + 1}"
                mark.setTextColor(ContextCompat.getColor(ctx, if (on) R.color.on_button else R.color.ink))
                mark.setBackgroundResource(if (on) R.drawable.bg_button_circle else R.drawable.bg_round)
            }
            paint()
            row(mark, label(option)) {
                if (!ask.many) onChoice(option) else {
                    if (!chosen.add(i)) chosen.remove(i)
                    paint()
                }
            }
        }
        val pen = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_edit)
            imageTintList = ContextCompat.getColorStateList(ctx, R.color.muted)
            setPadding(dp(ctx, 5), dp(ctx, 5), dp(ctx, 5), dp(ctx, 5))
        }
        row(pen, label("Something else", R.color.muted)) { onWriteAnswer() }
        if (ask.many) card.addView(label("Submit", R.color.on_button).apply {
            typeface = medium
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_button)
            setOnClickListener {
                if (chosen.isEmpty()) Toast.makeText(ctx, "Choose an answer first", Toast.LENGTH_SHORT).show()
                else onChoice(chosen.sorted().joinToString(", ") { ask.options[it] })
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 48)).apply { setMargins(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8)) })
        return card
    }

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

    /** The app decides where a link opens. That depends on the AI that wrote it. */
    private fun withLinks(source: CharSequence): CharSequence {
        val text = source as? Spannable ?: return source
        for (span in text.getSpans(0, text.length, URLSpan::class.java)) {
            val from = text.getSpanStart(span)
            val to = text.getSpanEnd(span)
            text.removeSpan(span)
            text.setSpan(object : URLSpan(span.url) {
                override fun onClick(widget: View) = onLink(engineOf(widget), url)
            }, from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return text
    }

    /** The AI whose answer [view] belongs to, or -1. */
    private fun engineOf(view: View): Int {
        var list = view.parent
        while (list != null && list !is RecyclerView) list = list.parent
        val at = (list as? RecyclerView)?.findContainingViewHolder(view)?.bindingAdapterPosition ?: return -1
        return items.getOrNull(at)?.engine ?: live?.engine ?: -1
    }

    private fun bodyText(ctx: Context, source: String, mono: Typeface) = TextView(ctx).apply {
        text = withLinks(MarkdownText.style(source, ContextCompat.getColor(ctx, R.color.surface), mono, dp(ctx, 18)))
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

    companion object {
        /** Before the names of the files at the end of a message. */
        const val ATTACHED = "[Attached: "
        private const val THINKING = "Thinking it through"
        private const val MAX_TYPED = 4_000
        private const val TYPE_EVERY = 110L
        private const val LONG_CODE = 1_500
        private const val LINES_IN_VIEW = 30
        private const val MAX_LINES = 200
    }
}
