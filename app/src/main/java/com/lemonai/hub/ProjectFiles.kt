package com.lemonai.hub

/** Turns an AI answer, or a ZIP, into the files that go to a repository. */
object ProjectFiles {

    /** [fromAi] files may hold edits instead of a whole file, and are checked for left out parts. */
    class Change(val path: String, val bytes: ByteArray, val fromAi: Boolean = true) {
        val text: String get() = String(bytes, Charsets.UTF_8)
    }

    class Resolved(val files: Map<String, ByteArray>, val problems: List<String>)

    private val edit = Regex("(?m)^<{5,} ?SEARCH[^\\n]*\\n([\\s\\S]*?)^={5,}[ \\t]*\\n([\\s\\S]*?)^>{5,} ?REPLACE[^\\n]*$")
    private val leftOut = Regex(
        "(?im)^\\s*(?://|#|<!--|/\\*|\\*|\\{/\\*).*(?:(?:\\.\\.\\.|…).*\\b(?:rest|existing|remaining|previous|unchanged|same|other)\\b|" +
            "\\b(?:rest|existing|remaining|previous|unchanged|same|other)\\b.*(?:\\.\\.\\.|…)|" +
            "\\b(?:rest|remainder) of (?:the |your )?(?:code|file|class|methods|functions)\\b.*\\b(?:unchanged|same|here)\\b).*$"
    )
    private val ownRoots = setOf("app", "src", ".github", "res", "public", "lib", "components", "gradle")

    private val rootFile =
        Regex("^(?:app/|src/|(?:settings|build)\\.gradle|package\\.json$|requirements\\.txt$|pubspec\\.yaml$|Cargo\\.toml$|go\\.mod$|manifest\\.json$)")

    fun isEdit(body: String) = edit.containsMatchIn(body)

    /**
     * The files of several answers together. A later answer replaces the files it sends again,
     * and its edits build on a file that an earlier answer made.
     */
    fun changesIn(answers: List<String>): List<Change> = answers.map(::changesIn).fold(emptyList()) { old, new ->
        old.filter { o ->
            val again = new.filter { it.path == o.path }
            again.isEmpty() || (!isEdit(o.text) && again.all { isEdit(it.text) })
        } + new
    }

    /** Only blocks that say which file they are. Commands and examples in an answer are not project files. */
    fun changesIn(answer: String): List<Change> = MarkdownText.parse(answer)
        .filterIsInstance<MarkdownText.Code>()
        .filter { it.fileName != null && it.body.isNotBlank() }
        .map { Change(ZipPackager.sanitizePath(it.fileName.orEmpty()), (it.body + "\n").toByteArray(Charsets.UTF_8)) }

    /**
     * Applies edits to the files in the repository. [known] are the paths that exist there and
     * [read] loads one of them.
     */
    suspend fun resolve(changes: List<Change>, known: Set<String>, read: suspend (String) -> String?): Resolved {
        val paths = withoutWrapper(changes.map { it.path }, known)
        val files = linkedMapOf<String, ByteArray>()
        val problems = mutableListOf<String>()
        changes.forEachIndexed { i, change ->
            val path = paths[i]
            if (!change.fromAi) {
                files[path] = change.bytes
                return@forEachIndexed
            }
            val body = change.text
            if (!isEdit(body)) {
                leftOut.find(body)?.let { problems += "$path is not complete. It says \"${it.value.trim().take(100)}\" where code should be." }
                files[path] = change.bytes
                return@forEachIndexed
            }
            val current = files[path]?.toString(Charsets.UTF_8) ?: if (path in known) read(path) else null
            if (current == null) {
                problems += "$path does not exist in the repository, so it cannot be edited. Send the whole file."
                return@forEachIndexed
            }
            var text = current.replace("\r\n", "\n")
            for (m in edit.findAll(body)) {
                val (search, replacement) = m.destructured
                val next = replaceOnce(text, search.trimEnd('\n'), replacement.trimEnd('\n'))
                if (next == null) problems += "In $path this SEARCH text was not found exactly once:\n${search.trim().take(300)}"
                else text = next
            }
            files[path] = text.toByteArray(Charsets.UTF_8)
        }
        return Resolved(files, problems)
    }

    /** Looks for whole lines, first exactly and then without minding the spaces around them. */
    private fun replaceOnce(text: String, search: String, replacement: String): String? {
        if (search.isBlank()) return null
        val lines = text.split("\n")
        val wanted = search.split("\n")
        for (same in listOf<(String, String) -> Boolean>({ a, b -> a == b }, { a, b -> a.trim() == b.trim() })) {
            val hits = (0..lines.size - wanted.size).filter { at -> wanted.indices.all { same(lines[at + it], wanted[it]) } }
            if (hits.size > 1) return null
            val at = hits.singleOrNull() ?: continue
            val middle = if (replacement.isEmpty()) emptyList() else replacement.split("\n")
            return (lines.take(at) + middle + lines.drop(at + wanted.size)).joinToString("\n")
        }
        val at = text.indexOf(search)
        if (at < 0 || text.indexOf(search, at + 1) >= 0) return null
        return text.replaceRange(at, at + search.length, replacement)
    }

    /** "MyApp/app/..." becomes "app/..." when everything is in one folder that the repository does not have. */
    fun withoutWrapper(paths: List<String>, known: Set<String> = emptySet()): List<String> {
        val top = paths.map { it.substringBefore('/', "") }.toSet().singleOrNull().orEmpty()
        if (top.isEmpty() || top.lowercase() in ownRoots || known.any { it.startsWith("$top/") }) return paths
        val inner = paths.map { it.removePrefix("$top/") }
        val isProject = inner.any { it in known && '/' in it || rootFile.containsMatchIn(it) } || "index.html" in inner && known.size <= 2
        return if (isProject) inner else paths
    }

    // ---------------------------------------------------------------- the build on GitHub

    const val WORKFLOWS = ".github/workflows/"

    fun hasWorkflow(paths: Collection<String>) =
        paths.any { it.startsWith(WORKFLOWS) && (it.endsWith(".yml") || it.endsWith(".yaml")) }

    /** An Android project without a build on GitHub gets one, so that an APK comes out. */
    fun workflowFor(paths: Collection<String>): String? {
        if (hasWorkflow(paths)) return null
        val settingsFile = paths.filter { it.substringAfterLast('/').startsWith("settings.gradle") }.minByOrNull { it.length } ?: return null
        if (paths.none { it.endsWith("AndroidManifest.xml") }) return null
        val root = settingsFile.substringBeforeLast('/', ".")
        return WORKFLOW.replace("PROJECT_DIR", root)
    }

    private val WORKFLOW = """
        name: Build APK
        on:
          push:
          workflow_dispatch:
        permissions:
          contents: write
        jobs:
          build:
            runs-on: ubuntu-latest
            defaults:
              run:
                working-directory: "PROJECT_DIR"
            steps:
              - uses: actions/checkout@v4
              - uses: actions/setup-java@v4
                with:
                  distribution: temurin
                  java-version: '17'
              - uses: gradle/actions/setup-gradle@v4
                with:
                  gradle-version: '8.9'
              # The same key every time, so that a new version installs over the old one.
              - uses: actions/cache@v4
                with:
                  path: ~/.android/debug.keystore
                  key: debug-key
              - name: Build the APK
                run: gradle assembleDebug --no-daemon
              - name: Collect the APK
                run: |
                  mkdir -p "${'$'}GITHUB_WORKSPACE/release-apk"
                  apk=${'$'}(find . -path '*/outputs/apk/debug/*.apk' | head -1)
                  cp "${'$'}apk" "${'$'}GITHUB_WORKSPACE/release-apk/${'$'}{{ github.event.repository.name }}-v1.0.${'$'}{{ github.run_number }}.apk"
              - name: Publish the release
                uses: softprops/action-gh-release@v2
                with:
                  tag_name: v1.0.${'$'}{{ github.run_number }}
                  files: release-apk/*.apk
                  make_latest: true
    """.trimIndent() + "\n"

    // ---------------------------------------------------------------- what the AI is told

    const val NOTE_START = "\n\n[Note from the LimeAI app]\n"

    /** The app's own note is not part of what the user wrote. */
    fun withoutNote(message: String) = message.substringBefore(NOTE_START.trim()).trimEnd()

    private val FORMAT = """
        - Write each file in its own fenced code block in the chat itself, not in Canvas. The first line of the block is: // FILE: path/from/the/repository/root.ext
        - A new file must be complete. Never leave out parts and never write placeholders like "rest of the code".
        - For a long file that already exists, send only the changes. After the FILE line, repeat this for each change, with SEARCH text copied exactly from the current file and long enough to occur only once:
        <<<<<<< SEARCH
        old lines
        =======
        new lines
        >>>>>>> REPLACE
        - Do not put // FILE: on commands or examples that are not project files.
    """.trimIndent()

    fun note(repo: String, attached: Boolean, exists: Boolean): String = NOTE_START + buildString {
        append("The app uploads your files to the GitHub repository $repo by itself and GitHub builds them. Never say that you cannot upload.\n")
        if (attached) append("The current project is attached as $REPO_FILE. Read it first and keep everything that is not part of the request.\n")
        else if (exists) append("The repository already holds the project from this chat.\n")
        append("If the message asks for software or a change to it:\n").append(FORMAT)
        append("\n- For a new Android app include every Gradle file and use Gradle 8.9, Android Gradle plugin 8.7.3, Kotlin 2.0.21, Java 17 and compileSdk 35. ")
        append("Do not depend on binary files or on gradlew, and draw icons as vector XML. The app adds the GitHub build file.\n")
        append("If it is only a question, a plan or a check, answer it normally without FILE lines.")
    }

    fun fixRequest(repo: String, report: String, advice: String, files: Map<String, String>, attempt: Int): String = buildString {
        append("The files you sent for $repo do not work yet. Find the real cause, check the rest of your code for the same mistake, and fix it.\n\n")
        append("What went wrong:\n").append(report)
        if (advice.isNotBlank()) append("\n\nA reviewer found this:\n").append(advice)
        files.forEach { (path, text) -> append("\n\nCurrent content of $path:\n````\n").append(text.trimEnd()).append("\n````") }
        append("\n\nSend only the files that change:\n").append(FORMAT)
        append("\n[GitHub-Fix-$attempt]")
    }

    const val REPO_FILE = "repository.txt"

    // ---------------------------------------------------------------- reading a project

    private val textTypes = setOf(
        "kt", "kts", "java", "xml", "gradle", "toml", "properties", "yml", "yaml", "json", "js", "jsx", "ts", "tsx", "mjs", "cjs", "html",
        "css", "scss", "py", "rb", "go", "rs", "c", "h", "cpp", "hpp", "cs", "php", "swift", "dart", "vue", "svelte", "sql", "sh", "md", "txt", "pro"
    )
    private val privateFile = Regex(
        "(?i)(?:^|/)(?:\\.env[^/]*|local\\.properties|keystore\\.properties|google-services\\.json|[^/]*(?:secret|credential)[^/]*|[^/]*\\.(?:jks|keystore|pem|p12|key))$"
    )
    private val generated = Regex("(?:^|/)(?:node_modules|build|dist|\\.gradle|\\.idea|vendor)/|(?:package-lock\\.json|yarn\\.lock|pnpm-lock\\.yaml)$")

    /** Files with passwords or keys never go to an AI. */
    fun mayShow(path: String) = !privateFile.containsMatchIn(path)

    fun isReadable(path: String) =
        path.substringAfterLast('.', "").lowercase() in textTypes && mayShow(path) && !generated.containsMatchIn(path)
}
