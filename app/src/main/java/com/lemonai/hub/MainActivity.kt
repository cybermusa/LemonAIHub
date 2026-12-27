package com.lemonai.hub

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.speech.RecognizerIntent
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.lemonai.hub.databinding.ActivityMainBinding
import com.lemonai.hub.databinding.DialogGithubBinding
import com.lemonai.hub.databinding.DialogInputBinding
import com.lemonai.hub.databinding.DialogRepoBinding
import com.lemonai.hub.databinding.DialogUrlsBinding
import com.lemonai.hub.databinding.SheetModeBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.util.Calendar
import java.util.UUID
import kotlin.coroutines.resume

class MainActivity : AppCompatActivity() {

    private enum class EngineState { LOADING, SIGNED_IN, SIGN_IN, CAPTCHA, NOT_READY }

    private data class StagedAttachment(val uri: Uri, val name: String, val mimeType: String)

    private lateinit var binding: ActivityMainBinding
    private lateinit var settings: Settings
    private lateinit var engines: MutableList<AiEngineConfig>
    private lateinit var chatAdapter: ChatAdapter
    private lateinit var currentSession: ChatSession

    private var sessions = mutableListOf<ChatSession>()
    private val chatMessages = mutableListOf<ChatMessage>()
    private val stagedAttachments = mutableListOf<StagedAttachment>()

    private val webViews = arrayOfNulls<WebView>(ENGINE_COUNT)
    private val engineStates = Array(ENGINE_COUNT) { EngineState.LOADING }
    private val engineChecks = arrayOfNulls<Job>(ENGINE_COUNT)
    private var activeEngine = 0
    private var engineLayerOpen = false

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var taskJob: Job? = null
    private var geminiListJob: Job? = null
    private var geminiListLoadedAt = 0L
    private var geminiListNote = ""

    /** What the Gemini page did not offer last time, so that the note is shown once. */
    private var geminiMissed: List<String> = emptyList()
    /** An upload that was allowed once: the chat and the repository. The next upload uses it up. */
    private var allowedOnce: Pair<String, String>? = null
    private var forceNextStep = false
    private var steps = listOf<ProgressStep>()

    private var shownInNightMode = false
    private var restylePending = false
    private var restyling = false

    private var pendingWebFileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingAudioRequest: PermissionRequest? = null

    private val isRunning: Boolean get() = taskJob?.isActive == true

    // ---------------------------------------------------------------- results

    private val webViewFilePickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val cb = pendingWebFileCallback
            pendingWebFileCallback = null
            val uris = if (result.resultCode == RESULT_OK) extractUris(result.data) else emptyList()
            cb?.onReceiveValue(uris.takeIf { it.isNotEmpty() }?.toTypedArray())
        }

    private val chatFilePickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            extractUris(result.data).forEach { stagedAttachments.add(resolveFileMeta(it)) }
            renderAttachmentChips()
        }

    private val voiceLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val heard = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (result.resultCode != RESULT_OK || heard.isNullOrBlank()) return@registerForActivityResult
            val before = binding.etPrompt.text?.toString()?.trimEnd().orEmpty()
            setPrompt(if (before.isEmpty()) heard else "$before $heard")
        }

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val request = pendingAudioRequest
            pendingAudioRequest = null
            if (granted) request?.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) else request?.deny()
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        shownInNightMode = isNight(resources.configuration)

        engines = EngineConfigStore.loadEngines(this)
        initChatSessions()
        setupInsets()
        setupChatList()
        setupTopBar()
        setupPromptBar()
        setupDrawer()
        setupEngineLayer()
        setupSettingsLayer()
        setupBackNavigation()
        for (i in 0 until ENGINE_COUNT) createWebView(i)
        selectEngineTab(if (settings.mode == MODE_TEAM) 0 else settings.mode)
        renderMode()
        renderSession()

        if (savedInstanceState == null) {
            showChatLayer()
            AppUpdater.checkForUpdate(this, mainScope, showNoUpdateToast = false)
        } else {
            binding.etPrompt.setText(savedInstanceState.getString("prompt").orEmpty())
            if (savedInstanceState.getBoolean("settings")) showSettingsLayer() else showChatLayer()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("settings", binding.settingsLayer.isVisible)
        outState.putString("prompt", binding.etPrompt.text?.toString().orEmpty())
    }

    /** A restart reloads the AI pages, so a day/night switch waits until the current answer is done. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // newConfig carries the phone's setting. The resources carry the one chosen in this app.
        if (isNight(resources.configuration) == shownInNightMode) {
            restylePending = false
            return
        }
        if (isRunning) restylePending = true else restyle()
    }

    /** AppCompat can report one theme change twice, and one restart is enough. */
    private fun restyle() {
        if (restyling) return
        restyling = true
        recreate()
    }

    private fun isNight(c: Configuration) =
        c.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    override fun onStart() {
        super.onStart()
        TaskService.clear(this)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        mainScope.cancel()
        TaskService.stop(this)
        webViews.forEach { it?.destroy() }
        super.onDestroy()
    }

    /** Keeps every screen clear of the status bar, the navigation bar and the keyboard. */
    private fun setupInsets() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, binding.root).apply {
            isAppearanceLightStatusBars = !shownInNightMode
            isAppearanceLightNavigationBars = !shownInNightMode
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.drawerLayout) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottom = maxOf(bars.bottom, ime.bottom)
            binding.rootContainer.setPadding(bars.left, bars.top, bars.right, bottom)
            binding.drawer.setPadding(bars.left, bars.top, 0, bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val page = webViews[activeEngine]
                when {
                    binding.drawerLayout.isDrawerOpen(GravityCompat.START) -> binding.drawerLayout.closeDrawers()
                    engineLayerOpen && page?.canGoBack() == true -> page.goBack()
                    engineLayerOpen || binding.settingsLayer.isVisible -> showChatLayer()
                    else -> moveTaskToBack(true)
                }
            }
        })
    }

    // ---------------------------------------------------------------- layers

    /** The AI pages stay laid out behind the chat, so they keep working while they are covered. */
    private fun showChatLayer() {
        val leftEngines = engineLayerOpen
        engineLayerOpen = false
        binding.settingsLayer.isVisible = false
        binding.chatLayer.bringToFront()
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED)
        renderGreeting()
        if (leftEngines) for (i in 0 until ENGINE_COUNT) checkEngine(i, 0)
    }

    private fun showEngineLayer(index: Int) {
        engineLayerOpen = true
        selectEngineTab(index)
        binding.settingsLayer.isVisible = false
        binding.engineLayer.bringToFront()
        binding.drawerLayout.closeDrawers()
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
        hideKeyboard()
    }

    private fun showSettingsLayer() {
        engineLayerOpen = false
        renderSettings()
        binding.settingsLayer.isVisible = true
        binding.settingsLayer.bringToFront()
        binding.drawerLayout.closeDrawers()
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
        hideKeyboard()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.root.windowToken, 0)
        binding.etPrompt.clearFocus()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    /** Returns true, and says so, when an answer is still being made. */
    private fun busy(): Boolean {
        if (isRunning) toast("Stop the current task first")
        return isRunning
    }

    // ---------------------------------------------------------------- AI pages

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(i: Int) {
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        val wv = WebView(this)
        wv.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        )
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = USER_AGENT
        }
        cookies.setAcceptThirdPartyCookies(wv, true)
        wv.webViewClient = engineClient(i)
        wv.webChromeClient = engineChromeClient(i)
        wv.setDownloadListener { url, userAgent, disposition, mimeType, _ ->
            downloadFromPage(url, userAgent, disposition, mimeType)
        }
        webViews[i] = wv
        binding.webViewContainer.addView(wv)
        wv.loadUrl(currentSession.engineUrls.getOrNull(i)?.ifBlank { null } ?: engines[i].url)
    }

    private fun engineClient(i: Int) = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false

        override fun onPageFinished(view: WebView?, url: String?) {
            if (view == null || view !== webViews[i]) return
            checkEngine(i, 1500)
            // Fetched early, so the list is ready when the side menu opens.
            if (i == EngineConfigStore.IDX_GEMINI) refreshGeminiChats(force = false)
            CookieManager.getInstance().flush()
        }

        /** Four AI pages use a lot of memory. If Android ends one of them, open it again. */
        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            if (view == null || view !== webViews[i]) return true
            binding.webViewContainer.removeView(view)
            webViews[i] = null
            view.destroy()
            setEngineState(i, EngineState.LOADING)
            binding.root.postDelayed({
                if (!isDestroyed && webViews[i] == null) {
                    createWebView(i)
                    webViews[activeEngine]?.bringToFront()
                }
            }, 1000)
            return true
        }
    }

    private fun engineChromeClient(i: Int) = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            if (i != activeEngine) return
            binding.engineProgress.progress = newProgress
            binding.engineProgress.visibility = if (newProgress < 100) View.VISIBLE else View.INVISIBLE
        }

        override fun onShowFileChooser(
            webView: WebView?,
            filePathCallback: ValueCallback<Array<Uri>>?,
            fileChooserParams: FileChooserParams?
        ): Boolean {
            // Attaching from the chat can also trigger the page's own picker. Only a person may open it.
            if (!engineLayerOpen) return false
            pendingWebFileCallback?.onReceiveValue(null)
            pendingWebFileCallback = filePathCallback
            return try {
                webViewFilePickerLauncher.launch(filePickerIntent())
                true
            } catch (_: ActivityNotFoundException) {
                pendingWebFileCallback = null
                false
            }
        }

        /** Only the AI sites themselves may use the microphone, and only after Android allows it. */
        override fun onPermissionRequest(request: PermissionRequest?) {
            if (request == null) return
            val host = request.origin.host.orEmpty()
            val trusted = engines.any { engine ->
                val own = Uri.parse(engine.url).host.orEmpty()
                own.isNotEmpty() && (host == own || host.endsWith(".$own"))
            }
            if (!trusted || PermissionRequest.RESOURCE_AUDIO_CAPTURE !in request.resources) {
                request.deny()
                return
            }
            val allowed = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
            if (allowed == PackageManager.PERMISSION_GRANTED) {
                request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
            } else {
                pendingAudioRequest?.deny()
                pendingAudioRequest = request
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    private fun downloadFromPage(url: String, userAgent: String, disposition: String?, mimeType: String?) {
        try {
            val fileName = URLUtil.guessFileName(url, disposition, mimeType)
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(mimeType)
                addRequestHeader("User-Agent", userAgent)
                CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
                setTitle(fileName)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            }
            (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
            toast("Downloading $fileName")
        } catch (_: Exception) {
            toast("This file can't be downloaded here")
        }
    }

    private fun setupEngineLayer() {
        binding.btnCloseEngines.setOnClickListener { showChatLayer() }
        binding.btnEngineReload.setOnClickListener {
            setEngineState(activeEngine, EngineState.LOADING)
            webViews[activeEngine]?.reload()
        }
        engineTabs().forEachIndexed { i, tab -> tab.setOnClickListener { selectEngineTab(i) } }
    }

    private fun engineTabs() = listOf(binding.engineTab0, binding.engineTab1, binding.engineTab2, binding.engineTab3)

    private fun selectEngineTab(index: Int) {
        activeEngine = index
        webViews[index]?.bringToFront()
        binding.engineProgress.visibility = View.INVISIBLE
        styleSegments(engineTabs(), index)
    }

    private fun styleSegments(tabs: List<TextView>, selected: Int) {
        tabs.forEachIndexed { i, tab ->
            tab.setBackgroundResource(if (i == selected) R.drawable.bg_segment_on else 0)
            tab.setTextColor(color(if (i == selected) R.color.ink else R.color.muted))
            tab.isSelected = i == selected
        }
    }

    private fun color(id: Int) = ContextCompat.getColor(this, id)

    /** Looks at the page itself, because "loaded" and "signed in" are different things. */
    private fun checkEngine(i: Int, firstDelay: Long) {
        engineChecks[i]?.cancel()
        engineChecks[i] = mainScope.launch {
            delay(firstDelay)
            repeat(5) { attempt ->
                val d = diagnoseEngine(i)
                val state = when {
                    d.hasCaptcha -> EngineState.CAPTCHA
                    d.needsLogin || d.guest -> EngineState.SIGN_IN
                    d.hasInput -> EngineState.SIGNED_IN
                    else -> EngineState.NOT_READY
                }
                if (state != EngineState.NOT_READY || attempt == 4) {
                    setEngineState(i, state)
                    return@launch
                }
                delay(2000)
            }
        }
    }

    private fun setEngineState(i: Int, state: EngineState) {
        engineStates[i] = state
        val label = listOf(binding.tvAccount0, binding.tvAccount1, binding.tvAccount2, binding.tvAccount3)[i]
        val action = state == EngineState.SIGN_IN || state == EngineState.CAPTCHA
        label.text = when (state) {
            EngineState.LOADING -> "Checking"
            EngineState.SIGNED_IN -> "Signed in"
            EngineState.SIGN_IN -> "Sign in"
            EngineState.CAPTCHA -> "Verify"
            EngineState.NOT_READY -> "Not loaded"
        }
        label.setBackgroundResource(if (action) R.drawable.bg_button else 0)
        label.setTextColor(color(if (action) R.color.on_button else R.color.muted))
        val side = if (action) dp(13) else 0
        label.setPadding(side, 0, side, 0)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- top bar and mode

    private fun setupTopBar() {
        binding.btnDrawer.setOnClickListener {
            binding.drawerLayout.openDrawer(GravityCompat.START)
            refreshGeminiChats(force = false)
        }
        binding.btnNewChat.setOnClickListener { if (!busy()) startNewChat() }
        binding.btnMode.setOnClickListener { showModeSheet() }
    }

    private fun modeName(mode: Int) = if (mode == MODE_TEAM) "Team" else engines[mode].name

    private fun showModeSheet() {
        val sheet = BottomSheetDialog(this)
        val v = SheetModeBinding.inflate(layoutInflater)
        val options = listOf(
            Triple(MODE_TEAM, v.optTeam, v.optTeamCheck),
            Triple(0, v.opt0, v.opt0Check),
            Triple(1, v.opt1, v.opt1Check),
            Triple(2, v.opt2, v.opt2Check),
            Triple(3, v.opt3, v.opt3Check)
        )
        options.forEach { (mode, row, check) ->
            check.isVisible = mode == settings.mode
            row.setOnClickListener {
                sheet.dismiss()
                setMode(mode)
            }
        }
        sheet.setContentView(v.root)
        sheet.show()
    }

    /** Chats belong to one mode, so changing the mode also leaves the open chat. */
    private fun setMode(mode: Int) {
        if (mode == settings.mode || busy()) return
        settings.mode = mode
        if (mode != MODE_TEAM) settings.lastSingle = mode
        startNewChat()
        renderMode()
        if (mode == EngineConfigStore.IDX_GEMINI) refreshGeminiChats(force = true)
    }

    private fun renderMode() {
        binding.btnMode.text = modeName(settings.mode)
        renderHistory()
        if (binding.settingsLayer.isVisible) renderSettings()
    }

    private fun renderGreeting() {
        val part = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            else -> "Good evening"
        }
        val name = settings.userName
        binding.tvGreeting.text = if (name.isEmpty()) part else "$part, $name"
        binding.drawerName.text = name.ifEmpty { "Add your name" }
        binding.tvInitial.text = name.take(1).uppercase().ifEmpty { "+" }
    }

    // ---------------------------------------------------------------- prompt bar

    private fun setupPromptBar() {
        binding.btnAttach.setOnClickListener {
            try {
                chatFilePickerLauncher.launch(filePickerIntent())
            } catch (_: ActivityNotFoundException) {
                toast("No file picker found on this phone")
            }
        }
        binding.btnMic.setOnClickListener {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            try {
                voiceLauncher.launch(intent)
            } catch (_: ActivityNotFoundException) {
                toast("Voice input is not available on this phone")
            }
        }
        binding.btnSend.setOnClickListener { if (isRunning) stopTask() else sendFromPromptBar() }
        binding.cardApp.setOnClickListener { setPrompt("Build an Android app that ") }
        binding.cardWeb.setOnClickListener { setPrompt("Create a website for ") }
        binding.cardScript.setOnClickListener { setPrompt("Write a video script about ") }
        binding.cardFix.setOnClickListener { setPrompt("Find and fix the bugs in this code:\n") }
    }

    private fun filePickerIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }

    private fun setPrompt(text: String) {
        binding.etPrompt.setText(text)
        binding.etPrompt.setSelection(text.length)
        binding.etPrompt.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(binding.etPrompt, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun sendFromPromptBar() {
        val prompt = binding.etPrompt.text?.toString()?.trim().orEmpty()
        val files = stagedAttachments.toList()
        if (prompt.isEmpty() && files.isEmpty()) return
        val wish = PushIntent.read(prompt)
        if (wish.refuses) currentSession.pushRepo = ""
        when {
            !wish.wants -> sendToAi(prompt, files)
            GitHubSyncManager.isConnected(this) -> sendWithGitHub(prompt, files, wish)
            else -> {
                hideKeyboard()
                connectGitHub(onWithout = { if (!busy()) sendToAi(prompt, files) }) { sendWithGitHub(prompt, files, wish) }
            }
        }
    }

    private fun sendToAi(prompt: String, files: List<StagedAttachment>) {
        showUserMessage(prompt, files)
        runTask(prompt, files)
    }

    private fun showUserMessage(prompt: String, files: List<StagedAttachment>) {
        binding.etPrompt.text?.clear()
        stagedAttachments.clear()
        renderAttachmentChips()
        hideKeyboard()

        val names = files.joinToString(", ") { it.name }
        val shown = listOf(prompt, if (files.isEmpty()) "" else "$ATTACHED$names]")
            .filter { it.isNotEmpty() }.joinToString("\n\n")
        addMessage(ChatMessage(isUser = true, senderLabel = "You", text = shown))
    }

    private fun redoLast() {
        if (busy()) return
        val last = currentSession.messages.lastOrNull { it.isUser } ?: return
        if (last.text.contains(ATTACHED)) {
            toast("Attach the files again to retry this message")
            return
        }
        runTask(last.text, emptyList())
    }

    private fun renderAttachmentChips() {
        binding.attachmentChipContainer.removeAllViews()
        binding.attachmentScroll.isVisible = stagedAttachments.isNotEmpty()
        stagedAttachments.forEach { file ->
            val chip = TextView(this).apply {
                text = getString(R.string.attachment_chip, file.name)
                textSize = 13f
                setTextColor(color(R.color.ink))
                setBackgroundResource(R.drawable.bg_chip)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                contentDescription = "Remove ${file.name}"
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener {
                    stagedAttachments.remove(file)
                    renderAttachmentChips()
                }
            }
            binding.attachmentChipContainer.addView(chip)
        }
    }

    // ---------------------------------------------------------------- running a task

    private fun runTask(prompt: String, files: List<StagedAttachment>) {
        launchTask {
            val target = chatTarget()
            if (target == null) runAi(prompt, files) else runWithGitHub(prompt, files, target, asked = false)
        }
    }

    /** What the AIs get to know when the result goes to GitHub. */
    private class GitHubContext(val note: String, val project: File?)

    /** Returns the answer with all its files, or null when there is none. */
    private suspend fun runAi(prompt: String, files: List<StagedAttachment>, github: GitHubContext? = null): String? =
        if (currentSession.mode == MODE_TEAM) runTeam(prompt, files, github) else runSingle(prompt, files, github)

    /** Runs one job at a time and always puts the screen back when it ends, fails or is stopped. */
    private fun launchTask(block: suspend () -> Unit) {
        taskJob?.cancel()
        forceNextStep = false
        lateinit var job: Job
        job = mainScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                if (taskJob === job && !isDestroyed) {
                    taskJob = null
                    TaskService.stop(this@MainActivity)
                    steps = emptyList()
                    chatAdapter.setProgress(null)
                    binding.btnSend.setImageResource(R.drawable.ic_send)
                    binding.btnSend.contentDescription = "Send"
                    if (restylePending) restyle()
                }
            }
        }
        taskJob = job
        binding.btnSend.setImageResource(R.drawable.ic_stop)
        binding.btnSend.contentDescription = "Stop"
        job.start()
    }

    private fun stopTask() {
        taskJob?.cancel()
        addStatus("Stopped")
    }

    private fun setSteps(list: List<ProgressStep>, canSkip: Boolean = true) {
        val first = steps.isEmpty()
        steps = list
        chatAdapter.setProgress(Progress(list, canSkip))
        binding.emptyState.isVisible = false
        if (first) binding.rvChat.scrollToPosition(chatAdapter.itemCount - 1)
    }

    /** Changes the small line under the step that is busy now. */
    private fun setStepNote(note: String) {
        if (steps.isEmpty()) return
        setSteps(steps.map { if (it.state == StepState.BUSY) it.copy(sub = note) else it })
    }

    private fun teamSteps(at: Int, title: String, notes: List<String>): List<ProgressStep> {
        val done = listOf("ChatGPT planned it", "Gemini wrote it", "Claude reviewed it")
        val waiting = listOf("ChatGPT will plan it", "Gemini will write it", "Claude will review it")
        return (0..2).map { i ->
            when {
                i < at -> ProgressStep(done[i], notes.getOrElse(i) { "" }, StepState.DONE)
                i == at -> ProgressStep(title, "", StepState.BUSY)
                else -> ProgressStep(waiting[i], "", StepState.WAITING)
            }
        }
    }

    /**
     * ChatGPT plans, Gemini writes, Claude reviews. Claude's findings go back to Gemini
     * until Claude approves or [MAX_ROUNDS] is reached.
     */
    private suspend fun runTeam(userPrompt: String, files: List<StagedAttachment>, github: GitHubContext?): String? {
        val log = mutableListOf<String>()
        setSteps(teamSteps(0, "ChatGPT is planning", emptyList()))
        attachFiles(EngineConfigStore.IDX_CHATGPT, files, github?.project)
        val plan = sendAndWaitForReply(
            EngineConfigStore.IDX_CHATGPT,
            """
            You are a Master Software Architect & Prompt Engineer.
            RULES:
            - Do NOT ask any clarifying questions or give multiple choices.
            - Make all smart technical and design decisions yourself.
            - Write a comprehensive, detailed Master Plan AND a complete, crystal-clear prompt for Gemini so Gemini can deliver the entire result completely, cleanly, and with zero missing parts.
            - For software, specify exact file paths, UI/UX requirements, edge cases, and verification checks.

            User Request:
            """.trimIndent() + "\n" + userPrompt +
                if (github?.project == null) "" else "\n\nThe current project is attached as ${ProjectFiles.REPO_FILE}. Plan the change for that project."
        ) ?: return null
        val planNote = "${"%,d".format(plan.length)} characters"
        log += "ChatGPT wrote the plan ($planNote)."

        attachFiles(EngineConfigStore.IDX_GEMINI, files, github?.project)
        var draft = ""
        var zip: ZipPackager.PackagedZip? = null
        var explanation = ""
        var feedback = ""
        var approved = false
        var reviewed = false

        for (round in 1..MAX_ROUNDS) {
            setSteps(teamSteps(1, if (round == 1) "Gemini is writing" else "Gemini is fixing, round $round", listOf(planNote)))
            val request = if (round == 1) {
                """
                You are the Lead Senior Developer and writer. Do NOT ask any questions.
                Follow the Master Plan below and deliver the complete, finished result for the User Request.
                REQUIREMENTS:
                1. Write EVERY complete code file inside fenced code blocks, starting each code block's first line with: // FILE: path/filename.ext
                2. Never leave placeholders or incomplete TODOs.
                3. At the end, write a clear, well-structured explanation of what you made and how to use it.
                4. Write the explanation in the same language as the User Request.
                """.trimIndent() + "\n\nOriginal User Request:\n$userPrompt\n\nMaster Plan:\n$plan${github?.note.orEmpty()}\n[Build-Round-1]"
            } else {
                """
                The Senior Auditor reviewed your work and found issues that MUST be fixed.
                Fix EVERY issue listed below and rewrite ALL files completely with // FILE: path/filename.ext at the top of each code block, followed by an updated explanation.
                """.trimIndent() + "\n\nAudit Feedback:\n$feedback" +
                    (if (github == null) "" else "\n\nSEARCH and REPLACE changes are still fine for files that exist in the repository. Send every change again, not only the new ones.") +
                    "\n[Fix-Round-$round]"
            }
            val written = sendAndWaitForReply(EngineConfigStore.IDX_GEMINI, request)
            if (written == null) {
                if (round == 1) return null
                log += "Gemini did not answer the fix request, so this is the round ${round - 1} version."
                break
            }
            draft = written
            zip = withContext(Dispatchers.IO) { ZipPackager.packageResponseToZip(this@MainActivity, draft, currentSession.title) }
            val fileNote = zip?.let { "${it.fileCount} files" } ?: "${"%,d".format(draft.length)} characters"
            log += "Round $round: Gemini wrote $fileNote."

            setSteps(teamSteps(2, "Claude is reviewing", listOf(planNote, fileNote)))
            zip?.let { injectLocalFileIntoWebView(EngineConfigStore.IDX_CLAUDE, it.file, "application/zip") }
            delay(700)
            val review = sendAndWaitForReply(
                EngineConfigStore.IDX_CLAUDE,
                """
                You are the Final Quality Auditor. Review the attached ZIP file (if present) and the full output below against the User Request.
                Check thoroughly for syntax errors, missing files, broken logic, UI flaws, or unmet requirements.

                STRICT RESPONSE FORMAT:
                - If everything is complete and matches the user request: start your response with APPROVED: followed by a clean, helpful final explanation for the user, in the same language as the User Request.
                - If there is ANY bug or missing part: start your response with NEEDS_FIX: followed by an exact numbered list of fixes.
                """.trimIndent() + "\n\nUser Request:\n$userPrompt\n\nOutput (Round $round):\n$draft" +
                    (if (github == null) "" else "\n\nSEARCH and REPLACE blocks are changes to files that already exist in the repository. They are allowed and complete.") +
                    "\n[Audit-Round-$round]"
            )
            if (review == null) {
                log += "Claude did not review round $round."
                reviewed = false
                break
            }
            reviewed = true
            val verdict = review.trimStart('*', '#', ' ', '\n')
            val opening = verdict.take(80).uppercase()
            if ("APPROVED" in opening && "NOT APPROVED" !in opening && "NEEDS_FIX" !in opening) {
                approved = true
                explanation = verdict.replaceFirst(Regex("(?i)^APPROVED[*\\s]*:?[*\\s]*"), "").trim()
                log += "Claude approved round $round."
                break
            }
            feedback = review
            log += "Claude asked for changes in round $round:\n${verdict.take(600)}"
        }

        // Claude's text replaces Gemini's only when the work itself is safe in the ZIP.
        val text = if (zip != null && approved && explanation.isNotBlank()) explanation else draft
        val summary = when {
            approved -> "Planned, built and reviewed"
            reviewed -> "Planned and built, Claude still has notes"
            else -> "Planned and built, not reviewed"
        }
        addAnswer(text, zip, summary, log.joinToString("\n\n"))
        return draft
    }

    private suspend fun runSingle(userPrompt: String, files: List<StagedAttachment>, github: GitHubContext?): String? {
        val engine = currentSession.mode
        setSteps(listOf(ProgressStep("${engines[engine].name} is answering", "", StepState.BUSY)))
        attachFiles(engine, files, github?.project)
        val request = userPrompt + github?.note.orEmpty()
        var reply = sendAndWaitForReply(engine, request) ?: return null
        if (engine == EngineConfigStore.IDX_GEMINI) reply = withGeminiButtons(request, reply)
        val zip = withContext(Dispatchers.IO) { ZipPackager.packageResponseToZip(this@MainActivity, reply, currentSession.title) }
        addAnswer(reply, zip, engines[engine].name, "")
        return reply
    }

    private suspend fun addAnswer(text: String, zip: ZipPackager.PackagedZip?, summary: String, details: String) {
        val saved = zip != null && settings.autoSaveZip &&
            withContext(Dispatchers.IO) { ZipPackager.saveToDownloads(this@MainActivity, zip.file) }
        addMessage(
            ChatMessage(
                isUser = false,
                senderLabel = "Answer",
                text = text,
                zipFile = zip?.file,
                zipFileCount = zip?.fileCount ?: 0,
                zipSaved = saved,
                summary = summary,
                details = details
            )
        )
        geminiListLoadedAt = 0
    }

    private suspend fun attachFiles(engine: Int, files: List<StagedAttachment>, project: File? = null) {
        // Before the files, because changing the mode afterwards could drop them.
        if (engine == EngineConfigStore.IDX_GEMINI) prepareGemini()
        if (files.isEmpty() && project == null) return
        setStepNote("Attaching files")
        project?.let { injectLocalFileIntoWebView(engine, it, "text/plain") }
        if (files.isNotEmpty() && project != null) delay(1500)
        if (files.isNotEmpty()) injectFilesIntoWebView(engine, files)
        delay(1500)
    }

    /** Chooses the preferred model and "Task" on the Gemini page. The message is sent only after this. */
    private suspend fun prepareGemini() {
        val wv = webViews[EngineConfigStore.IDX_GEMINI] ?: return
        val wanted = settings.geminiModel
        setStepNote(if (wanted.isBlank()) "Choosing Task" else "Choosing $wanted and Task")
        val run = UUID.randomUUID().toString()
        var last: JSONObject? = null
        withTimeoutOrNull(30_000) {
            while (true) {
                last = evalJson(wv, JsOrchestratorEngine.buildPrepareGeminiJs(wanted, run)) ?: last
                if (last?.optBoolean("done") == true) break
                if (problemIn(diagnoseEngine(EngineConfigStore.IDX_GEMINI)) != null) break
                delay(400)
            }
        }
        // Let the menu close before anything is typed.
        delay(400)
        val missed = buildList {
            if (last?.optString("model") in listOf("LOCKED", "MISSING", "FAILED")) add(wanted)
            if (last?.optString("task") in listOf("MISSING", "FAILED")) add("Task")
        }
        if (missed.isNotEmpty() && missed != geminiMissed) {
            addStatus("Gemini did not offer ${missed.joinToString(" or ")}, so this message goes without it.")
        }
        geminiMissed = missed
    }

    /**
     * The page shows Gemini's suggested replies as buttons, which are not part of its text.
     * The saved answer has them, so it is used when it holds any.
     */
    private suspend fun withGeminiButtons(prompt: String, answer: String): String {
        val wv = webViews[EngineConfigStore.IDX_GEMINI] ?: return answer
        val id = geminiIdIn(wv.url.orEmpty()) ?: return answer
        repeat(12) {
            val o = evalJson(wv, JsOrchestratorEngine.buildRequestGeminiHistoryJs(id))
            when (o?.optString("state")) {
                "OK" -> {
                    // Only the answer to this very message counts, not an older one.
                    val messages = parseGeminiMessages(o)
                    val asked = messages.lastOrNull { it.isUser }?.text.orEmpty().filterNot { it.isWhitespace() }
                    val same = asked.take(60) == prompt.filterNot { it.isWhitespace() }.take(60)
                    val saved = messages.lastOrNull()?.takeIf { same && !it.isUser }?.text ?: return answer
                    return if (MarkdownText.hasTags(saved)) saved else answer
                }
                "RUNNING" -> delay(400)
                else -> return answer
            }
        }
        return answer
    }

    // ---------------------------------------------------------------- talking to an AI page

    private data class PageDiagnosis(
        val hasInput: Boolean = false,
        val hasCaptcha: Boolean = false,
        val needsLogin: Boolean = false,
        val guest: Boolean = false,
        val rateLimited: Boolean = false
    )

    private data class ResponseSnapshot(val count: Int, val text: String, val streaming: Boolean)

    private suspend fun evalJs(wv: WebView, script: String): String =
        withTimeoutOrNull(10_000) {
            suspendCancellableCoroutine<String> { cont ->
                wv.evaluateJavascript(script) { if (cont.isActive) cont.resume(it ?: "") }
            }
        } ?: ""

    private suspend fun evalJson(wv: WebView, script: String): JSONObject? = try {
        when (val parsed = JSONTokener(evalJs(wv, script)).nextValue()) {
            is String -> JSONObject(parsed)
            is JSONObject -> parsed
            else -> null
        }
    } catch (_: org.json.JSONException) {
        null
    }

    private suspend fun diagnoseEngine(engine: Int): PageDiagnosis {
        val o = webViews[engine]?.let { evalJson(it, JsOrchestratorEngine.buildDiagnosePageJs()) }
            ?: return PageDiagnosis()
        return PageDiagnosis(
            hasInput = o.optBoolean("hasInput"),
            hasCaptcha = o.optBoolean("hasCaptcha"),
            needsLogin = o.optBoolean("needsLogin"),
            guest = o.optBoolean("guest"),
            rateLimited = o.optBoolean("rateLimited")
        )
    }

    private suspend fun readSnapshot(wv: WebView, engine: Int, anchor: String): ResponseSnapshot {
        val o = evalJson(wv, JsOrchestratorEngine.buildReadLatestResponseJs(engine, anchor))
            ?: return ResponseSnapshot(0, "", false)
        return ResponseSnapshot(o.optInt("count"), o.optString("text"), o.optBoolean("streaming"))
    }

    /** Says what is wrong in the chat and offers a button that opens the page in question. */
    private fun reportProblem(engine: Int, reason: String) {
        val name = engines[engine].name
        addStatus("$name $reason")
        Snackbar.make(binding.rootContainer, "$name needs your attention", Snackbar.LENGTH_LONG)
            .setAnchorView(binding.inputBox)
            .setAction("Open") { showEngineLayer(engine) }
            .show()
    }

    private fun problemIn(d: PageDiagnosis): String? = when {
        d.hasCaptcha -> "is asking to verify that you are human."
        d.needsLogin -> "needs you to sign in."
        d.rateLimited -> "has reached its message limit. Try again later."
        else -> null
    }

    private suspend fun sendAndWaitForReply(engine: Int, prompt: String): String? {
        val name = engines[engine].name
        var diagnosis = diagnoseEngine(engine)
        // The page may still be loading after a new chat.
        var waited = 0
        while (!diagnosis.hasInput && problemIn(diagnosis) == null && waited < 15) {
            setStepNote("Opening $name")
            delay(1000)
            waited++
            diagnosis = diagnoseEngine(engine)
        }
        val problem = problemIn(diagnosis) ?: if (diagnosis.hasInput) null else "did not load. Check your internet connection."
        if (problem != null) {
            reportProblem(engine, problem)
            return null
        }
        val wv = webViews[engine] ?: return null

        val anchor = prompt.trim().lines().lastOrNull { it.isNotBlank() }?.trim()?.takeLast(35).orEmpty()
        val before = readSnapshot(wv, engine, "")
        if (evalJs(wv, JsOrchestratorEngine.buildSendPromptJs(prompt)).contains("NO_INPUT")) {
            reportProblem(engine, "did not accept the message.")
            return null
        }

        var lastText = ""
        var sameTicks = 0
        var silentTicks = 0
        forceNextStep = false
        repeat(MAX_TICKS) {
            delay(TICK_MS)
            val snap = readSnapshot(wv, engine, anchor)
            val isNew = snap.text.isNotBlank() && (snap.count > before.count || snap.text != before.text)
            if (forceNextStep) {
                forceNextStep = false
                return if (isNew) snap.text else lastText.ifBlank { null }
            }
            if (isNew) {
                silentTicks = 0
                setStepNote("${"%,d".format(snap.text.length)} characters so far")
                if (snap.text == lastText) sameTicks++ else sameTicks = 0
                lastText = snap.text
                // A page that still shows "stop" may only be thinking, so give it much longer.
                if (sameTicks >= if (snap.streaming) 35 else 3) return lastText
            } else {
                silentTicks++
                setStepNote("Waiting, ${silentTicks * TICK_MS / 1000}s")
                if (silentTicks % 22 == 0 && !snap.streaming) {
                    problemIn(diagnoseEngine(engine))?.let {
                        reportProblem(engine, it)
                        return null
                    }
                    if (silentTicks >= 130) {
                        reportProblem(engine, "did not answer.")
                        return lastText.ifBlank { null }
                    }
                }
            }
        }
        if (lastText.isBlank()) reportProblem(engine, "did not answer in time.")
        return lastText.ifBlank { null }
    }

    private suspend fun injectLocalFileIntoWebView(engineIdx: Int, file: File, mimeType: String) {
        val wv = webViews[engineIdx] ?: return
        val b64 = withContext(Dispatchers.IO) {
            try {
                Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
            } catch (_: Throwable) {
                null
            }
        } ?: return

        val fileId = UUID.randomUUID().toString()
        val chunkSize = 256 * 1024
        wv.evaluateJavascript(JsOrchestratorEngine.buildInitFileTransferJs(fileId, file.name, mimeType), null)
        var offset = 0
        while (offset < b64.length) {
            val end = minOf(offset + chunkSize, b64.length)
            wv.evaluateJavascript(JsOrchestratorEngine.buildAppendChunkJs(fileId, b64.substring(offset, end)), null)
            offset = end
        }
        wv.evaluateJavascript(JsOrchestratorEngine.buildCommitFilesJs(listOf(fileId)), null)
    }

    private suspend fun injectFilesIntoWebView(engineIdx: Int, files: List<StagedAttachment>) {
        val wv = webViews[engineIdx] ?: return
        val encoded = withContext(Dispatchers.IO) {
            files.mapNotNull { file ->
                try {
                    val bytes = contentResolver.openInputStream(file.uri)?.use { it.readBytes() }
                    if (bytes != null) Triple(UUID.randomUUID().toString(), file, Base64.encodeToString(bytes, Base64.NO_WRAP))
                    else null
                } catch (_: Throwable) {
                    null
                }
            }
        }
        val chunkSize = 256 * 1024
        val ids = mutableListOf<String>()
        for ((id, meta, b64) in encoded) {
            ids.add(id)
            wv.evaluateJavascript(JsOrchestratorEngine.buildInitFileTransferJs(id, meta.name, meta.mimeType), null)
            var offset = 0
            while (offset < b64.length) {
                val end = minOf(offset + chunkSize, b64.length)
                wv.evaluateJavascript(JsOrchestratorEngine.buildAppendChunkJs(id, b64.substring(offset, end)), null)
                offset = end
            }
        }
        if (ids.isNotEmpty()) {
            wv.evaluateJavascript(JsOrchestratorEngine.buildCommitFilesJs(ids), null)
        }
    }

    // ---------------------------------------------------------------- chats

    private fun setupChatList() {
        chatAdapter = ChatAdapter(
            chatMessages,
            onZipClicked = ::openZip,
            onPushZip = ::pushZip,
            onShare = ::shareText,
            onRedo = ::redoLast,
            onChoice = { if (!busy()) sendToAi(it, emptyList()) },
            onSkip = { forceNextStep = true }
        )
        // The list would keep the last tapped text in view and jump back to it while a task runs.
        binding.rvChat.layoutManager = object : LinearLayoutManager(this) {
            override fun getFocusedChild(): View? = null
        }
        binding.rvChat.adapter = chatAdapter
        binding.rvChat.itemAnimator = null
    }

    private fun initChatSessions() {
        sessions = ChatSessionStore.loadAll(this)
        val open = sessions.firstOrNull { it.mode == settings.mode }
        currentSession = open ?: freshSession().also { sessions.add(0, it) }
    }

    private fun freshSession() =
        ChatSession(mode = settings.mode, engineUrls = ChatSessionStore.freshEngineUrls(engines))

    private fun saveSessions() = ChatSessionStore.saveAll(this, sessions.filter { it.messages.isNotEmpty() })

    private fun addMessage(msg: ChatMessage) {
        binding.emptyState.isVisible = false
        if (msg.isUser && currentSession.messages.isEmpty()) {
            currentSession.title = msg.text.lineSequence().first().take(60)
        }
        currentSession.messages.add(msg)
        currentSession.updatedAt = System.currentTimeMillis()
        rememberEngineUrls()
        saveSessions()
        chatMessages.add(msg)
        chatAdapter.notifyItemInserted(chatMessages.size - 1)
        (binding.rvChat.layoutManager as LinearLayoutManager)
            .scrollToPositionWithOffset(chatMessages.size - 1, dp(8))
        renderHistory()
    }

    private fun addStatus(text: String) =
        addMessage(ChatMessage(isUser = false, senderLabel = ChatMessage.STATUS, text = text))

    @SuppressLint("NotifyDataSetChanged")
    private fun renderSession() {
        chatMessages.clear()
        chatMessages.addAll(currentSession.messages)
        chatAdapter.notifyDataSetChanged()
        binding.emptyState.isVisible = chatMessages.isEmpty()
        binding.rvChat.scrollToPosition(maxOf(0, chatMessages.size - 1))
        renderGreeting()
        renderHistory()
    }

    private fun rememberEngineUrls() {
        for (i in 0 until ENGINE_COUNT) {
            val url = webViews[i]?.url ?: continue
            if (url.startsWith("http") && i < currentSession.engineUrls.size) currentSession.engineUrls[i] = url
        }
    }

    private fun openSession(session: ChatSession) {
        if (session !== currentSession) {
            if (currentSession.messages.isNotEmpty()) rememberEngineUrls() else sessions.remove(currentSession)
            saveSessions()
        }
        currentSession = session
        renderSession()
        for (i in 0 until ENGINE_COUNT) {
            val target = session.engineUrls.getOrNull(i)?.ifBlank { null } ?: engines[i].url
            if (webViews[i]?.url == target) continue
            setEngineState(i, EngineState.LOADING)
            webViews[i]?.loadUrl(target)
        }
    }

    private fun startNewChat() {
        binding.drawerLayout.closeDrawers()
        if (currentSession.messages.isEmpty() && currentSession.mode == settings.mode) return
        val fresh = freshSession()
        sessions.add(0, fresh)
        openSession(fresh)
    }

    private fun renameSession(session: ChatSession) = askForText("Rename chat", session.title, "Title") {
        if (it.isNotEmpty()) session.title = it
        saveSessions()
        renderHistory()
    }

    private fun deleteSession(session: ChatSession) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete this chat?")
            .setMessage(session.title)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                if (session === currentSession) {
                    if (busy()) return@setPositiveButton
                    startNewChat()
                }
                sessions.remove(session)
                saveSessions()
                renderHistory()
            }
            .show()
    }

    private fun deleteAllChats() {
        if (busy()) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete all chats?")
            .setMessage("This removes every chat saved in LimeAI. Chats in your ChatGPT, Gemini, Claude and DeepSeek accounts stay there.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete all") { _, _ ->
                startNewChat()
                sessions.removeAll { it !== currentSession }
                saveSessions()
                renderHistory()
                toast("All chats deleted")
            }
            .show()
    }

    private fun openZip(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val view = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/zip")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val send = Intent(Intent.ACTION_SEND)
                .setType("application/zip")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri("", uri)
            startActivity(
                Intent.createChooser(send, "Open or share ${file.name}")
                    .putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(view))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (_: Exception) {
            toast("Could not open ${file.name}")
        }
    }

    private fun shareText(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        try {
            startActivity(Intent.createChooser(send, "Share answer"))
        } catch (_: RuntimeException) {
            toast("This answer is too long to share. Copy it instead.")
        }
    }

    // ---------------------------------------------------------------- side menu

    private fun setupDrawer() {
        binding.drawerNewChat.setOnClickListener { if (!busy()) startNewChat() }
        binding.drawerAccounts.setOnClickListener { showEngineLayer(activeEngine) }
        binding.btnDrawerSettings.setOnClickListener { showSettingsLayer() }
        binding.drawerProfile.setOnClickListener { askForName() }
        binding.btnRefreshGemini.setOnClickListener { if (!busy()) refreshGeminiChats(force = true) }
        binding.btnSearch.setOnClickListener {
            val show = !binding.etSearch.isVisible
            binding.etSearch.isVisible = show
            if (show) binding.etSearch.requestFocus() else binding.etSearch.text?.clear()
        }
        binding.etSearch.doAfterTextChanged { renderHistory() }
        binding.drawerLayout.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerOpened(drawerView: View) {
                hideKeyboard()
                refreshGeminiChats(force = false)
            }

            override fun onDrawerClosed(drawerView: View) {
                binding.etSearch.text?.clear()
                binding.etSearch.isVisible = false
                hideKeyboard()
            }
        })
    }

    /**
     * Each mode lists only its own chats. Gemini mode shows the newest chats of the Gemini
     * account; every other mode shows the chats that were made here in that mode.
     */
    private fun renderHistory() {
        val query = binding.etSearch.text?.toString()?.trim().orEmpty()
        val gemini = settings.mode == EngineConfigStore.IDX_GEMINI
        binding.geminiSection.isVisible = gemini
        binding.tvHistoryHeader.isVisible = !gemini
        binding.historyList.isVisible = !gemini
        binding.historyList.removeAllViews()
        binding.geminiList.removeAllViews()

        if (gemini) {
            val chats = settings.recentGeminiChats.filter { it.title.contains(query, ignoreCase = true) }
            chats.forEach { chat ->
                val open = geminiId(currentSession) == chat.id
                binding.geminiList.addView(drawerRow(chat.title, open) { openGeminiChat(chat) })
            }
            val note = geminiListNote.ifEmpty { if (chats.isEmpty() && query.isNotEmpty()) "No chats found" else "" }
            if (note.isNotEmpty()) binding.geminiList.addView(drawerNote(note))
            return
        }

        binding.tvHistoryHeader.text = getString(R.string.chats_header, modeName(settings.mode))
        val shown = sessions
            .filter { it.mode == settings.mode && it.messages.isNotEmpty() }
            .filter { s -> query.isEmpty() || s.title.contains(query, true) || s.messages.any { it.text.contains(query, true) } }
            .sortedByDescending { it.updatedAt }
        shown.forEach { s ->
            val row = drawerRow(s.title, s === currentSession) {
                if (s === currentSession) binding.drawerLayout.closeDrawers()
                else if (!busy()) {
                    openSession(s)
                    binding.drawerLayout.closeDrawers()
                }
            }
            row.setOnLongClickListener {
                MaterialAlertDialogBuilder(this)
                    .setTitle(s.title)
                    .setItems(arrayOf("Rename", "Delete")) { _, which -> if (which == 0) renameSession(s) else deleteSession(s) }
                    .show()
                true
            }
            binding.historyList.addView(row)
        }
        if (shown.isEmpty()) {
            binding.historyList.addView(drawerNote(if (query.isEmpty()) "Your chats will appear here" else "No chats found"))
        }
    }

    private fun drawerRow(title: String, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = title
        textSize = 15.5f
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(44)
        setPadding(dp(12), 0, dp(12), 0)
        setTextColor(color(R.color.ink))
        typeface = ResourcesCompat.getFont(context, if (selected) R.font.geist_medium else R.font.geist)
        if (selected) setBackgroundResource(R.drawable.bg_row_selected)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        setOnClickListener { onClick() }
    }

    private fun drawerNote(note: String) = TextView(this).apply {
        text = note
        textSize = 14f
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setTextColor(color(R.color.muted))
    }

    // ---------------------------------------------------------------- chats from the Gemini account

    private fun geminiIdIn(url: String): String? =
        Regex("gemini\\.google\\.com/.*?(?:app|spark/chat)/([0-9a-f]{8,})").find(url)?.groupValues?.get(1)

    private fun geminiId(session: ChatSession): String? =
        geminiIdIn(session.engineUrls.getOrNull(EngineConfigStore.IDX_GEMINI).orEmpty())

    private fun refreshGeminiChats(force: Boolean) {
        if (settings.mode != EngineConfigStore.IDX_GEMINI || isRunning) return
        if (geminiListJob?.isActive == true) return
        if (!force && System.currentTimeMillis() - geminiListLoadedAt < 60_000) return
        geminiListJob = mainScope.launch {
            geminiListNote = "Loading"
            renderHistory()
            var found: List<GeminiChat>? = null
            var signIn = false
            // Shown with the error, so that a screenshot tells which way failed.
            var requestCode = "LOADING"
            var menuCode = ""
            for (attempt in 0 until 30) {
                // Never open the page's menu while a message is being typed into it.
                if (isRunning) break
                val wv = webViews[EngineConfigStore.IDX_GEMINI]
                if (wv == null) {
                    delay(1000)
                    continue
                }
                if (requestCode in listOf("LOADING", "RUNNING")) {
                    val o = evalJson(wv, JsOrchestratorEngine.buildRequestGeminiChatsJs(GEMINI_CHATS))
                    requestCode = o?.optString("state").orEmpty().ifEmpty { "LOADING" }
                    if (requestCode == "FAILED") requestCode = o?.optString("code").orEmpty()
                    if (requestCode == "OK" || requestCode == "NONE") {
                        found = parseGeminiChats(o)
                        break
                    }
                    signIn = requestCode == "SIGNED_OUT"
                    if (signIn) break
                } else {
                    val o = evalJson(wv, JsOrchestratorEngine.buildListGeminiChatsJs(GEMINI_CHATS))
                    menuCode = o?.optString("state").orEmpty()
                    if (menuCode == "OK") {
                        found = parseGeminiChats(o)
                        break
                    }
                }
                if (attempt > 3 && engineStates[EngineConfigStore.IDX_GEMINI] == EngineState.SIGN_IN) {
                    signIn = true
                    break
                }
                delay(700)
            }
            if (found != null) {
                settings.recentGeminiChats = found
                geminiListLoadedAt = System.currentTimeMillis()
            }
            geminiListNote = when {
                found != null -> if (found.isEmpty()) "No chats in your Gemini account yet" else ""
                signIn -> "Sign in to Gemini under AI accounts to see your chats"
                isRunning -> ""
                else -> "Could not read your Gemini chats. Tap Refresh to try again. (${"$requestCode $menuCode".trim()})"
            }
            if (signIn) settings.recentGeminiChats = emptyList()
            renderHistory()
        }
    }

    private fun parseGeminiChats(o: JSONObject?): List<GeminiChat> {
        val arr = o?.optJSONArray("chats") ?: return emptyList()
        return (0 until arr.length()).map {
            val c = arr.getJSONObject(it)
            GeminiChat(c.getString("id"), c.getString("title"), c.getString("url"))
        }
    }

    /** Opens the chat on the Gemini page, then copies its messages here. */
    private fun openGeminiChat(chat: GeminiChat) {
        if (busy()) return
        geminiListJob?.cancel()
        geminiListNote = ""
        binding.drawerLayout.closeDrawers()
        val known = sessions.firstOrNull { it.mode == EngineConfigStore.IDX_GEMINI && geminiId(it) == chat.id }
        val session = known ?: freshSession().also {
            it.title = chat.title
            sessions.add(0, it)
        }
        session.engineUrls[EngineConfigStore.IDX_GEMINI] = chat.url
        openSession(session)
        launchTask {
            setSteps(listOf(ProgressStep("Loading chat from Gemini", chat.title, StepState.BUSY)), canSkip = false)
            val loaded = readGeminiHistory(chat.id)
            if (loaded.isEmpty()) {
                addStatusOnce("Gemini did not show this chat. Check AI accounts, then open it again.")
                return@launchTask
            }
            if (loaded.size >= session.messages.count { !it.isStatus }) {
                val zips = session.messages.filter { it.zipFile != null }.associateBy { it.text }
                session.messages.clear()
                session.messages.addAll(loaded.map { zips[it.text] ?: it })
                saveSessions()
            }
            if (currentSession === session) renderSession()
        }
    }

    /** Not saved, so a chat that failed to load stays empty and can simply be opened again. */
    private fun addStatusOnce(text: String) {
        chatMessages.add(ChatMessage(isUser = false, senderLabel = ChatMessage.STATUS, text = text))
        chatAdapter.notifyItemInserted(chatMessages.size - 1)
    }

    private suspend fun readGeminiHistory(id: String): List<ChatMessage> {
        var requestFailed = false
        var last = -1
        var stable = 0
        repeat(40) {
            delay(700)
            val wv = webViews[EngineConfigStore.IDX_GEMINI] ?: return@repeat
            if (!requestFailed) {
                val o = evalJson(wv, JsOrchestratorEngine.buildRequestGeminiHistoryJs(id))
                when (o?.optString("state")) {
                    "OK" -> return parseGeminiMessages(o)
                    "FAILED", "NONE", "SIGNED_OUT" -> requestFailed = true
                }
                return@repeat
            }
            // The second way: read what the page itself shows, once it stops growing.
            val o = evalJson(wv, JsOrchestratorEngine.buildReadGeminiHistoryJs()) ?: return@repeat
            if (!o.optString("url").contains(id)) return@repeat
            val size = o.getJSONArray("messages").toString().length
            if (o.getJSONArray("messages").length() == 0) return@repeat
            stable = if (size == last) stable + 1 else 0
            last = size
            if (stable >= 2) return parseGeminiMessages(o)
        }
        return emptyList()
    }

    private fun parseGeminiMessages(o: JSONObject): List<ChatMessage> {
        val arr = o.getJSONArray("messages")
        return (0 until arr.length()).map {
            val m = arr.getJSONObject(it)
            val user = m.getBoolean("user")
            ChatMessage(
                isUser = user,
                senderLabel = if (user) "You" else "Answer",
                text = m.getString("text").let { if (user) ProjectFiles.withoutNote(it) else it },
                summary = if (user) "" else "Gemini"
            )
        }
    }

    // ---------------------------------------------------------------- settings

    private fun themeTabs() = listOf(binding.themeSystem, binding.themeLight, binding.themeDark)

    private fun setupSettingsLayer() {
        binding.btnCloseSettings.setOnClickListener { showChatLayer() }
        themeTabs().forEachIndexed { i, tab ->
            tab.setOnClickListener {
                settings.nightMode = NIGHT_MODES[i]
                styleSegments(themeTabs(), i)
                AppCompatDelegate.setDefaultNightMode(NIGHT_MODES[i])
                if (isRunning) toast("The new look appears when the current task is done")
            }
        }
        binding.rowTeam.setOnClickListener { setMode(MODE_TEAM) }
        binding.rowSingle.setOnClickListener { chooseSingleAi() }
        listOf(binding.rowAccount0, binding.rowAccount1, binding.rowAccount2, binding.rowAccount3)
            .forEachIndexed { i, row -> row.setOnClickListener { showEngineLayer(i) } }
        binding.rowAutoSave.setOnClickListener {
            settings.autoSaveZip = !settings.autoSaveZip
            binding.swAutoSave.isChecked = settings.autoSaveZip
        }
        binding.rowGitHub.setOnClickListener { if (GitHubSyncManager.isConnected(this)) disconnectGitHub() else connectGitHub() }
        binding.rowRepo.setOnClickListener { chooseRepo() }
        binding.rowAlways.setOnClickListener { resetAlwaysAllowed() }
        binding.rowName.setOnClickListener { askForName() }
        binding.rowUpdate.setOnClickListener { AppUpdater.checkForUpdate(this, mainScope, showNoUpdateToast = true) }
        binding.rowDeleteAll.setOnClickListener { deleteAllChats() }
        binding.rowModel.setOnClickListener {
            askForText("Gemini model", settings.geminiModel, "Leave empty to use Gemini's own choice") {
                settings.geminiModel = it
                renderSettings()
            }
        }
        binding.rowUrls.setOnClickListener { editUrls() }
    }

    private fun renderSettings() {
        styleSegments(themeTabs(), NIGHT_MODES.indexOf(settings.nightMode).coerceAtLeast(0))
        val team = settings.mode == MODE_TEAM
        binding.radioTeam.setBackgroundResource(if (team) R.drawable.bg_radio_on else R.drawable.bg_radio_off)
        binding.radioSingle.setBackgroundResource(if (team) R.drawable.bg_radio_off else R.drawable.bg_radio_on)
        binding.tvSingleAi.text = if (team) "Talk to one AI directly" else modeName(settings.mode)
        binding.swAutoSave.isChecked = settings.autoSaveZip
        val connected = GitHubSyncManager.isConnected(this)
        binding.tvGitHub.text = if (connected) "Connected as ${GitHubSyncManager.getUsername(this)}" else "Not connected"
        binding.tvRepo.text = repoLabel()
        val always = GitHubSyncManager.alwaysAllowed(this)
        binding.rowAlways.isVisible = always.isNotEmpty()
        binding.tvAlways.text = always.sorted().joinToString("\n")
        binding.tvName.text = settings.userName.ifEmpty { "Not set" }
        binding.tvVersion.text = getString(R.string.version, BuildConfig.VERSION_NAME)
        binding.tvModel.text = settings.geminiModel.ifEmpty { "Gemini's own choice" }
    }

    private fun chooseSingleAi() {
        if (busy()) return
        val names = engines.map { it.name }.toTypedArray()
        val checked = if (settings.mode == MODE_TEAM) settings.lastSingle else settings.mode
        MaterialAlertDialogBuilder(this)
            .setTitle("Which AI should answer?")
            .setSingleChoiceItems(names, checked) { dialog, which ->
                dialog.dismiss()
                setMode(which)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askForName() = askForText("Your name", settings.userName, "Name") {
        settings.userName = it
        renderGreeting()
        renderSettings()
    }

    private fun askForText(title: String, value: String, hint: String, onSave: (String) -> Unit) {
        val v = DialogInputBinding.inflate(layoutInflater)
        v.etValue.setText(value)
        v.etValue.hint = hint
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(v.root)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ -> onSave(v.etValue.text.toString().trim()) }
            .show()
    }

    private fun editUrls() {
        if (busy()) return
        val v = DialogUrlsBinding.inflate(layoutInflater)
        val fields: List<EditText> = listOf(v.etUrl0, v.etUrl1, v.etUrl2, v.etUrl3)
        fields.forEachIndexed { i, f -> f.setText(engines[i].url) }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("AI web addresses")
            .setView(v.root)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Reset") { _, _ -> applyUrls(EngineConfigStore.resetUrls(this).map { it.url }) }
            .setPositiveButton("Save", null)
            .show()
        // Set here so that a wrong address keeps the dialog open.
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val urls = fields.map { it.text.toString().trim() }
            val wrong = urls.indexOfFirst { !URLUtil.isHttpsUrl(it) || Uri.parse(it).host.isNullOrBlank() }
            if (wrong >= 0) {
                fields[wrong].error = "Use a full address that starts with https://"
                fields[wrong].requestFocus()
            } else {
                applyUrls(urls)
                dialog.dismiss()
            }
        }
    }

    private fun applyUrls(urls: List<String>) {
        urls.forEachIndexed { i, url ->
            if (engines[i].url == url) return@forEachIndexed
            engines[i].url = url
            currentSession.engineUrls[i] = url
            setEngineState(i, EngineState.LOADING)
            webViews[i]?.loadUrl(url)
        }
        EngineConfigStore.saveEngines(this, engines)
        toast("Saved")
    }

    // ---------------------------------------------------------------- GitHub

    private fun repoLabel() =
        "${GitHubSyncManager.getSelectedRepo(this)}, branch ${GitHubSyncManager.getSelectedBranch(this)}"

    private enum class Permission { DECLINE, ONCE, ALWAYS }

    /** Where files made in this chat go, or null when they stay on the phone. */
    private fun chatTarget(): GitHubPublisher.Target? = currentSession
        .takeIf { it.pushRepo.isNotEmpty() && GitHubSyncManager.isConnected(this) }
        ?.let { GitHubPublisher.Target(it.pushRepo, it.pushBranch) }

    /** The message asks for an upload: finds the repository and gets permission before any work starts. */
    private fun sendWithGitHub(prompt: String, files: List<StagedAttachment>, wish: PushIntent.Result) {
        if (busy()) return
        val attachedZip = files.singleOrNull()?.takeIf { it.name.endsWith(".zip", ignoreCase = true) }
        val lastZip = currentSession.messages.lastOrNull { it.zipFile?.exists() == true }?.zipFile
        showUserMessage(prompt, files)
        launchTask {
            setSteps(listOf(ProgressStep("Checking your GitHub repository", "", StepState.BUSY)), canSkip = false)
            var named: String? = null
            val target = try {
                named = wish.repo ?: ownRepoNamedIn(prompt)
                val repo = named ?: currentSession.pushRepo.ifEmpty { GitHubSyncManager.getSelectedRepo(this) }
                val branch = wish.branch ?: when {
                    repo.equals(currentSession.pushRepo, true) -> currentSession.pushBranch
                    repo.equals(GitHubSyncManager.getSelectedRepo(this), true) -> GitHubSyncManager.getSelectedBranch(this)
                    else -> null
                }
                GitHubPublisher(this).open(repo, branch)
            } catch (e: GitHubPublisher.Problem) {
                addStatus(e.message.orEmpty())
                null
            }
            val onlyCommand = wish.isOnlyCommand(named)
            val useZip = onlyCommand && !wish.future
            val zipName = if (!useZip) null else attachedZip?.name ?: lastZip?.name?.takeIf { files.isEmpty() }
            if (target == null || !mayUpload(target, zipName)) {
                if (!onlyCommand) runAi(prompt, files)
                return@launchTask
            }
            if (currentSession.pushRepo != target.repo || currentSession.pushBranch != target.branch) currentSession.pushSha = ""
            currentSession.pushRepo = target.repo
            currentSession.pushBranch = target.branch
            saveSessions()
            if (zipName != null) {
                val changes = withContext(Dispatchers.IO) {
                    try {
                        (if (attachedZip != null) contentResolver.openInputStream(attachedZip.uri) else lastZip?.inputStream())
                            ?.let(ZipPackager::readZip)
                    } catch (_: java.io.IOException) {
                        null
                    }
                }
                if (changes.isNullOrEmpty()) addStatus("Could not find any files in $zipName.") else publish(target, changes, prompt)
            } else if (onlyCommand && files.isEmpty()) {
                val again = if (allowedOnce == null) "" else " You allowed one upload. LimeAI asks again before the one after it."
                addStatus("Files made in this chat will go to ${target.repo}, branch ${target.branch}.$again")
            } else {
                runWithGitHub(prompt, files, target, asked = true)
            }
        }
    }

    private suspend fun ownRepoNamedIn(prompt: String): String? = try {
        PushIntent.namedRepo(prompt, GitHubSyncManager.fetchUserRepos(GitHubSyncManager.getToken(this)).map { it.fullName })
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun pushZip(zip: File) {
        if (busy()) return
        if (!GitHubSyncManager.isConnected(this)) {
            connectGitHub { pushZip(zip) }
            return
        }
        launchTask {
            setSteps(listOf(ProgressStep("Checking your GitHub repository", "", StepState.BUSY)), canSkip = false)
            try {
                val target = chatTarget()
                    ?: GitHubPublisher(this).open(GitHubSyncManager.getSelectedRepo(this), GitHubSyncManager.getSelectedBranch(this))
                if (!mayUpload(target, zip.name)) return@launchTask
                val changes = withContext(Dispatchers.IO) { ZipPackager.readZip(zip.inputStream()) }
                if (changes.isEmpty()) addStatus("There are no files in ${zip.name}.")
                else publish(target, changes, currentSession.title)
            } catch (e: GitHubPublisher.Problem) {
                addStatus(e.message.orEmpty())
            } catch (_: java.io.IOException) {
                addStatus("Could not open ${zip.name}.")
            }
        }
    }

    /** An upload changes a real repository, so it needs a yes: for this time, or for this repository from now on. */
    private suspend fun mayUpload(target: GitHubPublisher.Target, what: String?): Boolean {
        val once = currentSession.id to target.repo
        if (target.repo in GitHubSyncManager.alwaysAllowed(this) || allowedOnce == once) return true
        tellIfAway("LimeAI needs your permission", "Upload to ${target.repo}?")
        val answer = askInChat(target, what)
        when (answer) {
            Permission.DECLINE -> {
                currentSession.pushRepo = ""
                addStatus("Nothing is uploaded. Ask again in the chat whenever you want it on GitHub.")
                return false
            }
            Permission.ONCE -> allowedOnce = once
            Permission.ALWAYS -> {
                GitHubSyncManager.allowAlways(this, target.repo)
                renderSettings()
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 && !TaskService.canNotify(this)) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        return true
    }

    /** Shows the question as a card over the message box until it is answered or the task is stopped. */
    private suspend fun askInChat(target: GitHubPublisher.Target, what: String?): Permission {
        val card = binding.permissionCard
        card.tvTarget.text = getString(R.string.repo_and_branch, target.repo, target.branch)
        card.tvWhat.text = buildString {
            append(if (what != null) "$what goes there as one commit." else "Files made in this chat go there.")
            append(" Files with the same name are replaced. The AI sites get the code of this project.")
            if (target.repo.equals(AppUpdater.REPO, true)) append(" This is LimeAI's own repository, so a finished build updates this app.")
        }
        card.tvMore.text = "If the build on GitHub fails, the AI reads the error, fixes the code and uploads again, up to $MAX_FIXES times. " +
            "Key files such as .jks and .env are never sent to the AI sites.\n\n" +
            "Allow is for this one upload and its fixes. Always allow is for every upload to this repository, and you can take it back in Settings."
        card.tvMore.isVisible = false
        card.ivMore.rotation = 0f
        card.btnMore.setOnClickListener {
            card.tvMore.isVisible = !card.tvMore.isVisible
            card.ivMore.rotation = if (card.tvMore.isVisible) 180f else 0f
        }
        card.root.isVisible = true
        binding.inputBox.isVisible = false
        binding.rvChat.post { binding.rvChat.scrollToPosition(chatAdapter.itemCount - 1) }
        try {
            return suspendCancellableCoroutine { cont ->
                fun choose(p: Permission) {
                    if (cont.isActive) cont.resume(p)
                }
                card.btnAllow.setOnClickListener { choose(Permission.ONCE) }
                card.btnAlways.setOnClickListener { choose(Permission.ALWAYS) }
                card.btnDecline.setOnClickListener { choose(Permission.DECLINE) }
            }
        } finally {
            card.root.isVisible = false
            binding.inputBox.isVisible = true
        }
    }

    /** Lets the AI work on the project in the repository and uploads what it makes. */
    private suspend fun runWithGitHub(prompt: String, files: List<StagedAttachment>, target: GitHubPublisher.Target, asked: Boolean) {
        TaskService.start(this)
        val context = try {
            setSteps(listOf(ProgressStep("Reading ${target.repo}", "", StepState.BUSY)), canSkip = false)
            val github = GitHubPublisher(this)
            val head = github.head(target)
            val isNew = head != null && head.sha != currentSession.pushSha
            val project = if (head != null && isNew) github.readProject(target, head) else null
            val file = project?.let { text ->
                withContext(Dispatchers.IO) { File(cacheDir, ProjectFiles.REPO_FILE).apply { writeText(text) } }
            }
            GitHubContext(ProjectFiles.note(target.repo, attached = file != null, exists = head != null && !isNew), file) to head?.sha.orEmpty()
        } catch (e: GitHubPublisher.Problem) {
            addStatus(e.message.orEmpty())
            return
        }
        val draft = runAi(prompt, files, context.first)
        if (draft == null) {
            allowedOnce = null
            tellIfAway("LimeAI stopped", "There was no answer. Open the app to see why.")
            return
        }
        currentSession.pushSha = context.second
        val changes = ProjectFiles.changesIn(draft)
        if (changes.isEmpty()) {
            allowedOnce = null
            if (asked) addStatus("This answer has no project files, so nothing was uploaded.")
            tellIfAway("Your answer is ready", currentSession.title)
        } else if (mayUpload(target, null)) {
            publish(target, changes, prompt)
        }
    }

    private fun showGitHubSteps(at: Int) {
        val titles = listOf("Uploading to GitHub", "GitHub is building", "Looking for the release")
        setSteps(titles.mapIndexed { i, title ->
            ProgressStep(title, "", if (i < at) StepState.DONE else if (i == at) StepState.BUSY else StepState.WAITING)
        }, canSkip = false)
        // The answer above can be long, and the build is what matters now.
        binding.rvChat.scrollToPosition(chatAdapter.itemCount - 1)
    }

    /**
     * Uploads, waits for the build and reports the release. When the build fails, the AI gets the
     * error, fixes its code, and it starts over.
     */
    private suspend fun publish(target: GitHubPublisher.Target, first: List<ProjectFiles.Change>, prompt: String) {
        TaskService.start(this)
        allowedOnce = null
        val github = GitHubPublisher(this)
        val log = mutableListOf<String>()
        var changes = first
        var fixes = 0
        var paths = emptySet<String>()
        try {
            while (true) {
                showGitHubSteps(0)
                val head = github.head(target)
                val resolved = ProjectFiles.resolve(changes, head?.paths.orEmpty()) { github.readFile(target, it) }
                val report: String
                var link = ""
                if (resolved.problems.isEmpty()) {
                    val title = prompt.lineSequence().first().take(60)
                    val message = if (fixes == 0) "LimeAI: $title" else "LimeAI: fix the build, try $fixes"
                    val upload = github.upload(target, resolved.files, message, ::setStepNote)
                    currentSession.pushSha = upload.sha
                    paths = upload.paths
                    val count = if (upload.count == 1) "1 file" else "${upload.count} files"
                    if (!upload.changed && fixes > 0) {
                        finish("The last fix changed nothing, so the build of ${target.repo} still fails.\n\n${log.last()}", "Build failed", log)
                        return
                    }
                    log += if (upload.changed) "Uploaded $count: ${upload.url}" else "The repository already had these $count."
                    addStatus(if (upload.changed) "Uploaded $count to ${target.repo}. Waiting for the build." else "${target.repo} already has these files. Checking its build.")

                    showGitHubSteps(1)
                    when (val build = github.watch(target, upload.sha, ::setStepNote)) {
                        is GitHubPublisher.Build.None -> {
                            val why = if (ProjectFiles.hasWorkflow(paths)) "Its workflow did not start for branch ${target.branch}, so there is no new release."
                            else "This repository has no build, so there is no APK or release."
                            finish("**Uploaded.** $count are in [${target.repo}](${upload.url}). $why", "Uploaded to GitHub", log)
                            return
                        }
                        is GitHubPublisher.Build.Passed -> {
                            showGitHubSteps(2)
                            val release = github.findRelease(target, build.startedAt)
                            log += "The build passed: ${build.url}"
                            if (release == null) {
                                finish("**The build passed**, but it did not publish a release with an APK. The files are in [${target.repo}](${upload.url}) and the result is on the [build page](${build.url}).", "Built on GitHub", log)
                            } else {
                                val tries = if (fixes == 0) "" else if (fixes == 1) " The build failed once and is fixed now." else " The build failed $fixes times and is fixed now."
                                finish("**Done.** [${release.name}](${release.url}) is released from ${target.repo}.$tries\n\n[Download ${release.apkName}](${release.apkUrl})", "Released on GitHub", log)
                                if (target.repo.equals(AppUpdater.REPO, true)) AppUpdater.checkForUpdate(this, mainScope)
                            }
                            return
                        }
                        is GitHubPublisher.Build.Cancelled -> {
                            finish("The files are uploaded, but the [build](${build.url}) was cancelled on GitHub.", "Build cancelled", log)
                            return
                        }
                        is GitHubPublisher.Build.TooLong -> {
                            finish("The files are uploaded, but the [build](${build.url}) is still not done after 45 minutes. Look at it on GitHub.", "Still building", log)
                            return
                        }
                        is GitHubPublisher.Build.Failed -> {
                            report = build.report
                            link = build.url
                        }
                    }
                } else {
                    report = resolved.problems.joinToString("\n\n")
                }

                val headline = BuildLog.headline(if (link.isEmpty()) report else report.substringAfter(":\n"))
                log += if (link.isEmpty()) "Not uploaded: $headline" else "The build failed: $headline\n$link"
                if (fixes == MAX_FIXES) {
                    val state = if (link.isEmpty()) "The last fix could not be uploaded." else "The code on branch ${target.branch} does not build. See the [failed build]($link)."
                    finish("**Not done.** The AI tried $MAX_FIXES fixes and it still does not work. $state No new version was released.\n\nLast error: `${headline.replace("`", "'")}`", "Build failed", log)
                    return
                }
                fixes++
                addStatus((if (link.isEmpty()) "These files are not ready to upload" else "The build failed") + ": $headline\nFixing it now, try $fixes of $MAX_FIXES.")
                val fixed = askForFix(github, target, report, paths + head?.paths.orEmpty(), fixes)
                if (fixed == null) {
                    finish("**Not done.** The AI did not send a fix, so ${target.repo} has no new release. Write \"fix the build and upload to GitHub\" to go on.\n\nLast error: `${headline.replace("`", "'")}`", "Build failed", log)
                    return
                }
                // Nothing of a refused answer is in the repository yet, so its good files go along again.
                changes = if (link.isEmpty()) changes.filter { old -> fixed.none { it.path == old.path } } + fixed else fixed
            }
        } catch (e: GitHubPublisher.Problem) {
            addStatus(e.message.orEmpty())
            tellIfAway("GitHub upload stopped", e.message.orEmpty())
        }
    }

    /** In team mode Claude looks for the cause first. The AI that wrote the code then fixes it. */
    private suspend fun askForFix(
        github: GitHubPublisher, target: GitHubPublisher.Target, report: String, paths: Set<String>, attempt: Int
    ): List<ProjectFiles.Change>? {
        val team = currentSession.mode == MODE_TEAM
        val writer = if (team) EngineConfigStore.IDX_GEMINI else currentSession.mode
        val name = engines[writer].name
        setSteps(listOf(ProgressStep("Reading the failed files", "", StepState.BUSY)), canSkip = false)
        val inReport = FILE_NAME_IN_REPORT.findAll(report).map { it.value }.toSet()
        val wanted = paths.filter { p -> ProjectFiles.mayShow(p) && inReport.any { it == p || it.endsWith("/$p") } }
            .ifEmpty { paths.filter { (it.contains(".gradle") || it.startsWith(ProjectFiles.WORKFLOWS) || it.endsWith("package.json")) && ProjectFiles.isReadable(it) } }
        val current = linkedMapOf<String, String>()
        for (p in wanted.take(6)) {
            val text = github.readFile(target, p) ?: continue
            if (current.values.sumOf { it.length } + text.length <= 60_000) current[p] = text
        }

        var advice = ""
        if (team) {
            setSteps(listOf(ProgressStep("Claude is looking for the cause", "", StepState.BUSY), ProgressStep("$name will fix it", "", StepState.WAITING)))
            val code = current.entries.joinToString("\n\n") { "${it.key}:\n````\n${it.value.trimEnd()}\n````" }
            advice = sendAndWaitForReply(
                EngineConfigStore.IDX_CLAUDE,
                "The build of ${target.repo} on GitHub failed. Find the exact cause and list the exact changes that fix it, file by file. " +
                    "Also list any other mistake in this code that would fail the next build. Do not rewrite whole files.\n\n$report\n\n$code\n[GitHub-Review-$attempt]"
            ).orEmpty()
        }
        val step = ProgressStep("$name is fixing it, try $attempt of $MAX_FIXES", "", StepState.BUSY)
        setSteps(if (team) listOf(ProgressStep("Claude looked for the cause", "", StepState.DONE), step) else listOf(step))
        attachFiles(writer, emptyList())
        val reply = sendAndWaitForReply(writer, ProjectFiles.fixRequest(target.repo, report, advice, current, attempt)) ?: return null
        val zip = withContext(Dispatchers.IO) { ZipPackager.packageResponseToZip(this@MainActivity, reply, currentSession.title) }
        addAnswer(reply, zip, "$name, fix $attempt", advice)
        return ProjectFiles.changesIn(reply).ifEmpty { null }
    }

    /** The last message of an upload, also as a notification when the user is in another app. */
    private suspend fun finish(text: String, summary: String, log: List<String>) {
        addAnswer(text, null, summary, log.joinToString("\n\n"))
        tellIfAway(summary, MarkdownText.style(text, 0, android.graphics.Typeface.DEFAULT).toString().lineSequence().first())
    }

    private fun tellIfAway(title: String, text: String) {
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) TaskService.tell(this, title, text)
    }

    private fun resetAlwaysAllowed() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Ask before every upload?")
            .setMessage("LimeAI uploads to these repositories without asking:\n\n${GitHubSyncManager.alwaysAllowed(this).sorted().joinToString("\n")}")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Ask again") { _, _ ->
                GitHubSyncManager.askAgain(this)
                renderSettings()
            }
            .show()
    }

    private fun connectGitHub(onWithout: (() -> Unit)? = null, onConnected: () -> Unit = {}) {
        val v = DialogGithubBinding.inflate(layoutInflater)
        v.etClientId.setText(GitHubSyncManager.getClientId(this))
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Connect GitHub")
            .setView(v.root)
            .setNegativeButton("Cancel", null)
            .apply { if (onWithout != null) setNeutralButton("Send without GitHub") { _, _ -> onWithout() } }
            .create()
        var login: Job? = null
        fun status(text: String) {
            v.tvGitHubStatus.isVisible = true
            v.tvGitHubStatus.text = text
        }
        v.btnGetCode.setOnClickListener {
            val clientId = v.etClientId.text.toString().trim()
            if (clientId.isEmpty()) {
                v.etClientId.error = "Enter the Client ID first"
                return@setOnClickListener
            }
            GitHubSyncManager.saveClientId(this, clientId)
            login?.cancel()
            v.codeBox.isVisible = false
            status("Getting a code")
            login = mainScope.launch {
                try {
                    val device = GitHubSyncManager.requestDeviceCode(clientId)
                    v.tvUserCode.text = device.userCode
                    v.codeBox.isVisible = true
                    status("Waiting for you to approve on GitHub")
                    v.btnOpenGitHub.setOnClickListener { copyAndOpen(device.userCode, device.verificationUri) }
                    val token = GitHubSyncManager.pollAccessToken(
                        clientId, device.deviceCode, device.interval, device.expiresIn
                    )
                    GitHubSyncManager.saveSession(this@MainActivity, token, GitHubSyncManager.fetchAuthenticatedUser(token))
                    toast("GitHub connected")
                    renderSettings()
                    dialog.dismiss()
                    onConnected()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    v.codeBox.isVisible = false
                    status(e.message ?: "Could not reach GitHub")
                }
            }
        }
        dialog.setOnDismissListener { login?.cancel() }
        dialog.setCanceledOnTouchOutside(false)
        dialog.show()
    }

    private fun copyAndOpen(code: String, url: String) {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("GitHub code", code))
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            toast("Open $url in a browser")
        }
    }

    private fun disconnectGitHub() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Disconnect GitHub?")
            .setMessage("You are connected as ${GitHubSyncManager.getUsername(this)}.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Disconnect") { _, _ ->
                GitHubSyncManager.logout(this)
                renderSettings()
            }
            .show()
    }

    private fun chooseRepo() {
        val v = DialogRepoBinding.inflate(layoutInflater)
        v.etRepo.setText(GitHubSyncManager.getSelectedRepo(this))
        v.etBranch.setText(GitHubSyncManager.getSelectedBranch(this))
        v.btnPickRepo.isVisible = GitHubSyncManager.isConnected(this)
        v.btnPickRepo.setOnClickListener { pickRepo(v) }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Where to push")
            .setView(v.root)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .show()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val repo = v.etRepo.text.toString().trim()
            if (!Regex("[\\w.-]+/[\\w.-]+").matches(repo)) {
                v.etRepo.error = "Write it as owner/name"
                return@setOnClickListener
            }
            GitHubSyncManager.saveRepoSelection(this, repo, v.etBranch.text.toString())
            renderSettings()
            dialog.dismiss()
        }
    }

    private fun pickRepo(v: DialogRepoBinding) {
        v.btnPickRepo.text = getString(R.string.loading)
        mainScope.launch {
            try {
                val repos = GitHubSyncManager.fetchUserRepos(GitHubSyncManager.getToken(this@MainActivity))
                if (repos.isEmpty()) toast("No repositories found")
                else MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Your repositories")
                    .setItems(repos.map { if (it.isPrivate) "${it.fullName} (private)" else it.fullName }.toTypedArray()) { _, i ->
                        v.etRepo.setText(repos[i].fullName)
                        v.etBranch.setText(repos[i].defaultBranch)
                    }
                    .show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(e.message ?: "Could not reach GitHub")
            }
            v.btnPickRepo.text = getString(R.string.choose_repo)
        }
    }

    // ---------------------------------------------------------------- files

    private fun extractUris(data: Intent?): List<Uri> {
        if (data == null) return emptyList()
        val list = mutableListOf<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) clip.getItemAt(i)?.uri?.let { list.add(it) }
        } else {
            data.data?.let { list.add(it) }
        }
        return list
    }

    private fun resolveFileMeta(uri: Uri): StagedAttachment {
        var name = "attachment"
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) name = c.getString(idx) ?: name
        }
        val mime = contentResolver.getType(uri) ?: "application/octet-stream"
        return StagedAttachment(uri, name, mime)
    }

    private companion object {
        const val ENGINE_COUNT = 4
        const val MAX_ROUNDS = 3
        const val GEMINI_CHATS = 5
        const val MAX_FIXES = 5
        val FILE_NAME_IN_REPORT = Regex("[\\w.@()/-]+\\.\\w{1,10}")
        const val TICK_MS = 900L
        /** About ten minutes. Long answers keep going as long as they grow. */
        const val MAX_TICKS = 670
        const val ATTACHED = "[Attached: "
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36"
        val NIGHT_MODES = listOf(
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            AppCompatDelegate.MODE_NIGHT_NO,
            AppCompatDelegate.MODE_NIGHT_YES
        )
    }
}
