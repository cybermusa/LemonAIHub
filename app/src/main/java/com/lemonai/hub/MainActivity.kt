package com.lemonai.hub

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.util.Base64
import android.view.LayoutInflater
import android.view.View
import android.webkit.CookieManager
import android.webkit.PermissionRequest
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
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.lemonai.hub.databinding.ActivityMainBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var engines: MutableList<AiEngineConfig>
    private lateinit var chatAdapter: ChatAdapter

    private val chatMessages = mutableListOf<ChatMessage>()
    private val webViews = arrayOfNulls<WebView>(4)
    private val isEngineReady = BooleanArray(4) { false }

    private var activeEngineViewIndex = 0
    private var isEngineLayerOpen = false
    private var isAutoPipelineMode = true

    private var pendingWebFileCallback: ValueCallback<Array<Uri>>? = null

    private data class StagedAttachment(
        val uri: Uri,
        val name: String,
        val mimeType: String
    )
    private val stagedAttachments = mutableListOf<StagedAttachment>()

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var pipelineJob: Job? = null

    private val cleanMobileUserAgent =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36"

    private val webViewFilePickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val cb = pendingWebFileCallback
            pendingWebFileCallback = null
            if (cb == null) return@registerForActivityResult
            if (result.resultCode != RESULT_OK || result.data == null) {
                cb.onReceiveValue(null)
                return@registerForActivityResult
            }
            val uris = extractUris(result.data)
            cb.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        }

    private val chatFilePickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK || result.data == null) return@registerForActivityResult
            extractUris(result.data).forEach { uri ->
                stagedAttachments.add(resolveFileMeta(uri))
            }
            renderAttachmentChips()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        engines = EngineConfigStore.loadEngines(this)
        setupEdgeToEdgeInsets()
        setupChatRecyclerView()
        setupCookiesAndAllFourWebViews()
        setupTopBarAndMenu()
        setupEngineOverlayControls()
        setupBottomPromptBar()
        setupBackNavigation()

        showChatLayer()
    }

    /**
     * Fixes Android 15 edge-to-edge overlap so top headers never touch the status bar/network icons
     * and the bottom input bar rises cleanly above the navigation bar and keyboard.
     */
    private fun setupEdgeToEdgeInsets() {
        val baseDockBottom = (10 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())

            binding.chatTopBar.setPadding(
                binding.chatTopBar.paddingLeft,
                sysBars.top,
                binding.chatTopBar.paddingRight,
                binding.chatTopBar.paddingBottom
            )
            binding.engineTopBar.setPadding(
                binding.engineTopBar.paddingLeft,
                sysBars.top,
                binding.engineTopBar.paddingRight,
                binding.engineTopBar.paddingBottom
            )

            val bottomInset = maxOf(sysBars.bottom, ime.bottom)
            binding.bottomDock.setPadding(
                binding.bottomDock.paddingLeft,
                binding.bottomDock.paddingTop,
                binding.bottomDock.paddingRight,
                baseDockBottom + bottomInset
            )
            insets
        }
        ViewCompat.requestApplyInsets(binding.rootContainer)
    }

    private fun setupChatRecyclerView() {
        chatAdapter = ChatAdapter(chatMessages) { zipFile ->
            shareOrOpenZip(zipFile)
        }
        binding.rvChat.layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        binding.rvChat.adapter = chatAdapter
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupCookiesAndAllFourWebViews() {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        binding.webViewContainer.removeAllViews()

        for (i in 0 until 4) {
            val wv = WebView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                // All 4 WebViews remain VISIBLE at full layout size inside engineLayer (behind chatLayer)
                // so background JS timers and streaming responses never throttle.
                visibility = View.VISIBLE
                setLayerType(View.LAYER_TYPE_HARDWARE, null)

                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    databaseEnabled = true
                    allowFileAccess = true
                    allowContentAccess = true
                    mediaPlaybackRequiresUserGesture = false
                    loadWithOverviewMode = true
                    useWideViewPort = true
                    builtInZoomControls = false
                    displayZoomControls = false
                    setSupportMultipleWindows(false)
                    javaScriptCanOpenWindowsAutomatically = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    cacheMode = WebSettings.LOAD_DEFAULT
                    userAgentString = cleanMobileUserAgent
                }

                cm.setAcceptThirdPartyCookies(this, true)

                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        isEngineReady[i] = true
                        updateEnginesLiveBadge()
                        cm.flush()
                    }
                }

                webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                        if (isEngineLayerOpen && i == activeEngineViewIndex) {
                            if (newProgress < 100) {
                                binding.engineProgress.visibility = View.VISIBLE
                                binding.engineProgress.progress = newProgress
                            } else {
                                binding.engineProgress.visibility = View.GONE
                            }
                        }
                    }

                    override fun onShowFileChooser(
                        webView: WebView?,
                        filePathCallback: ValueCallback<Array<Uri>>?,
                        fileChooserParams: FileChooserParams?
                    ): Boolean {
                        pendingWebFileCallback?.onReceiveValue(null)
                        pendingWebFileCallback = filePathCallback
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                        }
                        try {
                            webViewFilePickerLauncher.launch(
                                Intent.createChooser(intent, "Select video, photo, ZIP, or file")
                            )
                        } catch (e: Exception) {
                            pendingWebFileCallback = null
                            return false
                        }
                        return true
                    }

                    override fun onPermissionRequest(request: PermissionRequest?) {
                        request?.grant(request.resources)
                    }
                }

                setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                    try {
                        val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
                        val req = DownloadManager.Request(Uri.parse(url)).apply {
                            setMimeType(mimeType)
                            addRequestHeader("User-Agent", userAgent)
                            CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
                            setTitle(fileName)
                            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                        }
                        (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                        Toast.makeText(this@MainActivity, "Downloading: $fileName", Toast.LENGTH_SHORT).show()
                    } catch (_: Exception) {
                    }
                }
            }

            webViews[i] = wv
            binding.webViewContainer.addView(wv)
            wv.loadUrl(engines[i].url)
            wv.onResume()
        }
        selectEngineTab(0)
    }

    private fun setupTopBarAndMenu() {
        binding.btnEnginePill.setOnClickListener { showEngineLayer(0) }
        binding.btnOpenLoginHint.setOnClickListener { showEngineLayer(0) }

        binding.btnMenu.setOnClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            popup.menuInflater.inflate(R.menu.menu_main, popup.menu)
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.menu_engines -> {
                        showEngineLayer(activeEngineViewIndex)
                        true
                    }
                    R.id.menu_mode_pipeline -> {
                        isAutoPipelineMode = true
                        binding.tvModeSubtitle.text = "Auto Team: ChatGPT -> Gemini -> Claude"
                        Toast.makeText(this, "Auto Team Pipeline enabled", Toast.LENGTH_SHORT).show()
                        true
                    }
                    R.id.menu_mode_direct -> {
                        isAutoPipelineMode = false
                        binding.tvModeSubtitle.text = "Direct Mode: Gemini Only"
                        Toast.makeText(this, "Direct Gemini mode enabled", Toast.LENGTH_SHORT).show()
                        true
                    }
                    R.id.menu_settings -> {
                        showSettingsDialog()
                        true
                    }
                    R.id.menu_clear_chat -> {
                        chatAdapter.clearAll()
                        binding.emptyState.visibility = View.VISIBLE
                        true
                    }
                    else -> false
                }
            }
            popup.show()
        }

        binding.btnStopPipeline.setOnClickListener {
            pipelineJob?.cancel()
            binding.pipelineBanner.visibility = View.GONE
            appendAiMessage("LimeAI", "Task stopped by user.")
        }
    }

    private fun setupEngineOverlayControls() {
        binding.btnCloseEngines.setOnClickListener { showChatLayer() }
        binding.btnEngineReload.setOnClickListener {
            webViews[activeEngineViewIndex]?.reload()
        }
        val tabs = listOf(binding.engineTab0, binding.engineTab1, binding.engineTab2, binding.engineTab3)
        tabs.forEachIndexed { idx, tv ->
            tv.setOnClickListener { selectEngineTab(idx) }
        }
    }

    private fun setupBottomPromptBar() {
        binding.btnAttach.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            chatFilePickerLauncher.launch(
                Intent.createChooser(intent, "Attach photo, video, ZIP, or file")
            )
        }

        binding.btnSend.setOnClickListener {
            val prompt = binding.etPrompt.text?.toString()?.trim().orEmpty()
            val filesSnapshot = stagedAttachments.toList()
            if (prompt.isEmpty() && filesSnapshot.isEmpty()) return@setOnClickListener

            binding.etPrompt.text?.clear()
            stagedAttachments.clear()
            renderAttachmentChips()

            val displayMsg = if (filesSnapshot.isNotEmpty()) {
                val names = filesSnapshot.joinToString(", ") { it.name }
                if (prompt.isNotEmpty()) "$prompt

[Attached: $names]" else "[Attached: $names]"
            } else {
                prompt
            }

            appendUserMessage(displayMsg)

            if (isAutoPipelineMode) {
                runAutoTeamPipeline(prompt, filesSnapshot)
            } else {
                runDirectGemini(prompt, filesSnapshot)
            }
        }
    }

    /**
     * Autonomous Multi-AI Collaboration Pipeline:
     * 1. ChatGPT plans the solution
     * 2. Gemini (selecting configured model e.g. Neon) writes the full code/output
     * 3. Claude reviews & audits the code
     * 4. If Claude finds issues, Gemini automatically rewrites the improved code
     * 5. LimeAI packages all code files into a ZIP and posts the clean result in chat
     */
    private fun runAutoTeamPipeline(userPrompt: String, files: List<StagedAttachment>) {
        pipelineJob?.cancel()
        pipelineJob = mainScope.launch {
            binding.pipelineBanner.visibility = View.VISIBLE
            try {
                // Step 1: ChatGPT Planning
                updatePipelineStatus("Step 1/4: ChatGPT is planning...")
                if (files.isNotEmpty()) {
                    injectFilesIntoWebView(EngineConfigStore.IDX_CHATGPT, files)
                    delay(500)
                }
                val planPrompt = """
                    Create a clear, concise technical implementation plan and exact file list for this user request.
                    Do not write unnecessary intro text.
                    User Request:
                    $userPrompt
                """.trimIndent()

                val plan = sendAndWaitForReply(EngineConfigStore.IDX_CHATGPT, planPrompt)
                if (plan == null) {
                    appendAiMessage(
                        "LimeAI",
                        "ChatGPT did not respond. Please tap the top-right 3-dot menu -> AI Engines and make sure ChatGPT is logged in."
                    )
                    return@launch
                }

                // Step 2: Gemini Coding (attempting to select user's preferred model keyword e.g. Neon)
                val geminiModelKw = EngineConfigStore.loadGeminiModelKeyword(this@MainActivity)
                updatePipelineStatus("Step 2/4: Gemini ($geminiModelKw) is writing code...")
                webViews[EngineConfigStore.IDX_GEMINI]?.evaluateJavascript(
                    JsOrchestratorEngine.buildSelectGeminiModelJs(geminiModelKw),
                    null
                )
                delay(650)

                if (files.isNotEmpty()) {
                    injectFilesIntoWebView(EngineConfigStore.IDX_GEMINI, files)
                    delay(500)
                }

                val codePrompt = """
                    You are the lead developer. Follow this plan and write complete, clean, production-ready code for the user request.
                    For every code file, start the code block with a first line comment: // FILE: path/filename.ext
                    
                    User Request:
                    $userPrompt
                    
                    Implementation Plan:
                    $plan
                """.trimIndent()

                val geminiDraft = sendAndWaitForReply(EngineConfigStore.IDX_GEMINI, codePrompt)
                if (geminiDraft == null) {
                    appendAiMessage(
                        "LimeAI",
                        "Gemini did not respond. Open 3-dot menu -> AI Engines and confirm Gemini is logged in."
                    )
                    return@launch
                }

                // Step 3: Claude Quality Audit
                updatePipelineStatus("Step 3/4: Claude is auditing and verifying...")
                val reviewPrompt = """
                    You are a strict senior code reviewer. Check if the code below completely satisfies the user request with zero bugs or design flaws.
                    If it is ready and high quality, start your reply with: APPROVED
                    If anything can be fixed or improved, start your reply with: NEEDS_FIX
                    and list the exact fixes needed.
                    
                    User Request:
                    $userPrompt
                    
                    Code to Review:
                    $geminiDraft
                """.trimIndent()

                val claudeReview = sendAndWaitForReply(EngineConfigStore.IDX_CLAUDE, reviewPrompt)

                var finalOutput = geminiDraft
                var teamSummary = "Completed by ChatGPT (Plan) -> Gemini (Code) -> Claude (Audit)"

                // Step 4: Auto-Fix via Gemini if Claude requested improvements
                if (claudeReview != null && claudeReview.uppercase().contains("NEEDS_FIX")) {
                    updatePipelineStatus("Step 4/4: Claude requested fixes -> Gemini is upgrading code...")
                    val fixPrompt = """
                        A senior reviewer audited your code and requested these improvements.
                        Rewrite the complete, improved, bug-free solution with // FILE: path/filename.ext headers in every code block.
                        
                        Reviewer Feedback:
                        $claudeReview
                    """.trimIndent()

                    val fixedCode = sendAndWaitForReply(EngineConfigStore.IDX_GEMINI, fixPrompt)
                    if (!fixedCode.isNullOrBlank()) {
                        finalOutput = fixedCode
                        teamSummary = "Completed & Auto-Fixed by ChatGPT -> Gemini -> Claude -> Gemini"
                    }
                }

                // Package any code files into a real ZIP archive automatically
                updatePipelineStatus("Packaging final deliverable...")
                val packaged = withContext(Dispatchers.IO) {
                    ZipPackager.packageResponseToZip(this@MainActivity, finalOutput)
                }

                appendAiMessage(
                    sender = "LimeAI ($teamSummary)",
                    text = finalOutput,
                    zipFile = packaged?.file,
                    zipCount = packaged?.fileCount ?: 0
                )
            } finally {
                binding.pipelineBanner.visibility = View.GONE
            }
        }
    }

    private fun runDirectGemini(userPrompt: String, files: List<StagedAttachment>) {
        pipelineJob?.cancel()
        pipelineJob = mainScope.launch {
            binding.pipelineBanner.visibility = View.VISIBLE
            try {
                updatePipelineStatus("Gemini is generating response...")
                if (files.isNotEmpty()) {
                    injectFilesIntoWebView(EngineConfigStore.IDX_GEMINI, files)
                    delay(500)
                }
                val reply = sendAndWaitForReply(EngineConfigStore.IDX_GEMINI, userPrompt)
                if (reply == null) {
                    appendAiMessage("LimeAI", "Gemini did not respond. Please sign in via 3-dot menu -> AI Engines.")
                    return@launch
                }
                val packaged = withContext(Dispatchers.IO) {
                    ZipPackager.packageResponseToZip(this@MainActivity, reply)
                }
                appendAiMessage("LimeAI (Direct Gemini)", reply, packaged?.file, packaged?.fileCount ?: 0)
            } finally {
                binding.pipelineBanner.visibility = View.GONE
            }
        }
    }

    private suspend fun sendAndWaitForReply(engineIdx: Int, prompt: String): String? {
        val wv = webViews[engineIdx] ?: return null
        val beforeSnap = readResponseSnapshot(wv, engineIdx)

        val sendRes = evalJsSuspend(wv, JsOrchestratorEngine.buildSendPromptJs(prompt))
        if (sendRes.contains("NO_INPUT")) {
            return null
        }

        // Poll until a new response appears and finishes streaming (stabilizes for 2.4s)
        var lastText = ""
        var stableTicks = 0
        val maxWaitTicks = 120 // up to 96 seconds

        for (tick in 0 until maxWaitTicks) {
            delay(800)
            val snap = readResponseSnapshot(wv, engineIdx)
            val hasNewContent = snap.text.isNotBlank() &&
                (snap.count > beforeSnap.count || snap.text != beforeSnap.text)

            if (hasNewContent) {
                if (!snap.streaming && snap.text == lastText) {
                    stableTicks++
                    if (stableTicks >= 3) {
                        return snap.text
                    }
                } else {
                    lastText = snap.text
                    stableTicks = 0
                }
            }
        }
        return lastText.ifBlank { null }
    }

    private data class ResponseSnapshot(val count: Int, val text: String, val streaming: Boolean)

    private suspend fun readResponseSnapshot(wv: WebView, engineIdx: Int): ResponseSnapshot {
        val raw = evalJsSuspend(wv, JsOrchestratorEngine.buildReadLatestResponseJs(engineIdx))
        return try {
            val unquoted = JSONObject("{"v":$raw}").getString("v")
            val obj = JSONObject(unquoted)
            ResponseSnapshot(
                count = obj.optInt("count", 0),
                text = obj.optString("text", ""),
                streaming = obj.optBoolean("streaming", false)
            )
        } catch (_: Exception) {
            ResponseSnapshot(0, "", false)
        }
    }

    private suspend fun evalJsSuspend(wv: WebView, script: String): String =
        suspendCancellableCoroutine { cont ->
            wv.evaluateJavascript(script) { value ->
                if (cont.isActive) cont.resume(value ?: "")
            }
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

    private fun showChatLayer() {
        isEngineLayerOpen = false
        binding.chatLayer.visibility = View.VISIBLE
        binding.chatLayer.bringToFront()
    }

    private fun showEngineLayer(index: Int) {
        isEngineLayerOpen = true
        selectEngineTab(index)
        binding.engineLayer.visibility = View.VISIBLE
        binding.engineLayer.bringToFront()
    }

    private fun selectEngineTab(index: Int) {
        activeEngineViewIndex = index
        webViews[index]?.bringToFront()
        val tabs = listOf(binding.engineTab0, binding.engineTab1, binding.engineTab2, binding.engineTab3)
        tabs.forEachIndexed { i, tv ->
            val selected = i == index
            tv.setBackgroundResource(if (selected) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive)
            tv.setTextColor(
                ContextCompat.getColor(this, if (selected) R.color.white else R.color.lemon_text_primary)
            )
        }
    }

    private fun updateEnginesLiveBadge() {
        val ready = isEngineReady.count { it }
        binding.tvEnginesCount.text = "$ready/4 Live"
        binding.dotEngines.setBackgroundResource(
            if (ready >= 3) R.drawable.bg_dot_live else R.drawable.bg_dot_working
        )
    }

    private fun updatePipelineStatus(text: String) {
        binding.tvPipelineStatus.text = text
    }

    private fun appendUserMessage(text: String) {
        binding.emptyState.visibility = View.GONE
        chatAdapter.addMessage(ChatMessage(isUser = true, senderLabel = "You", text = text))
        binding.rvChat.scrollToPosition(chatMessages.size - 1)
    }

    private fun appendAiMessage(
        sender: String,
        text: String,
        zipFile: File? = null,
        zipCount: Int = 0
    ) {
        binding.emptyState.visibility = View.GONE
        chatAdapter.addMessage(
            ChatMessage(
                isUser = false,
                senderLabel = sender,
                text = text,
                zipFile = zipFile,
                zipFileCount = zipCount
            )
        )
        binding.rvChat.scrollToPosition(chatMessages.size - 1)
    }

    private fun shareOrOpenZip(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Open or Share ${file.name}"))
        } catch (e: Exception) {
            Toast.makeText(this, "Saved to Downloads/LimeAI/${file.name}", Toast.LENGTH_LONG).show()
        }
    }

    private fun renderAttachmentChips() {
        binding.attachmentChipContainer.removeAllViews()
        if (stagedAttachments.isEmpty()) {
            binding.attachmentScroll.visibility = View.GONE
            return
        }
        binding.attachmentScroll.visibility = View.VISIBLE
        stagedAttachments.forEachIndexed { idx, file ->
            val chip = TextView(this).apply {
                text = "${file.name}  x"
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.lemon_text_primary))
                setBackgroundResource(R.drawable.bg_chip_attachment)
                setPadding(24, 10, 24, 10)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = 10
                layoutParams = lp
                setOnClickListener {
                    if (idx in stagedAttachments.indices) {
                        stagedAttachments.removeAt(idx)
                        renderAttachmentChips()
                    }
                }
            }
            binding.attachmentChipContainer.addView(chip)
        }
    }

    private fun showSettingsDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)
        val etModel = view.findViewById<EditText>(R.id.etGeminiModel)
        val urlFields = listOf<EditText>(
            view.findViewById(R.id.etUrl0),
            view.findViewById(R.id.etUrl1),
            view.findViewById(R.id.etUrl2),
            view.findViewById(R.id.etUrl3)
        )
        etModel.setText(EngineConfigStore.loadGeminiModelKeyword(this))
        for (i in 0 until 4) urlFields[i].setText(engines[i].url)

        AlertDialog.Builder(this)
            .setTitle(R.string.settings_title)
            .setView(view)
            .setPositiveButton(R.string.save) { _, _ ->
                EngineConfigStore.saveGeminiModelKeyword(this, etModel.text.toString())
                for (i in 0 until 4) {
                    val newUrl = urlFields[i].text.toString().trim()
                    if (newUrl.isNotEmpty() && newUrl != engines[i].url) {
                        engines[i].url = newUrl
                        isEngineReady[i] = false
                        webViews[i]?.loadUrl(newUrl)
                    }
                }
                EngineConfigStore.saveEngines(this, engines)
                updateEnginesLiveBadge()
            }
            .setNeutralButton(R.string.reset_defaults) { _, _ ->
                engines = EngineConfigStore.resetAll(this)
                for (i in 0 until 4) {
                    isEngineReady[i] = false
                    webViews[i]?.loadUrl(engines[i].url)
                }
                updateEnginesLiveBadge()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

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

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isEngineLayerOpen) {
                    val wv = webViews[activeEngineViewIndex]
                    if (wv != null && wv.canGoBack()) {
                        wv.goBack()
                    } else {
                        showChatLayer()
                    }
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        mainScope.cancel()
        webViews.forEach { it?.destroy() }
        super.onDestroy()
    }
}
