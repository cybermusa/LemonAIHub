package com.lemonai.hub

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lemonai.hub.databinding.ItemFileBinding
import com.lemonai.hub.databinding.LayerGalleryBinding
import java.io.File

/** The pictures, videos and files of all chats in one place. The newest ones come first. */
class GalleryScreen(private val b: LayerGalleryBinding, private val host: Host) {

    enum class Kind { PICTURE, VIDEO, FILE }

    /** One thing in the gallery. [zip] is set for a ZIP file, which has no number. */
    data class Entry(val kind: Kind, val id: String, val name: String, val chat: String, val title: String, val message: Long, val engine: Int, val zip: File? = null)

    interface Host {
        fun open(entry: Entry)
        fun hold(view: View, entry: Entry)
        fun save(entry: Entry)
        fun close()
    }

    private var all = emptyList<Entry>()
    private var kind = Kind.PICTURE
    private val shown get() = all.filter { it.kind == kind }
    private val adapter = Rows()
    private val tabs = listOf(b.tabPictures, b.tabVideos, b.tabFiles)

    init {
        b.btnCloseGallery.setOnClickListener { host.close() }
        b.galleryList.layoutManager = GridLayoutManager(b.root.context, COLUMNS).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (kind == Kind.FILE) COLUMNS else 1
            }
        }
        b.galleryList.adapter = adapter
        tabs.forEachIndexed { i, tab ->
            tab.setOnClickListener {
                kind = Kind.entries[i]
                render()
            }
        }
    }

    /** Null while the chats are still being looked through. */
    fun show(entries: List<Entry>?) {
        all = entries.orEmpty()
        // The first page with something on it, when the one from last time is empty.
        if (entries != null && shown.isEmpty()) kind = all.firstOrNull()?.kind ?: Kind.PICTURE
        render()
        if (entries == null) b.tvGalleryEmpty.isVisible = false
    }

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private fun render() {
        tabs.forEachIndexed { i, tab ->
            val on = i == kind.ordinal
            tab.setBackgroundResource(if (on) R.drawable.bg_segment_on else 0)
            tab.setTextColor(ContextCompat.getColor(tab.context, if (on) R.color.ink else R.color.muted))
            tab.isSelected = on
        }
        b.tvGalleryEmpty.isVisible = shown.isEmpty()
        b.tvGalleryEmpty.text = b.root.context.getString(
            when (kind) {
                Kind.PICTURE -> R.string.no_pictures
                Kind.VIDEO -> R.string.no_videos
                Kind.FILE -> R.string.no_files
            }
        )
        adapter.entries = shown
        adapter.notifyDataSetChanged()
        b.galleryList.scrollToPosition(0)
    }

    private inner class Rows : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var entries = emptyList<Entry>()

        override fun getItemCount() = entries.size
        override fun getItemViewType(position: Int) = if (entries[position].kind == Kind.FILE) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            if (viewType == 1) FileRow(ItemFileBinding.inflate(android.view.LayoutInflater.from(parent.context), parent, false)).apply {
                // As wide as the tabs above.
                val side = (2 * parent.resources.displayMetrics.density).toInt()
                (itemView.layoutParams as ViewGroup.MarginLayoutParams).apply { marginStart = side; marginEnd = side }
            } else Tile(parent.context)

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val entry = entries[position]
            holder.itemView.setOnClickListener { host.open(entry) }
            holder.itemView.setOnLongClickListener { host.hold(it, entry); true }
            when (holder) {
                is Tile -> holder.bind(entry)
                is FileRow -> {
                    holder.v.tvFileName.text = entry.name
                    holder.v.tvFileKind.text = entry.title
                    holder.v.btnSaveFile.setOnClickListener { host.save(entry) }
                }
            }
        }
    }

    private class FileRow(val v: ItemFileBinding) : RecyclerView.ViewHolder(v.root)

    private class Tile(context: Context) : RecyclerView.ViewHolder(Square(context)) {
        private val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val play = ImageView(context).apply { setImageResource(R.drawable.ic_play) }
        private val density = context.resources.displayMetrics.density

        init {
            val gap = (2 * density).toInt()
            itemView.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(gap, gap, gap, gap) }
            itemView.setBackgroundResource(R.drawable.bg_tile)
            itemView.clipToOutline = true
            val side = (30 * density).toInt()
            (itemView as FrameLayout).apply {
                addView(picture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                addView(play, FrameLayout.LayoutParams(side, side, Gravity.CENTER))
            }
        }

        fun bind(entry: Entry) {
            picture.setImageDrawable(null)
            val side = picture.resources.displayMetrics.widthPixels / COLUMNS
            Pictures.show(picture, entry.id, side, side)
            play.isVisible = entry.kind == Kind.VIDEO
            itemView.contentDescription = (if (entry.kind == Kind.VIDEO) "Video" else "Picture") + ", " + entry.name.ifEmpty { entry.title }
        }
    }

    private class Square(context: Context) : FrameLayout(context) {
        override fun onMeasure(width: Int, height: Int) = super.onMeasure(width, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(width), MeasureSpec.EXACTLY))
    }

    companion object {
        private const val COLUMNS = 3
        private val media = Regex("!\\[([^\\]\\n]*)]\\((pic|vid):([0-9a-f]{40})")
        private val file = Regex("<LimeFile\\b[^>\\n]*>")

        /** Everything in the chats that is still on the phone or can be loaded again. Reads files, so not on the main thread. */
        fun collect(context: Context, chats: List<Pair<ChatSession, List<ChatMessage>>>): List<Entry> {
            val seen = mutableSetOf<String>()
            val zips = mutableSetOf<String>()
            return chats.sortedByDescending { it.first.updatedAt }.flatMap { (chat, messages) ->
                messages.asReversed().flatMap { m ->
                    fun entry(kind: Kind, id: String, name: String, zip: File? = null) = Entry(kind, id, name, chat.id, chat.title, m.id, m.engine, zip)
                    val text = m.text + "\n" + m.media
                    val pictures = media.findAll(text).mapNotNull {
                        val (name, what, id) = it.destructured
                        if (!seen.add(id)) null
                        else if (what == "pic") if (Pictures.file(context, id) != null) entry(Kind.PICTURE, id, name) else null
                        else if (Videos.file(context, id) != null || Videos.hasLinks(context, id)) entry(Kind.VIDEO, id, name) else null
                    }.toList()
                    val files = file.findAll(text).mapNotNull {
                        val f = MarkdownText.parse(it.value).firstOrNull() as? MarkdownText.Attachment ?: return@mapNotNull null
                        if (Files.file(context, f.id) == null || !seen.add(f.id)) null else entry(Kind.FILE, f.id, f.name)
                    }.toList()
                    val zip = m.zipFile?.takeIf { it.exists() && zips.add(it.path) }?.let { entry(Kind.FILE, "", it.name, it) }
                    pictures + files + listOfNotNull(zip)
                }
            }
        }
    }
}
