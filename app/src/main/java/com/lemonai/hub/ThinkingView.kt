package com.lemonai.hub

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import com.lemonai.hub.databinding.ItemStepBinding
import com.lemonai.hub.databinding.ViewThinkingBinding

/**
 * The steps of an AI on a thin line. While it works, the newest three are in view, and a tap on
 * the title shows all of them.
 */
class ThinkingView(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val b = ViewThinkingBinding.inflate(LayoutInflater.from(context), this)
    private var steps = emptyList<String>()
    private var working = false
    private var preview = false
    private var drawn: List<Any>? = null
    var open = false
        private set
    var onToggle: (Boolean) -> Unit = {}

    init {
        orientation = VERTICAL
        b.thinkingHead.setOnClickListener {
            if (steps.size <= shownWhenClosed()) return@setOnClickListener
            open = !open
            draw()
            onToggle(open)
        }
    }

    /** [working] moves the dots, and [preview] keeps the newest steps in view when it is closed. */
    fun show(title: String, steps: List<String>, working: Boolean, preview: Boolean, open: Boolean) {
        this.steps = steps
        this.working = working
        this.preview = preview
        this.open = open
        b.tvThinking.text = title
        b.tvThinking.setTextColor(ContextCompat.getColor(context, if (working) R.color.ink else R.color.muted))
        b.thinkingDots.isVisible = working
        draw()
    }

    private fun shownWhenClosed() = if (preview) CLOSED else 0

    private fun draw() {
        val more = steps.size > shownWhenClosed()
        b.ivThinking.isVisible = more
        b.ivThinking.rotation = if (open) 90f else 0f
        b.thinkingHead.isClickable = more
        b.thinkingHead.contentDescription = "${b.tvThinking.text}, ${if (open) "hide" else "show"} the steps".takeIf { more }
        val rows = if (open) steps else steps.takeLast(shownWhenClosed())
        val state = listOf(rows, open, working)
        if (state == drawn) return
        drawn = state
        val box = b.thinkingSteps
        while (box.childCount > rows.size) box.removeViewAt(box.childCount - 1)
        while (box.childCount < rows.size) ItemStepBinding.inflate(LayoutInflater.from(context), box, true)
        rows.forEachIndexed { i, line ->
            val row = ItemStepBinding.bind(box.getChildAt(i))
            val last = i == rows.lastIndex
            row.tvStep.text = line
            row.tvStep.setTextColor(ContextCompat.getColor(context, if (last && working) R.color.ink else R.color.muted))
            // Older steps fade out at the top, so that it is clear that there are more.
            row.root.alpha = if (!open && more && i == 0 && rows.size == CLOSED) 0.45f else 1f
            val sign = signOf(line)
            row.ivStep.isInvisible = sign == 0
            if (sign != 0) row.ivStep.setImageResource(sign)
        }
        box.isVisible = rows.isNotEmpty()
    }

    private fun signOf(line: String) = when {
        web.containsMatchIn(line) -> R.drawable.ic_globe
        machine.containsMatchIn(line) -> R.drawable.ic_computer
        else -> 0
    }

    private companion object {
        const val CLOSED = 3
        val web = Regex("^(?:search|brows|visit|look(?:ing|ed) up|read(?:ing)? \\w+\\.\\w)", RegexOption.IGNORE_CASE)
        val machine = Regex("^(?:run|validat|test|execut|build(?:ing)? the (?:app|project)|compil)", RegexOption.IGNORE_CASE)
    }
}
