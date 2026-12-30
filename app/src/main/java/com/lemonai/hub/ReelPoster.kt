package com.lemonai.hub

import org.json.JSONObject
import java.time.LocalDateTime
import java.util.Locale

/**
 * Takes a video through "Create post" of facebook.com, where a page can give its reel a thumbnail.
 * It goes from window to window by what each one is, so it can go on from wherever it stands. Nothing
 * is posted unless the browser acts as the page [wanted].
 */
class ReelPoster(page: Page, private val wanted: String, private val label: Boolean) : FacebookPoster(page) {

    private fun JSONObject.step() = optString("step")

    /** Taps [name] and waits until the window is another one. A second tap comes only when nothing happened. */
    private suspend fun leave(step: String, name: String, why: String) {
        for (round in 0..1) {
            tap(name, why)
            for (tick in 0 until 20) {
                val now = state()
                if (now.has("step") && now.step() != step) {
                    page.pause(1500)
                    return
                }
                page.pause(1000)
            }
        }
        throw Stop(why)
    }

    /** The page asks for a file after a tap on [name]. */
    private suspend fun give(what: String, name: String, why: String) {
        if (page.given) return
        suspend fun asked(seconds: Int): Boolean {
            for (tick in 0 until seconds * 2) {
                if (page.given) return true
                page.pause(500)
            }
            return page.given
        }
        // The button by its name, by its place, and pressed from inside. Each may only have opened the place
        // for files, whose own field is tried next. A page opens files only for a finger, so a tap comes first.
        for (round in 0..1) for (way in listOf(name, name + "2", "")) {
            if (way.isNotEmpty()) {
                if (!page.tap(way)) continue
            } else {
                page.run("leave")
                page.tap("textbox")
                page.pause(300)
                page.run("press", name)
            }
            if (asked(3)) return
            page.run("file", what)
            if (asked(2)) return
        }
        throw Stop(why)
    }

    /** The browser has to act as the right page before anything else is done. */
    private suspend fun beThePage() {
        fun JSONObject.isIt() = optString("who").trim().equals(wanted.trim(), ignoreCase = true)
        if (state().isIt()) return
        page.note("Switching to $wanted")
        tap("profile", "I could not find the profile menu of Facebook.")
        page.pause(2500)
        if (!page.tap("who:$wanted")) {
            tap("allProfiles", "$NO_PAGE \"$wanted\" in the profile menu of Facebook. $NAME_IT")
            page.pause(4000)
            tap("who:$wanted", "$NO_PAGE \"$wanted\" among your profiles on Facebook. $NAME_IT")
        }
        waitFor(60, "Facebook did not switch to $wanted.") { it.isIt() }
        page.pause(3000)
        // Facebook opened anew for that, and the page may zoom again.
        page.run("still")
        page.pause(500)
    }

    /**
     * Posts the video with [text], at once or planned for [at]. With [picture] it gets its own
     * thumbnail. [pressing] is called just before the last button is pressed.
     */
    suspend fun post(text: String, at: LocalDateTime?, picture: Boolean, pressing: (String) -> Unit): Result {
        var pressed = false
        return try {
            page.note("Opening your page")
            var now = waitFor(90, "Facebook did not open.") { it.optString("who").isNotBlank() || it.step().isNotEmpty() }
            page.pause(2000)
            if (wanted.isBlank()) return Result.Which(state().optString("who"))
            page.run("still")
            page.pause(500)
            if (state().step().isEmpty()) beThePage()
            else if (!state().optString("who").equals(wanted, ignoreCase = true)) throw Stop("The open window is not the one of $wanted.")
            val windows = state().let { if (it.step().isEmpty()) it.optInt("windows") else 0 }

            var hasPicture = !picture
            var hasTime = at == null
            var steps = 0
            while (true) {
                if (++steps > 20) throw Stop("The windows of Facebook did not come in the order I know.")
                now = state()
                when (now.step()) {
                    "" -> leave("", "mind", "Create post did not open.")
                    "post" -> {
                        page.note("Adding the video")
                        if (!now.optBoolean("media")) {
                            page.hand("video")
                            give("video", "addVideo", "Facebook did not ask for the video file.")
                            waitFor(120, "The video did not appear in the post.") { it.optBoolean("media") || it.optBoolean("next") }
                        }
                        uploaded()
                        waitFor(300, "Next did not become ready.") { it.optBoolean("next") }
                        leave("post", "next", "The window after Create post did not open.")
                    }
                    "edit" -> {
                        waitFor(300, "Next did not become ready.") { it.optBoolean("next") }
                        leave("edit", "next", "The window Reel settings did not open.")
                    }
                    "thumb" -> {
                        thumbnail()
                        hasPicture = true
                    }
                    "schedule" -> {
                        if (at == null) throw Stop("The window for a planned time was open, but this one is to be posted now.")
                        page.note("Setting the time")
                        setDate(at.toLocalDate())
                        setTime(at.toLocalTime())
                        val set = state()
                        if (dateOf(set.optString("date")) != at.toLocalDate() || timeOf(set.optString("time")) != at.toLocalTime()) {
                            throw Stop("The date or time was not the one you asked for. The page reads \"${set.optString("date")}\", \"${set.optString("time")}\".")
                        }
                        leave("schedule", "later", "The planned time could not be saved.")
                        hasTime = true
                    }
                    "settings" -> when {
                        !hasPicture -> {
                            page.note("Setting the thumbnail")
                            page.hand("picture")
                            leave("settings", "editThumb", "I could not find Edit on the picture of the reel.")
                        }
                        !written(text) -> {
                            page.note("Writing the caption")
                            write(text)
                            if (!written(text)) {
                                tap("textbox", "I could not find the text box.")
                                write(text)
                                if (!written(text)) throw Stop("The caption could not be written.")
                            }
                            page.run("leave")
                            page.pause(800)
                        }
                        !hasTime -> leave("settings", "scheduling", "Scheduling options did not open.")
                        else -> break
                    }
                }
            }

            if (now.optBoolean("ai") != label) {
                tap("aiLabel", "I could not find the switch for the AI label.")
                waitFor(10, "The AI label did not switch.") { it.optBoolean("ai") == label }
            }
            page.note("Waiting for Facebook")
            uploaded()
            now = waitFor(900, "The last button did not become ready.") { it.step() == "settings" && it.optBoolean("ready") }
            page.pause(1500)
            // The last look before what cannot be taken back.
            now = state()
            if (now.step() != "settings" || !now.optBoolean("ready")) throw Stop("The last button was not ready.")
            if (!written(text)) throw Stop("The caption on the page was not the one that was written.")
            if (now.optBoolean("boost")) throw Stop("Boost post is switched on. That costs money, so I pressed nothing.")
            if (!shownPage.equals(wanted, ignoreCase = true)) throw Stop("This is not the page $wanted.")
            val planned = now.optString("planned")
            if (at == null && !isNow(planned)) throw Stop("The page has a planned time, \"$planned\", but this one is to be posted now.")
            if (at != null && !isPlanned(planned, at)) throw Stop("The planned time on the page is not the one you asked for. It reads \"$planned\".")
            val saidBefore = now.optString("said")
            pressing(shownPage)
            pressed = true
            page.note(if (at != null) "Scheduling" else "Publishing")
            if (!page.tap("send")) {
                pressed = false
                throw Stop("I could not press ${now.optString("send")}.")
            }
            var gone = 0
            waitFor(240, "") {
                gone = if (it.has("step") && it.step().isEmpty() && it.optInt("windows") <= windows) gone + 1 else 0
                it.optString("said").let { said -> said.isNotEmpty() && said != saidBefore } || gone >= 4
            }
            // What Facebook still sends would be lost with the page.
            page.note("Finishing")
            page.pause(20_000)
            Result.Done(shownPage)
        } catch (e: Stop) {
            if (pressed) Result.Unsure(shownPage) else Result.Stopped(e.why)
        }
    }

    /** Waits for the end of the upload where the window shows it. One that does not move is not waited for. */
    private suspend fun uploaded() {
        page.pause(2000)
        var last = -1
        var still = 0
        for (tick in 0 until 1200) {
            val now = state().optInt("percent", -1)
            if (now !in 0..99) return
            still = if (now == last) still + 1 else 0
            if (still >= 90) return
            last = now
            page.note("Uploading the video ($now%)")
            page.pause(1000)
        }
    }

    private suspend fun thumbnail() {
        page.note("Setting the thumbnail")
        val before = state().optString("cover")
        page.hand("picture")
        give("picture", "upload", "Facebook did not ask for the thumbnail.")
        // The new picture takes the place of the old one. Where that cannot be seen, some time has to do.
        var left = 25
        while (left-- > 0 && state().optString("cover") == before) page.pause(1000)
        page.pause(2500)
        waitFor(60, "The thumbnail could not be saved.") { it.optBoolean("save") }
        leave("thumb", "save", "The thumbnail could not be saved.")
    }

    companion object {
        private const val NO_PAGE = "There is no page called"
        private const val NAME_IT = "Write \"page\" and its name exactly as Facebook shows it."
        private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

        fun isNow(planned: String) = planned.isBlank() || Regex("\\bnow\\b", RegexOption.IGNORE_CASE).containsMatchIn(planned)

        /** Whether the words under "Scheduling options" are [at]. The day may be said as "tomorrow", or be left out. */
        fun isPlanned(planned: String, at: LocalDateTime): Boolean {
            val said = planned.replace(Regex("[\\u00a0\\u202f\\s]+"), " ")
            val clock = Regex("\\d{1,2}:\\d{2}( ?[AaPp]\\.?[Mm])?").find(said) ?: return false
            if (dropDots(clock.value).let(FacebookPoster::timeOf) != at.toLocalTime()) return false
            val rest = said.removeRange(clock.range).lowercase(Locale.US)
            val slashed = Regex("(\\d{1,2})/(\\d{1,2})").find(rest)
            if (slashed != null) return slashed.groupValues.drop(1).map { it.toInt() }.toSet() == setOf(at.monthValue, at.dayOfMonth)
            val month = months.indexOfFirst { Regex("\\b$it").containsMatchIn(rest) } + 1
            if (month > 0 && month != at.monthValue) return false
            val days = Regex("(?<!\\d)\\d{1,2}(?!\\d)").findAll(rest).map { it.value.toInt() }.toList()
            return days.isEmpty() || at.dayOfMonth in days
        }

        private fun dropDots(s: String) = s.replace(".", "")
    }
}
