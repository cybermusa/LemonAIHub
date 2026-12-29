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

    private val measure = Regex("\\b(width|height)\\s*:\\s*(\\d{3,4})")

    /** Higher than wide, for Reels and Shorts. */
    fun isTall(page: String): Boolean {
        val at = page.indexOf("Lime.video").takeIf { it >= 0 } ?: return false
        val said = measure.findAll(page.substring(at, minOf(page.length, at + 300))).map { it.groupValues[1] to it.groupValues[2].toInt() }.toList().distinctBy { it.first }.toMap()
        return (said["height"] ?: 1080) > (said["width"] ?: 1920)
    }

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
    fun wordsOf(answer: String) = Crew.withoutEnd(answer).replace(Regex("(?m)^[ \\t]*(`{3,})[^\\n]*\\n[\\s\\S]*?^[ \\t]*\\1[ \\t]*$"), "").replace(label, "").replace(Regex("\\n{3,}"), "\n\n").trim()

    /** Sites write the name of the language over a block of code. */
    private val label = Regex("(?mi)^[ \\t]*(?:javascript|typescript|js|html|css|code snippet|code)[ \\t]*$")

    /** One file that also works where the kit is not beside it. */
    fun alone(code: String, kit: () -> String): String =
        if (KIT !in code) code else Regex("<script\\b[^>]*\\bsrc=[\"'][^\"']*${Regex.escape(KIT)}[\"'][^>]*>\\s*</script>", RegexOption.IGNORE_CASE)
            .replace(code) { "<script>\n${kit().replace("</script", "<\\/script", ignoreCase = true)}\n</script>" }

    // ---------------------------------------------------------------- what the AIs have to know

    private const val VOICE = "If the user sent a voiceover, an SRT file or times, every scene and every word on the screen follows those exact times, and no word is seen before it is spoken. "

    /** The finished designs of the kit. Kept in step with assets/lime-motion.js. */
    private const val DESIGNS = "\n\nTHE KIT. The page loads $KIT, which LimeAI puts beside it. It has finished designs, made by a designer: places, sizes, fonts and movement are right already, and every design has several arrangements that change from video to video. You choose the design, and you write the words and numbers.\n" +
        "Lime.video({width:1920,height:1080,style:'midnight',lang:'en',colours:{bg:'#07080f',accent:'#7c86ff',accent2:'#c48bff'}}); is the look of the video. 1080 by 1920 is for Reels, Shorts and TikTok. " +
        "style brings fonts, colours and light: midnight (dark violet), sky (bright blue), aurora (dark green), ember (dark and warm), paper (bright and warm), lime (black and fresh green). " +
        "With colours you set your own, as #hex, and everything else follows from these three. Use the colours of the user or the brand. If none are named, choose those that fit the subject: warm ones for food, blue for a bank, green for nature, bright ones for children. Give no fonts and no css.\n" +
        "Lime.scene({name:'hook',use:'title',start:0,end:3,kicker:'New',title:'Numbers, *finally clear*',text:'One dashboard for the whole team'}); name is one word, use is the design. Words between stars get the colours. The designs and what they take, an item is {icon,title,text}:\n" +
        "- title: kicker, title, text, icon. The opening.\n" +
        "- words: words:['No paper','No stress','Just Flowly']. 2 to 5 strong words, one after the other, about 0.9 s each.\n" +
        "- problem: title, items (4). What annoys people today, as messages that fly in.\n" +
        "- app: title, app:{name,icon,nav:['Overview','Customers','Payments'],title:'Today',action:'Send report',stats:[{label,value:'$84,250',change:'+24%'}],chart:{title,change,values:[3,4,6,5,8,11]},list:'New payments',rows:[{name:'Nadia Khan',text:'Team plan',value:'$510'}]}, focus:'action|number|chart|rows', done:{title:'Report sent',text:'3 people got it'}. The product in a window: 3 stats, a chart, 3 rows. The camera goes close to focus. With action the button is pressed and done appears. Needs 5 s.\n" +
        "- phone: kicker, title, text, phone:{title,label,value:'$12,480',change,chart:{title,bars:[4,6,5,8,12]},rows:[{icon,name,text,value}]}, notes (2 items). The product on a phone. 3.6 s.\n" +
        "- number: label, value:'32 hours', text, values. One great number that counts up.\n" +
        "- cards: title, items (3 or 4). What it can do.\n" +
        "- steps: title, items (3, without icon). How it works.\n" +
        "- compare: title, before:{title,items:['','','']}, after:{title,items:['','','']}. Short lines that answer each other.\n" +
        "- quote: text, person, role. Only words that the user gave you.\n" +
        "- orbit: kicker, title, text, icon, icons:['mail','card','users','chart','bell','calendar']. Everything that is connected.\n" +
        "- chart: title, value, change, values for a line or bars for columns (6 to 9).\n" +
        "- goal: kicker, title, text, value:87, label. A percentage.\n" +
        "- end: brand, icon, title, button, url. The last scene.\n" +
        "Icons: check bolt chart trend user users bell mail lock search play arrow star heart clock card cart cloud code globe shield spark gear layers calendar chat plus close phone image link.\n" +
        "What makes it good: 5 to 8 scenes of 2.6 to 5 s, a clear story from the problem to the answer to the button, and never the same design twice in a row. A title has 2 to 5 words and is said the way people talk. A text has up to 8 words, an item title 1 to 3. Names and numbers in the product are believable, fit together and are in the language of the video. Do not claim facts about a real company that the user did not give you. No emoji.\n"

    /** Scenes that are drawn freely. Kept in step with assets/lime-motion.js. */
    private const val GUIDE = "\nA SCENE OF YOUR OWN is for what no design can show, such as a story, a figure, a map, a lesson or a special wish of the user. Then leave out use and draw it:\n" +
        "Lime.scene({name:'river',start:0,end:4,into:'zoom',html:ui=>`...`,draw(m){...}}); html is the finished look of the scene, as it stands when everything has arrived, with inline SVG for drawings. draw(m) moves it there. into is cut, fade, blur, zoom, push, rise, wipe or iris. It draws every moment from the time alone: no other library, no timers, no CSS animation, no Math.random or Date. " +
        "All sizes are pixels of the stage, colours are var(--bg), var(--ink), var(--muted), var(--accent), var(--accent2), var(--card), var(--line). Times are seconds from the start of the scene, what is a CSS selector.\n" +
        "- m.to(what,{at:.4,for:.8,ease:'out|inOut|soft|back|spring|linear',stagger:.08,from:{y:60,opacity:0},to:{...}}) with x y scale scaleX scaleY rotate tiltX tiltY opacity blur glow, and CSS such as width. Without to it goes to the finished look. m.leave(what,{at,for}).\n" +
        "- m.text(what,{at,style:'rise|mask|blur|pop|type'}), m.count(what,{at,for,from:0,to:84250,prefix,suffix}), m.line('path',{at,for}) draws a line, m.float(what,{y:10,every:5}), m.shine(what,{at}).\n" +
        "- m.camera([{zoom:1},{at:2.5,for:1.4,on:'#house',zoom:1.6}]), m.cursor([{at:1,x:1500,y:900},{at:2,on:'#buy',click:true}]). m.t is the time, m.at(start,length) gives 0 to 1.\n" +
        "Classes: center, split (two columns), row, col, card, glass, pill, button, gradient, muted. h1 is 132 px, h2 88, h3 48, p 38. Parts: ui.icon(name,size), ui.app({id,...}) and ui.mobile({id,...}) as above, which m.app('#id',{at:.2}) brings in, ui.ring({id,value,size}), ui.chart({id,values,width,height}), ui.bars({id,values,height}), ui.logo({id,name,icon,size}), ui.toast({id,icon,title,text}).\n" +
        "One thing is clearly the biggest and fills the picture. No words under 34 px, 90 px free at the edges, something new every 0.6 s, and nothing stands still. No font and no letter-spacing of your own.\n"

    private const val SAMPLE = "```\n<!DOCTYPE html>\n<html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>Name of the video</title>\n" +
        "<!-- SCENES: hook 0-3 | app 3-8 | end 8-11.4 -->\n<script src=\"$KIT\"></script></head><body>\n<script>Lime.video({ ... });</script>\n" +
        "<script data-scene=\"hook\">\nLime.scene({ name:'hook', use:'title', start:0, end:3, ... });\n</script></body></html>\n```\n"

    private const val PLACE = "Write the code as a normal code block in the answer itself, not in Canvas, not as an artifact and not as a file. "

    val PLAN = "You are the director of a professional motion graphics video. Your answer has two parts.\n" +
        "1. The plan, short and clear, because the user reads it before the work goes on: the idea, the length, the colours and why they fit, and for every scene its name, its start and end in seconds, its design, and the exact words and numbers on the screen. $VOICE" +
        "The next AI only fills in what you decide, so leave nothing open. Ask for a picture only if the user wants one.\n" +
        "2. One code block with the page of the video: Lime.video, the list of all scenes in the comment SCENES, and the code of the first scene only. Do not write the other scenes. " + PLACE +
        "This is the form:\n\n" + SAMPLE + DESIGNS + GUIDE

    /** The whole video at once, when the plan came without a page. */
    val CODE = "Write the complete code of the video as one HTML page with every scene, exactly as planned. $VOICE" + PLACE +
        "Use the pictures by their exact file names, as files beside the page. This is the form, with a script of its own for every scene:\n\n" + SAMPLE + DESIGNS + GUIDE

    val SCENES = "The page in the plan has the look of the video and its first scene. You write the other scenes exactly as the plan has them: the design, the words, the numbers and the times. LimeAI puts them into the page. " +
        "Use a design for every scene that a design can show, and add no html, css, fonts or sizes to it. $VOICE" + PLACE + "Use the pictures by their exact file names, as files beside the page." + DESIGNS + GUIDE

    val CHANGE_SHORT = "The page of the video exists already. Change it as the user wants, and nothing else. If the user names no change, make the weakest scenes better. " +
        "look:1, look:2 or look:3 in a scene with a design gives it another arrangement. " + scenesOnly("changes") + PLACE

    val CHANGE = CHANGE_SHORT + DESIGNS + GUIDE

    const val CHECK = "You are the art director, and you are strict. The attached pictures show every scene as it really looks, each at two moments, with its name and its time. Look at every single one. " +
        "Does it look like the launch video of a leading company? Is something empty, crowded, too small, cut off, badly placed or plain? Are the words short, right and well said, do the numbers fit together, and are the words, times and pictures those of the plan? " +
        "Scenes with use have finished designs: ask there for other words, other numbers, another design, or another arrangement with look:1, look:2 or look:3, not for sizes and places. " +
        "For everything that has to change, name the scene and say exactly how it should be instead. Leave alone what is good."

    private fun scenesOnly(verb: String) = "Send only the scenes that you ${if (verb == "changes") "change" else verb}, each one whole as a Lime.scene call with its old name, in a code block of its own. LimeAI puts them into the page in place of the old ones. " +
        "For colours, fonts or the background send a new Lime.video call. "

    private val design = Regex("\\buse[\"']?\\s*:\\s*[\"'`]\\w")

    /** Scenes with finished designs are short, so they fit into one answer. */
    fun hasDesigns(page: String) = design.containsMatchIn(page)

    private val number = Regex("([{,]\\s*)[\"']?seed[\"']?\\s*:\\s*\\d+\\s*,?")
    private val videoCall = Regex("\\bLime\\s*\\.\\s*video\\s*\\(\\s*\\{")

    fun isNumbered(text: String) = number.containsMatchIn(text)

    /** The number decides which arrangements the designs take, so that one video does not look like the one before. */
    fun numbered(text: String, n: Int): String =
        videoCall.find(number.replace(text) { it.groupValues[1] })?.let { m -> number.replace(text) { it.groupValues[1] }.replaceRange(m.range, "Lime.video({seed:$n,") } ?: text

    fun allOrder(todo: List<Scene>) = "\n\nNow write ${if (todo.size == 1) "the scene that is missing" else "all ${todo.size} scenes that are missing"}: ${todo.joinToString(", ") { "\"${it.name}\" (${it.times})" }}. Every one is a Lime.scene call in a code block of its own. Write nothing else."

    fun repairAll(problems: List<String>, at: Int) = "LimeAI ran the video and found this:\n\n${problems.joinToString("\n") { "- $it" }}\n\n" +
        "Correct it. In a scene with a design, fewer and shorter words help, or another design. Send every scene that you change again, whole, each as a Lime.scene call in a code block of its own. Write nothing else.${Crew.HOW_TO_END}\n[Scenes-fix-$at]"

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
