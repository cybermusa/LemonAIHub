package com.lemonai.hub

import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * Takes a video through "Create post" of Meta Business Suite. Each step is chosen by what the page
 * shows, so it can go on from wherever it stands. The send button is pressed only when the video,
 * the text and the time on the page are the ones that were asked for.
 */
open class FacebookPoster(protected val page: Page) {

    /** The page as the app can use it. */
    interface Page {
        /** Runs one job of facebook.js and returns what it says, or null while the page cannot answer. */
        suspend fun run(job: String, arg: String = ""): JSONObject?
        /** Puts the finger on a part of the page. */
        suspend fun tap(name: String): Boolean
        /** Types into what has the focus, like a keyboard. A tab is "\t". */
        suspend fun keys(text: String)
        /** The video was handed over when the page asked for a file. */
        val given: Boolean
        /** From now on the page gets the [what], "video" or "picture", when it asks for a file. */
        fun hand(what: String) {}
        val open: Boolean
        suspend fun pause(ms: Long)
        fun note(text: String)
    }

    sealed class Result {
        class Done(val page: String) : Result()
        class Stopped(val why: String) : Result()
        /** The button was pressed, but the page did not say what became of it. */
        class Unsure(val page: String) : Result()
        /** The user has to say first on which page videos are posted. The browser is at [shown] now. */
        class Which(val shown: String) : Result()
    }

    /** The name of the page as it was last seen. It is not in every look. */
    protected var shownPage = ""

    protected class Stop(val why: String) : Exception(why)

    protected suspend fun state(): JSONObject {
        if (!page.open) throw Stop("The Facebook screen was closed, so nothing more was done.")
        return (page.run("state") ?: JSONObject()).also { now -> now.optString("page").takeIf { it.isNotBlank() }?.let { shownPage = it } }
    }

    /** Waits until [done] of the page holds, and returns that look at it. */
    protected suspend fun waitFor(seconds: Int, why: String, done: (JSONObject) -> Boolean): JSONObject {
        var left = seconds
        while (true) {
            val now = state()
            if (done(now)) return now
            if (now.optBoolean("login")) throw Stop("Facebook asks you to sign in again. Open Settings, then Facebook page.")
            if (left-- <= 0) throw Stop(why)
            page.pause(1000)
        }
    }

    protected suspend fun tap(name: String, why: String) {
        if (!page.tap(name)) throw Stop(why)
        page.pause(800)
    }

    /**
     * Posts the video that waits to be handed over, with [text], at once or planned for [at].
     * [pressing] is called just before the send button is pressed, with the name of the page.
     */
    suspend fun post(text: String, at: LocalDateTime?, pressing: (String) -> Unit): Result {
        var pressed = false
        var name = ""
        return try {
            page.note("Opening your page")
            var now = waitFor(90, "Facebook did not open.") { it.optBoolean("composer") || it.optBoolean("home") }
            if (!now.optBoolean("composer")) {
                page.pause(1500)
                tap("createPost", "I could not find Create post.")
                now = waitFor(45, "Create post did not open.") { it.optBoolean("composer") }
                page.pause(1500)
                now = state()
            }
            page.run("still")

            if (!now.optBoolean("media")) {
                page.note("Adding the video")
                if (!page.given) {
                    tap("addMedia", "I could not find Add photo/video.")
                    page.pause(1500)
                    // Sometimes a small menu comes first.
                    if (!page.given) page.tap("fromDevice")
                    waitFor(20, "Facebook did not ask for the video file.") { page.given }
                }
                now = waitFor(900, "The video did not finish uploading.") { it.optBoolean("media") }
            }

            if (!written(text)) {
                page.note("Writing the caption")
                write(text)
                if (!written(text)) {
                    tap("textbox", "I could not find the text box.")
                    write(text)
                    if (!written(text)) throw Stop("The caption could not be written.")
                }
                // Lists of hashtags that the page offers go away.
                page.run("leave")
                page.pause(500)
            }

            now = state()
            if (at != null) {
                page.note("Setting the time")
                if (!now.optBoolean("scheduled")) {
                    tap("toggle", "I could not find the switch for date and time.")
                    waitFor(15, "The switch for date and time did not turn on.") { it.optBoolean("scheduled") }
                    page.pause(1000)
                }
                setDate(at.toLocalDate())
                setTime(at.toLocalTime())
            } else if (now.optBoolean("scheduled")) {
                tap("toggle", "I could not find the switch for date and time.")
                waitFor(15, "The switch for date and time did not turn off.") { !it.optBoolean("scheduled") }
            }

            page.note("Waiting for Facebook")
            val word = if (at != null) "Schedule" else "Publish"
            now = waitFor(900, "The $word button did not become ready.") { it.optBoolean("ready") && it.optString("send") == word }
            page.pause(2000)
            // The last look before what cannot be taken back. Each part is brought into view for it.
            look("Media", "The video was not on the page any more.") { it.optBoolean("media") || it.optBoolean("attached") }
            look("Text", "The caption on the page was not the one that was written.") { written(text, it) }
            if (at != null) {
                look("Set date and time", "The date or time on the page was not the one you asked for.") {
                    it.optBoolean("scheduled") && dateOf(it.optString("date")) == at.toLocalDate() && timeOf(it.optString("time")) == at.toLocalTime()
                }
            }
            now = state()
            if (at == null && now.optBoolean("scheduled")) throw Stop("The switch for date and time was on.")
            if (now.optString("send") != word || !now.optBoolean("ready")) throw Stop("The $word button was not ready.")
            name = shownPage
            pressing(name)
            pressed = true
            page.note(if (at != null) "Scheduling" else "Publishing")
            if (!page.tap("send")) {
                pressed = false
                throw Stop("I could not press $word.")
            }
            waitFor(300, "") { it.optString("said").isNotEmpty() || (it.has("composer") && !it.optBoolean("composer")) }
            Result.Done(name)
        } catch (e: Stop) {
            if (pressed) Result.Unsure(name) else Result.Stopped(e.why)
        }
    }

    /** Looks at one part of the page until [good] holds for it, and says what was read when it never does. */
    private suspend fun look(part: String, why: String, good: suspend (JSONObject) -> Boolean) {
        page.run("show", part)
        page.pause(800)
        var now = state()
        var left = 15
        while (!good(now)) {
            if (left-- <= 0) throw Stop("$why The page reads: text \"${now.optString("text").take(60)}\", date \"${now.optString("date")}\", time \"${now.optString("time")}\".")
            page.pause(1000)
            now = state()
        }
    }

    protected suspend fun write(text: String) {
        if (state().optString("text").isNotBlank()) {
            page.run("mark", "textbox")
            page.pause(700)
        }
        page.run("write", text)
        page.pause(1500)
    }

    /** The caption is on the page: in the box of the text, or in plain sight anywhere else on it. */
    protected suspend fun written(text: String, now: JSONObject? = null) =
        hasText(now ?: state(), text) || page.run("holds", text)?.optBoolean("ok") == true

    /** The beginning and the end are enough: the page draws emoji and hashtags in its own way. */
    private fun hasText(now: JSONObject, text: String): Boolean {
        fun flat(s: String) = s.filter { it.isLetterOrDigit() }
        val shown = flat(now.optString("text"))
        val wanted = flat(text)
        return shown.contains(wanted.take(30)) && shown.contains(wanted.takeLast(15))
    }

    /** The calendar first, as a person does it, and then writing into the field. */
    protected suspend fun setDate(date: LocalDate) {
        val before = state().optString("date")
        suspend fun there() = dateOf(state().optString("date"), before) == date
        if (dateOf(before) == date) return

        tap("date", "I could not find the date field.")
        for (turn in 0..14) {
            val at = page.run("calendar", date.toString())?.optString("at").orEmpty()
            if (at !in setOf("day", "next", "previous") || !page.tap("calendar")) break
            page.pause(900)
            if (at == "day") break
        }
        page.run("leave")
        page.pause(1000)
        if (there()) return

        for (pattern in listOf(patternOf(before), "M/d/yyyy").distinct()) for (way in 0..1) {
            val written = date.format(DateTimeFormatter.ofPattern(pattern, Locale.US))
            if (!page.tap("date")) break
            page.pause(800)
            if (way == 0) page.run("fill", org.json.JSONArray().put("date").put(written).toString())
            else {
                page.run("mark", "date")
                page.keys(written)
            }
            page.keys("\n")
            page.pause(500)
            page.run("leave")
            page.pause(1200)
            if (there()) return
        }
        // The picture that goes to the chat shows the field.
        page.run("spot", "date")
        page.pause(800)
        throw Stop("The date could not be set. You asked for $date and the page reads \"${state().optString("date")}\".")
    }

    protected suspend fun setTime(time: LocalTime) {
        if (timeOf(state().optString("time")) == time) return
        val pieces = state().optString("time").count { it == ':' } == 1 && page.run("spot", "hours")?.optBoolean("found") == true
        if (pieces) {
            val twelve = page.run("spot", "meridiem")?.optBoolean("found") == true
            val hour = if (twelve) (time.hour + 11) % 12 + 1 else time.hour
            for ((part, typed) in listOfNotNull("hours" to two(hour), "minutes" to two(time.minute), if (twelve) "meridiem" to (if (time.hour < 12) "a" else "p") else null)) {
                tap(part, "I could not find the time field.")
                page.run("mark", part)
                page.keys(typed)
                page.pause(500)
            }
        } else {
            val written = time.format(DateTimeFormatter.ofPattern("hh:mm a", Locale.US))
            for (way in 0..1) {
                tap("time", "I could not find the time field.")
                // A list of times opens on some pages. The right one may be in it.
                if (page.run("option", time.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US)))?.optBoolean("ok") == true && page.tap("option")) {
                    page.pause(1000)
                    if (timeOf(state().optString("time")) == time) return
                    tap("time", "I could not find the time field.")
                }
                if (way == 0) page.run("fill", org.json.JSONArray().put("time").put(written).toString())
                else {
                    page.run("mark", "time")
                    page.keys(written)
                }
                page.keys(if (way == 0) "\t" else "\n")
                page.pause(1000)
                if (timeOf(state().optString("time")) == time) return
            }
        }
        page.run("leave")
        page.pause(1200)
        if (timeOf(state().optString("time")) != time) {
            page.run("spot", "hours")
            page.pause(800)
            throw Stop("The time could not be set. You asked for $time and the page reads \"${state().optString("time")}\".")
        }
    }

    private fun two(n: Int) = n.toString().padStart(2, '0')

    companion object {
        private val patterns = listOf("MMM d, yyyy", "MMMM d, yyyy", "d MMM yyyy", "d MMM, yyyy", "d MMMM yyyy")

        /** How the page writes its dates. Numbers alone are month first, unless the first is too big for a month. */
        fun patternOf(shown: String): String {
            val s = shown.trim()
            patterns.firstOrNull { parse(s, it) != null }?.let { return it }
            val first = Regex("^(\\d{1,2})/(\\d{1,2})/\\d{4}$").find(s)?.groupValues?.get(1)?.toInt()
            return if (first != null && first > 12) "d/M/yyyy" else if (first != null) "M/d/yyyy" else "MMM d, yyyy"
        }

        private fun parse(s: String, pattern: String) = try {
            LocalDate.parse(s, DateTimeFormatter.ofPattern(pattern, Locale.US))
        } catch (_: DateTimeParseException) {
            null
        }

        /** The date that [shown] means, written the way [like] is. */
        fun dateOf(shown: String, like: String = shown) = parse(shown.trim(), patternOf(like)) ?: parse(shown.trim(), patternOf(shown))

        fun timeOf(shown: String): LocalTime? {
            val m = Regex("^\\s*(\\d{1,2}):(\\d{2})\\s*([AaPp])?\\.?[Mm]?\\.?\\s*$").find(shown) ?: return null
            var hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].toInt()
            val half = m.groupValues[3].lowercase(Locale.US)
            if (half.isNotEmpty()) {
                if (hour !in 1..12) return null
                hour = hour % 12 + if (half == "p") 12 else 0
            }
            return if (hour > 23 || minute > 59) null else LocalTime.of(hour, minute)
        }
    }
}
