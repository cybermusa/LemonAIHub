package com.lemonai.hub

/** Cuts a GitHub Actions log of a thousand lines down to what explains the failure. */
object BuildLog {

    private val stamp = Regex("^\\uFEFF?\\d{4}-\\d\\d-\\d\\dT[\\d:.]+Z ?")
    private val colour = Regex("\\u001B\\[[\\d;]*[A-Za-z]")
    private val runnerPath = Regex("(?:file://)?/home/runner/work/[^/\\s]+/[^/\\s]+/")
    private val problem = Regex(
        "^e: |^ERROR|##\\[error]|\\berror:|\\bError: |: error\\b|\\berror (?:TS|CS)\\d+|^FAILURE|npm ERR!|npm error|" +
            "^Traceback|^\\w*(?:Error|Exception): |^AssertionError|FAILED$|^\\s*(?:symbol|location):"
    )
    private const val MAX_CHARS = 7000

    fun clean(log: String): List<String> =
        log.lines().map { it.replace(stamp, "").replace(colour, "").replace(runnerPath, "").trimEnd() }

    fun summarize(log: String): String {
        val all = clean(log)
        // The clean-up steps after the failure only hide it.
        val end = all.indexOfFirst { it.startsWith("##[error]") }.let { if (it < 0) all.size else it + 1 }
        val lines = all.take(end)
        val out = LinkedHashSet<String>()
        lines.forEachIndexed { i, line ->
            if (line.startsWith("> Task") || !problem.containsMatchIn(line)) return@forEachIndexed
            out.add(line)
            // Compilers often show the code in question under the message.
            if (!line.startsWith("e: ")) lines.drop(i + 1).take(2).filter { it.isNotBlank() && !it.startsWith("> Task") }.forEach(out::add)
        }
        var at = lines.indexOfFirst { it.startsWith("* What went wrong") }
        while (at >= 0) {
            val stop = (at until lines.size).firstOrNull { lines[it].startsWith("* Try:") } ?: minOf(lines.size, at + 25)
            lines.subList(at, stop).filter { it.isNotBlank() }.take(25).forEach(out::add)
            at = (stop until lines.size).firstOrNull { lines[it].startsWith("* What went wrong") } ?: -1
        }
        if (out.size < 4) lines.filter { it.isNotBlank() }.takeLast(50).forEach(out::add)
        val text = out.joinToString("\n") { it.take(400) }
        return if (text.length <= MAX_CHARS) text
        else text.take(MAX_CHARS * 2 / 3).substringBeforeLast('\n') + "\n[...]\n" + text.takeLast(MAX_CHARS / 3).substringAfter('\n')
    }

    /** The first real error, short enough for one line in the chat. */
    fun headline(report: String): String =
        (report.lines().firstOrNull { it.startsWith("e: ") } ?: report.lines().firstOrNull { problem.containsMatchIn(it) }
            ?: report.lines().firstOrNull { it.isNotBlank() }.orEmpty())
            .removePrefix("e: ").removePrefix("##[error]").trim().take(220)
}
