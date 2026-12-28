package com.lemonai.hub

/** What an AI says about its work while it is thinking, one line for each step. */
object Thoughts {
    private const val MOST = 80
    private val general = Regex(
        "^(?:still )?(?:thinking|working|reasoning|loading|generating|just a (?:sec|moment|second))(?: (?:it through|on it|hard|deeply|longer for a better answer))?\\W*$",
        RegexOption.IGNORE_CASE
    )
    private val clock = Regex("\\d+\\s*(?:%|(?:s|m|h|secs?|mins?|seconds?|minutes?)\\b)", RegexOption.IGNORE_CASE)

    /** Says no more than that the AI is at work. */
    fun isGeneral(line: String) = general.matches(line.trim())

    /**
     * Pages often show only the newest steps, so the [known] ones are kept and what is new in
     * [shown] comes after them. A line that grows or counts the seconds stays one line.
     */
    fun add(known: List<String>, shown: List<String>): List<String> {
        val out = known.toMutableList()
        for (line in shown) {
            if (isGeneral(line) || line in out) continue
            val still = clock.replace(line, "#")
            val same = if (still == line) -1 else out.indexOfLast { clock.replace(it, "#") == still }
            val last = out.lastOrNull()
            when {
                same >= 0 -> out[same] = line
                last != null && last.length >= 4 && line.startsWith(last.trimEnd('.', '…')) -> out[out.size - 1] = line
                else -> out.add(line)
            }
        }
        return if (out == known) known else out.takeLast(MOST)
    }
}
