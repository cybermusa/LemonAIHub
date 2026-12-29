package com.lemonai.hub

import java.util.Locale

/**
 * A motion graphics video as a page that is made of scenes. One AI sets the look and writes the first
 * scene, another one writes the others one by one, and this puts them together. The page draws itself
 * with the motion kit of the app, [KIT].
 */
object Film {
    /** The file with the motion kit. It is in the assets, and beside every page that uses it. */
    const val KIT = "lime-motion.js"

    data class Scene(val name: String, val start: Double, val end: Double) {
        val times get() = "${short(start)} to ${short(end)} s"
    }

    private val pageStart = Regex("<!doctype html|<html[\\s>]", RegexOption.IGNORE_CASE)
    private val list = Regex("SCENES\\s*:\\s*([^\\n]*)")
    private val entry = Regex("([\\w-]+)\\s+(\\d+(?:\\.\\d+)?)\\s*s?\\s*(?:-|\u2013|to)\\s*(\\d+(?:\\.\\d+)?)")
    private val sceneName = Regex("\\bLime\\s*\\.\\s*scene\\s*\\(\\s*\\{\\s*[\"']?name[\"']?\\s*:\\s*[\"'`]([^\"'`]+)[\"'`]")
    private val anyScene = Regex("\\bLime\\s*\\.\\s*(?:scene|video)\\s*\\(")
    private val script = Regex("<script\\b(?![^>]*\\bsrc=)[^>]*>([\\s\\S]*?)</script>", RegexOption.IGNORE_CASE)
    private val sceneScript = Regex("<script\\b[^>]*\\bdata-scene=[\"']([^\"']*)[\"'][^>]*>[\\s\\S]*?</script>[ \\t]*\\n?", RegexOption.IGNORE_CASE)

    private fun short(n: Double) = if (n == Math.floor(n)) n.toInt().toString() else String.format(Locale.US, "%.2f", n).trimEnd('0')
    /** The kit makes the same names out of them. */
    private fun plain(name: String) = name.trim().replace(Regex("[^A-Za-z0-9_-]"), "-")

    private fun codeIn(text: String) = MarkdownText.parse(text).filterIsInstance<MarkdownText.Code>()

    /** A complete page of a video. */
    fun isFilm(code: String) = KIT in code && pageStart.containsMatchIn(code) && anyScene.containsMatchIn(code) && code.trimEnd().endsWith("</html>", true)

    /** What a card says about the video. */
    fun facts(page: String): String {
        val all = planned(page)
        val ready = all.size - missing(page).size
        val seconds = all.maxOfOrNull { it.end } ?: return "Motion graphics video"
        return if (ready == all.size) "${short(seconds)} seconds, ${all.size} ${if (all.size == 1) "scene" else "scenes"}" else "$ready of ${all.size} scenes ready"
    }

    /** The page of the video in an answer. */
    fun pageIn(text: String): String? =
        if (KIT !in text) null else codeIn(text).lastOrNull { KIT in it.body && pageStart.containsMatchIn(it.body) && anyScene.containsMatchIn(it.body) }?.body

    /** The scenes that the plan wants. */
    fun planned(page: String): List<Scene> = entry.findAll(list.find(page)?.groupValues?.get(1).orEmpty())
        .map { Scene(plain(it.groupValues[1]), it.groupValues[2].toDouble(), it.groupValues[3].toDouble()) }.filter { it.end > it.start }.distinctBy { it.name }.toList()

    fun made(code: String): Set<String> = sceneName.findAll(code).map { plain(it.groupValues[1]) }.toSet()

    fun missing(page: String): List<Scene> = made(page).let { there -> planned(page).filter { it.name !in there } }

    /** The code of scenes in an answer, however the AI packed it. */
    fun scriptsIn(answer: String): List<String> = codeIn(answer).flatMap { c ->
        if (Regex("<script\\b", RegexOption.IGNORE_CASE).containsMatchIn(c.body)) script.findAll(c.body).map { it.groupValues[1] }.toList() else listOf(c.body)
    }.map { it.trim() }.filter { anyScene.containsMatchIn(it) }

    /** Puts scenes into the page. A scene that is there already gives way to the new one with its name. */
    fun put(page: String, scripts: List<String>): String {
        var out = page
        for (code in scripts) {
            val names = made(code).ifEmpty { setOf("video") }
            out = sceneScript.replace(out) { m -> if (m.groupValues[1].split(' ').map(::plain).all { it in names }) "" else m.value }
            // The braces keep the names inside a scene away from those of the other scenes.
            val one = "<script data-scene=\"${names.joinToString(" ")}\">\n{\n${code.replace("</script", "<\\/script", ignoreCase = true)}\n}\n</script>\n"
            val at = out.lastIndexOf("</body>", ignoreCase = true).takeIf { it >= 0 } ?: out.lastIndexOf("</html>", ignoreCase = true).takeIf { it >= 0 } ?: out.length
            out = out.substring(0, at).trimEnd() + "\n" + one + out.substring(at)
        }
        return out
    }

    fun message(page: String, words: String = "") = (if (words.isBlank()) "" else "${words.trim()}\n\n") + "```html\n${page.trimEnd()}\n```"

    /** What an answer says beside its code. */
    fun wordsOf(answer: String) = Crew.withoutEnd(answer).replace(Regex("(?m)^[ \\t]*(`{3,})[^\\n]*\\n[\\s\\S]*?^[ \\t]*\\1[ \\t]*$"), "").replace(Regex("\\n{3,}"), "\n\n").trim()

    /** One file that also works where the kit is not beside it. */
    fun alone(code: String, kit: () -> String): String =
        if (KIT !in code) code else Regex("<script\\b[^>]*\\bsrc=[\"'][^\"']*${Regex.escape(KIT)}[\"'][^>]*>\\s*</script>", RegexOption.IGNORE_CASE)
            .replace(code) { "<script>\n${kit().replace("</script", "<\\/script", ignoreCase = true)}\n</script>" }

    // ---------------------------------------------------------------- what the AIs have to know

    private const val VOICE = "If the user sent a voiceover, an SRT file or times, every scene and every word on the screen follows those exact times, and no word is seen before it is spoken. "

    private const val LEVEL = "\n\nTHE LEVEL. It has to look like the launch video of a leading software company, not like a slide show:\n" +
        "- One idea in each scene, and one thing that is clearly the biggest. A headline has 2 to 6 words. Leave generous empty space, and keep 100 px free at the edges.\n" +
        "- Show things instead of describing them: a real looking app window with believable names and numbers, a chart that grows, a cursor that clicks and something that answers. Never only words on a background, and never plain boxes with an emoji.\n" +
        "- Things come in one after the other, 0.06 to 0.15 s apart, the most important first. They come fast and settle softly. Something always moves a little: a slow camera from zoom 1 to 1.05, a value that counts, a card that floats.\n" +
        "- Depth: big things in front, soft light behind, small tilts, real shadows. One accent colour, used for what matters.\n" +
        "- Every scene has another composition: centred, split in two, a close-up, a wide view. Change how a scene comes in, but keep to two or three kinds.\n" +
        "- Words are on the screen long enough to be read twice.\n"

    /** How the kit is used. Kept in step with assets/lime-motion.js. */
    private const val GUIDE = "\n\nTHE MOTION KIT. The page loads $KIT, which LimeAI puts beside it. It draws every moment from the time alone, loads the fonts, scales the stage to the screen and gives window.duration and window.renderAt(seconds). " +
        "Use no other library, no timers, no requestAnimationFrame, no CSS animation or transition, and no Math.random or Date.\n" +
        "Lime.video({width:1920,height:1080,font:'Inter',fonts:['Another Google font'],lang:'en',colours:{bg,ink,muted,accent,accent2,card,line,good},background:{glow:['#6d7cff66','#b57bff55'],pattern:'none|grid|dots',grain:.35,shade:.34},css:'rules for the whole video'}); " +
        "All sizes are pixels of this stage. Colours are written as #hex and are there in CSS as var(--bg), var(--ink), var(--muted), var(--accent), var(--accent2), var(--card), var(--line), var(--good). Light colours work as well as dark ones.\n" +
        "Lime.scene({name:'hook',start:0,end:4,into:'zoom',html:ui=>`...`,draw(m){...}}); name is one word. into is how it comes in over the scene before: cut, fade, blur, zoom, push, rise, wipe or iris (0.7 s). html is the finished look of the scene, as it stands when everything has arrived. draw(m) moves it there.\n" +
        "In draw every time is in seconds from the start of the scene. [what] is a CSS selector inside the scene.\n" +
        "- m.to(what,{at:.4,for:.8,ease:'out',stagger:.08,from:{y:60,opacity:0},to:{...}}) Without to it goes to the finished look. Values: x y scale scaleX scaleY rotate tiltX tiltY opacity blur bright glow hideLeft hideRight hideTop hideBottom (percent hidden), and CSS such as width or color. Call it again for a later movement of the same thing.\n" +
        "- m.text(what,{at:.3,style:'rise|mask|blur|pop|type',by:'words|letters|lines',stagger:.06,for:.9}) brings in words one after the other. m.leave(what,{at:3.2,for:.5}) takes something away.\n" +
        "- m.count(what,{at:1,for:1.6,from:0,to:84250,prefix:'$',suffix:'',decimals:0}) counts. m.line('path',{at:.5,for:1.2}) draws lines of an SVG. m.float(what,{y:10,every:5}) lets something hover.\n" +
        "- m.camera([{zoom:1},{at:2.5,for:1.4,x:36,y:40,zoom:1.5}]) moves the view, x and y in percent of the picture. m.cursor([{at:1,x:1500,y:900},{at:2,on:'#buy',click:true}]) moves a mouse pointer.\n" +
        "- m.t is the time in the scene, m.p goes from 0 to 1, m.at(start,length,ease) gives 0 to 1 for a value of your own, and m.random(n) always gives the same number for n.\n" +
        "Easing: linear in out inOut soft back spring.\n" +
        "Classes: center (fills the picture, everything in the middle), row, col, card, glass, pill, button, gradient (coloured words), accent, muted. h1 is 132 px, h2 88, h3 48, p 38.\n" +
        "Parts, all as HTML text: ui.icon(name,size), ui.browser({id,url,width,height,body}), ui.phone({body}) of 460 by 950 px, ui.stat({id,label,value,change}) with small, strong and em inside, ui.toast({id,icon,title,text}), ui.face({name,size}), ui.chart({id,values,width,height}) with .l-line, .l-area and .l-dot inside, ui.bars({id,values,height}) with .l-bar inside. Each takes class and style too.\n" +
        "Icons: check bolt chart trend user users bell mail lock search play arrow star heart clock card cart cloud code globe shield spark gear layers calendar chat plus close phone image link.\n"

    private const val SAMPLE = "```\n<!DOCTYPE html>\n<html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>Name of the video</title>\n" +
        "<!-- SCENES: hook 0-4 | app 4-10 | end 10-14 -->\n<script src=\"$KIT\"></script></head><body>\n<script>Lime.video({ ... });</script>\n" +
        "<script data-scene=\"hook\">\nLime.scene({name:'hook',start:0,end:4,html:ui=>`<div class=\"center\"><div class=\"pill\" id=\"tag\">New</div><h1 style=\"margin-top:44px\">Numbers, <span class=\"gradient\">finally clear</span></h1></div>`,\n" +
        " draw(m){ m.to('#tag',{at:.2,from:{y:30,opacity:0}}); m.text('h1',{at:.4,style:'mask'}); m.camera([{zoom:1},{at:0,for:4,zoom:1.05,ease:'linear'}]); }});\n</script></body></html>\n```\n"

    private const val PLACE = "Write the code as a normal code block in the answer itself, not in Canvas, not as an artifact and not as a file. "

    val PLAN = "You are the director of a professional motion graphics video. Your answer has two parts.\n" +
        "1. The plan, short and clear, because the user reads it before the work goes on: the idea, the length, the style, and for every scene its name, its start and end in seconds, what is seen, how it moves, the exact words on the screen and how it goes over to the next scene. $VOICE" +
        "Ask for a picture only where a drawn one is not enough, all in one style.\n" +
        "2. One code block with the page of the video: the colours, the fonts and the background, the list of all scenes in the comment SCENES, and the complete code of the first scene only. " +
        "The first scene is the sample that the next AI has to match in every other scene, so make it as beautiful as you can, and draw it with code alone. Do not write the other scenes. " + PLACE +
        "This is the form:\n\n" + SAMPLE + LEVEL + GUIDE

    /** The whole video at once, when the plan came without a page. */
    val CODE = "Write the complete code of the video as one HTML page with every scene, exactly as planned. $VOICE" + PLACE +
        "Use the pictures by their exact file names, as files beside the page. This is the form, with a script of its own for every scene:\n\n" + SAMPLE + LEVEL + GUIDE

    val SCENES = "The page in the plan has the look of the video and its first scene. That scene is the level that every other one has to reach: the same colours, fonts, sizes, depth and rhythm. " +
        "You write the other scenes, one in each answer, and LimeAI puts them into the page and tells you which one comes next. " +
        "So take all the time that one scene needs. $VOICE" + PLACE + "Use the pictures by their exact file names, as files beside the page." + LEVEL + GUIDE

    val CHANGE_SHORT = "The page of the video exists already. Change it as the user wants, and nothing else. If the user names no change, make the weakest scenes better. " + scenesOnly("changes") + PLACE

    val CHANGE = CHANGE_SHORT + LEVEL + GUIDE

    const val CHECK = "You are the art director, and you are strict. The attached pictures show every scene as it really looks, each at two moments, with its name and its time. Look at every single one. " +
        "Does it look like the launch video of a leading software company? Is something empty, crowded, too small, cut off, badly placed or plain? Are the scenes of one kind with the first one, and are the words, times and pictures those of the plan? " +
        "For everything that has to change, name the scene and say exactly how it should be instead, with numbers for size, place, colour and time. Leave alone what is good."

    private fun scenesOnly(verb: String) = "Send only the scenes that you ${if (verb == "changes") "change" else verb}, each one whole as a Lime.scene call with its old name, in a code block of its own. LimeAI puts them into the page in place of the old ones. " +
        "For colours, fonts or the background send a new Lime.video call. "

    fun firstOrder(s: Scene) = "\n\nNow write only the scene \"${s.name}\", ${s.times}, as one code block with one Lime.scene call. Write nothing else."

    fun nextOrder(s: Scene, at: Int, last: Boolean) = "Now write only the scene \"${s.name}\", ${s.times}, as the plan has it${if (last) ". It is the last one, so it has to stay in mind" else ""}. " +
        "The same look and the same level as the first scene, but another composition than the scene before. One code block with one Lime.scene call, nothing else.${Crew.HOW_TO_END}\n[Scene-$at]"

    fun again(s: Scene, at: Int) = "There was no code of a scene in your answer. Decide everything open yourself, and write the scene \"${s.name}\", ${s.times}, as one code block with one Lime.scene call. $PLACE${Crew.HOW_TO_END}\n[Scene-$at-again]"

    fun repair(s: Scene, at: Int, problems: List<String>) = "LimeAI ran the scene \"${s.name}\" and found this:\n\n${problems.joinToString("\n") { "- $it" }}\n\n" +
        "Correct it, and send the whole scene again as one code block with one Lime.scene call.${Crew.HOW_TO_END}\n[Scene-$at-fix]"

    val FIX = "Fix every point. " + scenesOnly("fix") + PLACE

    /** What the app saw, for the AI that checks. */
    fun seen(problems: List<String>, sheets: Int): String = buildString {
        append("\n\nLimeAI ran the video.")
        append(if (sheets > 0) " The pictures of the scenes are attached." else " Pictures could not be taken this time, so judge by the code.")
        if (problems.isEmpty()) append(" It ran without a mistake.")
        else append(" It noticed this, which has to be fixed unless it is meant to be so:\n").append(problems.joinToString("\n") { "- $it" })
    }
}
