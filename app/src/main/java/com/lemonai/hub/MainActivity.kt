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
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.lemonai.hub.databinding.ActivityMainBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var providers: MutableList<AiProvider>

    private val webViews = arrayOfNulls<WebView>(4)
    private val isPageReady = BooleanArray(4) { false }
    private var activeTabIndex = 0

    // Native WebView file chooser callback (supports video, photo, ZIP, PDF, anything)
    private var pendingWebFileCallback: ValueCallback<Array<Uri>>? = null

    // Staged files from the unified bottom bar to broadcast to all 4 AIs
    private data class StagedAttachment(
        val uri: Uri,
        val name: String,
        val mimeType: String,
        val sizeBytes: Long
    )
    private val stagedAttachments = mutableListOf<StagedAttachment>()

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var dispatchJob: Job? = null

    // Clean Chrome Mobile User-Agent (removes "; wv" so official AI sites run smoothly)
    private val cleanMobileUserAgent =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36"

    private val webViewFilePickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = pendingWebFileCallback
            pendingWebFileCallback = null
            if (callback == null) return@registerForActivityResult

            if (result.resultCode != RESULT_OK || result.data == null) {
                callback.onReceiveValue(null)
                return@registerForActivityResult
            }

            val uris = extractUrisFromIntent(result.data)
            callback.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        }

    private val unifiedFilePickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK || result.data == null) return@registerForActivityResult
            val uris = extractUrisFromIntent(result.data)
            if (uris.isEmpty()) return@registerForActivityResult

            uris.forEach { uri ->
                val meta = resolveFileMeta(uri)
                stagedAttachments.add(meta)
            }
            renderAttachmentChips()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        providers = AiProviderStore.load(this)
        setupCookies()
        setupAllFourWebViewsSimultaneously()
        setupTabsAndHeaderControls()
        setupUnifiedPromptBar()
        setupBackNavigation()

        selectTab(0)
    }

    private fun setupCookies() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
    }

    /**
     * Instantiates and loads all 4 official AI websites simultaneously in RAM.
     * Inactive tabs remain View.INVISIBLE (not GONE) so JS timers and streaming
     * responses keep running in the background without pausing.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun setupAllFourWebViewsSimultaneously() {
        binding.webViewContainer.removeAllViews()
        val cookieManager = CookieManager.getInstance()

        for (i in 0 until 4) {
            val wv = WebView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                visibility = if (i == activeTabIndex) View.VISIBLE else View.INVISIBLE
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

                cookieManager.setAcceptThirdPartyCookies(this, true)

                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        return false
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        isPageReady[i] = true
                        updateTabStatusDot(i, ready = true)
                        cookieManager.flush()
                    }
                }

                webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                        if (i == activeTabIndex) {
                            if (newProgress < 100) {
                                binding.progressBar.visibility = View.VISIBLE
                                binding.progressBar.progress = newProgress
                            } else {
                                binding.progressBar.visibility = View.GONE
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
                                Intent.createChooser(intent, "Select image, video, ZIP, or file")
                            )
                        } catch (e: Exception) {
                            pendingWebFileCallback = null
                            Toast.makeText(
                                this@MainActivity,
                                "Cannot open file picker",
                                Toast.LENGTH_SHORT
                            ).show()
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
                            val cookies = CookieManager.getInstance().getCookie(url)
                            if (!cookies.isNullOrEmpty()) {
                                addRequestHeader("Cookie", cookies)
                            }
                            setTitle(fileName)
                            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                        }
                        val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
                        dm.enqueue(req)
                        Toast.makeText(this@MainActivity, "Downloading: $fileName", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity, "Download started in browser", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            webViews[i] = wv
            binding.webViewContainer.addView(wv)
            wv.loadUrl(providers[i].url)
            wv.onResume()
        }

        updateTabLabels()
    }

    private fun setupTabsAndHeaderControls() {
        val tabs = listOf(binding.tab0, binding.tab1, binding.tab2, binding.tab3)
        tabs.forEachIndexed { index, tabView ->
            tabView.setOnClickListener { selectTab(index) }
        }

        binding.btnBack.setOnClickListener {
            val activeWv = webViews[activeTabIndex]
            if (activeWv != null && activeWv.canGoBack()) {
                activeWv.goBack()
            }
        }

        binding.btnReload.setOnClickListener {
            val activeWv = webViews[activeTabIndex]
            if (activeWv != null) {
                isPageReady[activeTabIndex] = false
                updateTabStatusDot(activeTabIndex, ready = false)
                activeWv.reload()
            }
        }

        binding.btnSettings.setOnClickListener {
            showEditUrlsDialog()
        }
    }

    private fun setupUnifiedPromptBar() {
        binding.switchSendAll.setOnCheckedChangeListener { _, isChecked ->
            updateTargetStatusLabel(isChecked)
        }

        binding.btnAttach.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            unifiedFilePickerLauncher.launch(
                Intent.createChooser(intent, "Attach video, photo, ZIP, or any file")
            )
        }

        binding.btnSend.setOnClickListener {
            val prompt = binding.etUnifiedPrompt.text?.toString()?.trim().orEmpty()
            val filesSnapshot = stagedAttachments.toList()
            if (prompt.isEmpty() && filesSnapshot.isEmpty()) {
                Toast.makeText(this, "Write a prompt or attach a file", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val targetIndices = if (binding.switchSendAll.isChecked) {
                listOf(0, 1, 2, 3)
            } else {
                listOf(activeTabIndex)
            }

            binding.etUnifiedPrompt.text?.clear()
            stagedAttachments.clear()
            renderAttachmentChips()

            dispatchToTargets(targetIndices, prompt, filesSnapshot)
        }
    }

    private fun dispatchToTargets(
        targetIndices: List<Int>,
        prompt: String,
        files: List<StagedAttachment>
    ) {
        dispatchJob?.cancel()
        dispatchJob = mainScope.launch {
            if (files.isNotEmpty()) {
                Toast.makeText(
                    this@MainActivity,
                    "Attaching ${files.size} file(s) to ${targetIndices.size} AI(s)...",
                    Toast.LENGTH_SHORT
                ).show()

                val encodedFiles = withContext(Dispatchers.IO) {
                    files.mapNotNull { file ->
                        try {
                            val bytes = contentResolver.openInputStream(file.uri)?.use { it.readBytes() }
                            if (bytes != null) {
                                Triple(UUID.randomUUID().toString(), file, Base64.encodeToString(bytes, Base64.NO_WRAP))
                            } else {
                                null
                            }
                        } catch (e: OutOfMemoryError) {
                            null
                        } catch (e: Exception) {
                            null
                        }
                    }
                }

                if (encodedFiles.isEmpty()) {
                    Toast.makeText(
                        this@MainActivity,
                        "File is too large for broadcast. Use the site attach button directly.",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    val chunkSize = 256 * 1024
                    for (idx in targetIndices) {
                        val wv = webViews[idx] ?: continue
                        val fileIds = mutableListOf<String>()
                        for ((fileId, meta, b64) in encodedFiles) {
                            fileIds.add(fileId)
                            wv.evaluateJavascript(
                                JsInjectionEngine.buildInitFileTransferJs(fileId, meta.name, meta.mimeType),
                                null
                            )
                            var offset = 0
                            while (offset < b64.length) {
                                val end = minOf(offset + chunkSize, b64.length)
                                val chunk = b64.substring(offset, end)
                                wv.evaluateJavascript(
                                    JsInjectionEngine.buildAppendChunkJs(fileId, chunk),
                                    null
                                )
                                offset = end
                            }
                        }
                        wv.evaluateJavascript(JsInjectionEngine.buildCommitFilesJs(fileIds), null)
                    }
                    // Give web apps a moment to process uploaded file previews
                    delay(650)
                }
            }

            if (prompt.isNotEmpty()) {
                val js = JsInjectionEngine.buildSendPromptJs(prompt)
                for (idx in targetIndices) {
                    webViews[idx]?.evaluateJavascript(js, null)
                }
            }
        }
    }

    private fun selectTab(index: Int) {
        activeTabIndex = index
        val tabs = listOf(binding.tab0, binding.tab1, binding.tab2, binding.tab3)
        val titles = listOf(binding.tabTitle0, binding.tabTitle1, binding.tabTitle2, binding.tabTitle3)

        for (i in 0 until 4) {
            val isSelected = i == index
            // Keep inactive WebViews INVISIBLE (not GONE) so all 4 remain live in RAM
            webViews[i]?.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
            if (isSelected) {
                webViews[i]?.bringToFront()
            }
            tabs[i].setBackgroundResource(
                if (isSelected) R.drawable.bg_tab_active else R.drawable.bg_tab_inactive
            )
            titles[i].setTextColor(
                ContextCompat.getColor(
                    this,
                    if (isSelected) R.color.lemon_text_primary else R.color.lemon_text_secondary
                )
            )
        }
        updateTargetStatusLabel(binding.switchSendAll.isChecked)
    }

    private fun updateTabLabels() {
        binding.tabTitle0.text = providers[0].name
        binding.tabTitle1.text = providers[1].name
        binding.tabTitle2.text = providers[2].name
        binding.tabTitle3.text = providers[3].name
    }

    private fun updateTabStatusDot(index: Int, ready: Boolean) {
        val dot = when (index) {
            0 -> binding.dot0
            1 -> binding.dot1
            2 -> binding.dot2
            else -> binding.dot3
        }
        dot.setBackgroundResource(if (ready) R.drawable.bg_dot_live else R.drawable.bg_dot_loading)
        val readyCount = isPageReady.count { it }
        binding.tvLiveBadge.text = "$readyCount/4 Live"
    }

    private fun updateTargetStatusLabel(sendAll: Boolean) {
        binding.tvTargetStatus.text = if (sendAll) {
            "Broadcast to all 4 AIs"
        } else {
            "Send only to ${providers[activeTabIndex].name}"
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
                setPadding(24, 12, 24, 12)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = 12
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

    private fun showEditUrlsDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_edit_urls, null)
        val nameFields = listOf<EditText>(
            view.findViewById(R.id.etName0),
            view.findViewById(R.id.etName1),
            view.findViewById(R.id.etName2),
            view.findViewById(R.id.etName3)
        )
        val urlFields = listOf<EditText>(
            view.findViewById(R.id.etUrl0),
            view.findViewById(R.id.etUrl1),
            view.findViewById(R.id.etUrl2),
            view.findViewById(R.id.etUrl3)
        )

        for (i in 0 until 4) {
            nameFields[i].setText(providers[i].name)
            urlFields[i].setText(providers[i].url)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.edit_urls_title)
            .setView(view)
            .setPositiveButton(R.string.save) { _, _ ->
                for (i in 0 until 4) {
                    val newName = nameFields[i].text.toString().trim()
                    val newUrl = urlFields[i].text.toString().trim()
                    val urlChanged = newUrl.isNotEmpty() && newUrl != providers[i].url
                    if (newName.isNotEmpty()) providers[i].name = newName
                    if (newUrl.isNotEmpty()) providers[i].url = newUrl
                    if (urlChanged) {
                        isPageReady[i] = false
                        updateTabStatusDot(i, ready = false)
                        webViews[i]?.loadUrl(providers[i].url)
                    }
                }
                AiProviderStore.save(this, providers)
                updateTabLabels()
                updateTargetStatusLabel(binding.switchSendAll.isChecked)
            }
            .setNeutralButton(R.string.reset_defaults) { _, _ ->
                providers = AiProviderStore.reset(this)
                updateTabLabels()
                for (i in 0 until 4) {
                    isPageReady[i] = false
                    updateTabStatusDot(i, ready = false)
                    webViews[i]?.loadUrl(providers[i].url)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun extractUrisFromIntent(data: Intent?): List<Uri> {
        if (data == null) return emptyList()
        val list = mutableListOf<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { list.add(it) }
            }
        } else {
            data.data?.let { list.add(it) }
        }
        return list
    }

    private fun resolveFileMeta(uri: Uri): StagedAttachment {
        var name = "attachment"
        var size = 0L
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst()) {
                if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
            }
        }
        val mime = contentResolver.getType(uri) ?: "application/octet-stream"
        return StagedAttachment(uri, name, mime, size)
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val activeWv = webViews[activeTabIndex]
                if (activeWv != null && activeWv.canGoBack()) {
                    activeWv.goBack()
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
