package com.lemonai.hub

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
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
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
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
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.doAfterTextChanged
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.lemonai.hub.databinding.ActivityMainBinding
import com.lemonai.hub.databinding.DialogGithubBinding
import com.lemonai.hub.databinding.DialogInputBinding
import com.lemonai.hub.databinding.DialogPictureBinding
import com.lemonai.hub.databinding.DialogRepoBinding
import com.lemonai.hub.databinding.DialogUrlsBinding
import com.lemonai.hub.databinding.ItemHomeBinding
import com.lemonai.hub.databinding.PopupAddBinding
import com.lemonai.hub.databinding.SheetConnectorsBinding
import com.lemonai.hub.databinding.SheetModeBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

class MainActivity : AppCompatActivity() {

    private enum class EngineState { LOADING, SIGNED_IN, SIGN_IN, CAPTCHA, NOT_READY }

    private data class StagedAttachment(val uri: Uri, val name: String, val mimeType: String)

    private lateinit var binding: ActivityMainBinding
    private lateinit var projectScreens: ProjectScreens
    private var searchOnOpen = false
    private var saveFailed = false
    private var backupWithMedia = false
    private var pinnedClosed = false
    private var chatsShown = CHATS_SHOWN
    private lateinit var settings: Settings
    private lateinit var engines: MutableList<AiEngineConfig>
    private lateinit var chatAdapter: ChatAdapter
    private lateinit var currentSession: ChatSession

    private var sessions = mutableListOf<ChatSession>()
    private val chatMessages = mutableListOf<ChatMessage>()
    private val stagedAttachments = mutableListOf<StagedAttachment>()

    /** The pages that belong to the open chat, one of each AI. A missing one is opened when it is needed. */
    private val front = arrayOfNulls<Page>(ENGINE_COUNT)
    private val pages = mutableListOf<Page>()

    /** The chats that are working right now. They go on while the user is somewhere else. */
    private val runs = mutableListOf<Run>()
    /** Set in the coroutine of a chat that works, so that everything it calls knows whose work it is. */
    private val runHere = ThreadLocal<Run?>()
    /** Chats that got an answer which was not looked at yet. */
    private val unseen = mutableSetOf<String>()
    private val engineStates = Array(ENGINE_COUNT) { EngineState.LOADING }
    private val engineChecks = arrayOfNulls<Job>(ENGINE_COUNT)
    private var activeEngine = 0
    private var engineLayerOpen = false
    /** The layer shows one app that an AI made, and not the accounts. */
    private var appOpen = false

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var accountListJob: Job? = null
    private val accountListAt = LongArray(ENGINE_COUNT)
    private var accountListOld = false
    private var accountListNote = ""

    /** Chats that are being deleted from an account right now. */
    private val deleting = mutableSetOf<String>()

    /** What the Gemini page did not offer last time, so that the note is shown once. */
    private var geminiMissed: List<String> = emptyList()
    /** Uploads that were allowed once: the repository by the number of the chat. The next upload uses it up. */
    private val allowedOnce = mutableMapOf<String, String>()

    /** The answer that is being written right now. */
    private class LiveAnswer(val engine: Int, val next: String, val canSkip: Boolean) {
        var text = ""
        /** Everything the AI said about its work, and [now] only what it says at this moment. */
        var steps = emptyList<String>()
        var now = ""
        var heading = ""
        var note = ""
    }

    /** One page of an AI. Every chat that works has pages of its own, so the chats do not disturb each other. */
    private class Page(val engine: Int) {
        var web: AwakeWebView? = null
        /** It was told to open another address and has not finished yet. */
        var loading = true
        /** A message was sent from it since it was opened. */
        var used = false
        /** It shows something else than a chat, such as the connectors. */
        var detour = false
        /** The address of the chat while the user looks at the browser of the AI on this page. */
        var viewFrom: String? = null
        var hasFiles = false
        /** The app is getting a picture there, and [grabbed] is what the page wanted to download. */
        var grabbing = false
        var grabbed = ""
        /** The chat that the page of Muse shows now, or empty when it shows the main one. */
        var museShows = ""
        /** Where the page was before the last new chat was opened there. */
        var museBefore = ""
        /** The chat that works on it. */
        var run: Run? = null
    }

    private class Question(val target: GitHubPublisher.Target, val what: String?, val answer: (Permission) -> Unit)

    /**
     * The work of one chat, from the message to the answer. In a comparison every AI has a run of its
     * own in the same chat: [engine] answers the question [group].
     */
    private class Run(val session: ChatSession, val quiet: Boolean, val engine: Int = -1, val group: Long = 0) {
        var job: Job? = null
        val pages = arrayOfNulls<Page>(ENGINE_COUNT)
        /** The AI whose turn it is. */
        var turn = -1
        var steps = listOf<ProgressStep>()
        var canSkip = false
        var live: LiveAnswer? = null
        var skip = false
        /** A question that waits for a tap of the user. */
        var question: Question? = null
        /** What went wrong with the last message, and whether the user took the answer before it was done. */
        var problem = ""
        var skipped = false
        /** Problems that another AI makes good are not reported. */
        var mutes = 0
        /** Shows work that is done in pieces, as far as it is, so that nothing of it can get lost. */
        var keep: ((String) -> Unit)? = null
        /** The AIs that can write nothing more today, and those that could not help another one. */
        val limited = mutableSetOf<Int>()
        val noHelp = mutableSetOf<Int>()

        companion object {
            const val LIMITS = 1
            const val ALL = 2
        }
    }

    /** The work that calls this, or null when it is called by a tap or for the open chat. */
    private val work: Run? get() = runHere.get()
    private val thisChat: ChatSession get() = work?.session ?: currentSession
    private val onScreen: Boolean get() = work?.let(::inView) ?: true
    private var live: LiveAnswer?
        get() = (work ?: runInView())?.live
        set(value) { (work ?: runInView())?.live = value }

    private fun runOf(session: ChatSession) = runs.firstOrNull { it.session === session }
    private fun runsOf(session: ChatSession) = runs.filter { it.session === session }
    /** The user sees what this run does. In a comparison that is only the AI whose tab is open. */
    private fun inView(run: Run) = run.session === currentSession && (run.group == 0L || pickedTab(run.group) == run.engine)
    private fun runInView() = runs.firstOrNull(::inView)
    private fun workingChats() = runs.filter { !it.quiet }.map { it.session.id }.toSet().size

    /** Whose answer to a question is shown in a comparison, and the ones that were not looked at yet. */
    private val picked = mutableMapOf<Long, Int>()
    private val newInTab = mutableSetOf<Pair<Long, Int>>()

    /** The list stays at the end of a growing answer until the user scrolls away from it. */
    private var follow = true

    private lateinit var voice: VoiceInput
    private var textBeforeVoice = ""
    /** The recorded pieces of speech that ChatGPT still has to write down, one after the other. */
    private var voiceParts: Channel<File>? = null
    private var voiceJob: Job? = null
    private var voiceSends = false
    private var voiceWanted = false
    private var photoName = ""

    private var shownInNightMode = false
    private var restylePending = false
    private var restyling = false
    private var leftAtWork = false

    private var pendingWebFileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingAudioRequest: PermissionRequest? = null

    /** The open chat is working. */
    private val isRunning: Boolean get() = runOf(currentSession) != null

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

    private val projectFilePicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val project = projectScreens.open
            if (result.resultCode == RESULT_OK && project != null) addToProject(project, extractUris(result.data))
        }

    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val file = File(File(cacheDir, "camera"), photoName)
        if (!taken || photoName.isEmpty() || file.length() == 0L) return@registerForActivityResult
        stagedAttachments.add(StagedAttachment(Uri.fromFile(file), file.name, "image/jpeg"))
        renderAttachmentChips()
    }

    private val photoPicker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        uris.forEach { stagedAttachments.add(resolveFileMeta(it)) }
        renderAttachmentChips()
    }

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val request = pendingAudioRequest
            pendingAudioRequest = null
            if (granted) request?.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) else request?.deny()
            if (voiceWanted) {
                voiceWanted = false
                if (granted) listen() else askForMicrophone()
            }
        }

    private val backupSaver = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> uri?.let(::saveBackup) }
    private val backupPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(::askToRestore) }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        shownInNightMode = isNight(resources.configuration)

        voice = VoiceInput(this, voiceListener)
        photoName = savedInstanceState?.getString("photo").orEmpty()
        backupWithMedia = savedInstanceState?.getBoolean("backupWithMedia") == true
        engines = EngineConfigStore.loadEngines(this)
        initChatSessions(savedInstanceState)
        projectScreens = ProjectScreens(this, binding.projectsLayer, projectHost)
        setupInsets()
        setupChatList()
        setupTopBar()
        setupPromptBar()
        setupDrawer()
        setupEngineLayer()
        setupSettingsLayer()
        setupBackNavigation()
        network.registerDefaultNetworkCallback(networkWatch)
        showOffline()
        for (i in 0 until ENGINE_COUNT) front[i] = newPage(i)
        selectEngineTab(maxOf(settings.mode, 0))
        renderMode()
        renderSession()

        if (savedInstanceState == null) {
            showChatLayer()
            openFrom(intent)
            AppUpdater.checkForUpdate(this, mainScope, showNoUpdateToast = false)
        } else {
            binding.etPrompt.setText(savedInstanceState.getString("prompt").orEmpty())
            when {
                savedInstanceState.getBoolean("settings") -> showSettingsLayer()
                savedInstanceState.getBoolean("gallery") -> showGallery()
                savedInstanceState.getBoolean("projects") -> showProjects(projectScreens.find(savedInstanceState.getString("project").orEmpty()))
                else -> showChatLayer()
            }
            catchUp()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("settings", binding.settingsLayer.isVisible)
        outState.putBoolean("projects", binding.projectsLayer.root.isVisible)
        outState.putBoolean("gallery", binding.galleryLayer.root.isVisible)
        outState.putString("photo", photoName)
        outState.putBoolean("backupWithMedia", backupWithMedia)
        outState.putString("chat", currentSession.id)
        outState.putString("chatProject", currentSession.projectId)
        outState.putString("project", projectScreens.open?.id)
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
        if (runs.isNotEmpty()) restylePending = true else restyle()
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
        // Asked only when it is of use: after the user left the app while an AI was working.
        if (leftAtWork && !settings.askedToNotify && android.os.Build.VERSION.SDK_INT >= 33 && !TaskService.canNotify(this)) {
            settings.askedToNotify = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        leftAtWork = false
        // Back from the page where installing updates is allowed.
        AppUpdater.resume(this, mainScope)
        binding.root.post { if (!isDestroyed && runInView()?.live != null) showLive() }
    }

    /** A notification was tapped. It belongs to one chat. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    private fun openFrom(intent: Intent) {
        takeShared(intent)
        askFromHome(intent)
        val id = intent.getStringExtra(TaskService.CHAT) ?: return
        // Used once, or the chat would open again whenever the look of the app changes.
        intent.removeExtra(TaskService.CHAT)
        sessions.firstOrNull { it.id == id }?.let(::openChat)
    }

    /** The bar on the home screen of the phone was tapped. */
    private fun askFromHome(intent: Intent) {
        val what = intent.getStringExtra(AskWidget.ASK) ?: return
        intent.removeExtra(AskWidget.ASK)
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        startNewChat()
        showChatLayer()
        // The keyboard and the microphone need the screen to be in front.
        binding.root.postDelayed({
            if (isDestroyed) return@postDelayed
            if (what != AskWidget.TALK) setPrompt(binding.etPrompt.text?.toString().orEmpty())
            else if (!binding.rowSpeaking.isVisible) startVoice()
        }, 350)
    }

    /** Another app shares text, pictures or files. They wait in a new chat until the user sends them. */
    private fun takeShared(intent: Intent) {
        val text = intent.getStringExtra(ShareActivity.TEXT) ?: return
        val files = extractUris(intent)
        // Used once. The list of open apps starts the app with the same things again.
        intent.removeExtra(ShareActivity.TEXT)
        intent.clipData = null
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (text.isEmpty() && files.isEmpty()) return
        startNewChat()
        showChatLayer()
        stagedAttachments.clear()
        files.forEach { uri ->
            try {
                stagedAttachments.add(resolveFileMeta(uri))
            } catch (_: RuntimeException) {
                toast("One of the files cannot be read")
            }
        }
        renderAttachmentChips()
        setPrompt(text)
    }

    override fun onStop() {
        super.onStop()
        leftAtWork = runs.any { !it.quiet }
        chatAdapter.pauseVideo()
        // What was understood so far stays in the box.
        if (binding.rowSpeaking.isVisible) endVoice(keep = true)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        mainScope.cancel()
        chatAdapter.stopVideo()
        reader.close()
        network.unregisterNetworkCallback(networkWatch)
        preview?.close()
        webScreen?.close()
        closePoster()
        TaskService.stop(this)
        pages.forEach { it.web?.destroy() }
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
            // A strip of the chat stays in view beside the menu, also on wide screens.
            val width = minOf((resources.displayMetrics.widthPixels * 0.86f).toInt(), dp(350)) + bars.left
            if (binding.drawer.layoutParams.width != width) binding.drawer.updateLayoutParams { this.width = width }
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val page = front[activeEngine]?.web
                when {
                    binding.drawerLayout.isDrawerOpen(GravityCompat.START) -> binding.drawerLayout.closeDrawers()
                    engineLayerOpen && !appOpen && page?.canGoBack() == true -> page.goBack()
                    binding.projectsLayer.root.isVisible -> projectScreens.back()
                    engineLayerOpen || binding.settingsLayer.isVisible || binding.galleryLayer.root.isVisible -> showChatLayer()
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
        appOpen = false
        binding.settingsLayer.isVisible = false
        binding.projectsLayer.root.isVisible = false
        binding.galleryLayer.root.isVisible = false
        binding.rootContainer.setBackgroundResource(R.drawable.bg_home)
        binding.chatLayer.bringToFront()
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED)
        renderGreeting()
        if (leftEngines) for (i in 0 until ENGINE_COUNT) front[i]?.let {
            if (it.viewFrom != null && it.run != null) leaveBrowser(it)
            else if ((it.detour || it.viewFrom != null) && it.run == null) load(it, pageOf(i))
            else checkEngine(i, 0)
        }
    }

    /** Shows the page of an AI, or with [app] only the app of that name which the AI made there. */
    private fun showEngineLayer(index: Int, app: String? = null) {
        engineLayerOpen = true
        appOpen = app != null
        binding.openingCover.isVisible = false
        binding.engineTabs.isVisible = app == null
        binding.tvEngineTitle.text = if (app == null) "AI accounts" else app.ifEmpty { "App by ${engines[index].name}" }
        selectEngineTab(index)
        binding.settingsLayer.isVisible = false
        binding.projectsLayer.root.isVisible = false
        binding.galleryLayer.root.isVisible = false
        binding.rootContainer.setBackgroundResource(R.color.bg)
        binding.engineLayer.bringToFront()
        binding.drawerLayout.closeDrawers()
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
        hideKeyboard()
        catchDownloads(front[index])
    }

    private fun showSettingsLayer() {
        engineLayerOpen = false
        renderSettings()
        binding.projectsLayer.root.isVisible = false
        binding.galleryLayer.root.isVisible = false
        binding.settingsLayer.isVisible = true
        binding.rootContainer.setBackgroundResource(R.color.bg)
        binding.settingsLayer.bringToFront()
        binding.drawerLayout.closeDrawers()
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
        hideKeyboard()
    }

    /** Opens one [project], or the list of all projects. */
    private fun showProjects(project: Project? = null) {
        engineLayerOpen = false
        if (project == null) projectScreens.showList() else projectScreens.show(project)
        binding.settingsLayer.isVisible = false
        binding.galleryLayer.root.isVisible = false
        binding.projectsLayer.root.isVisible = true
        binding.rootContainer.setBackgroundResource(R.color.bg)
        binding.projectsLayer.root.bringToFront()
        binding.drawerLayout.closeDrawers()
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
        hideKeyboard()
    }

    /** The pictures, videos and files of all chats. */
    private fun showGallery() {
        engineLayerOpen = false
        gallery.show(null)
        val chats = sessions.map { it to it.messages.toList() }
        mainScope.launch { gallery.show(withContext(Dispatchers.IO) { GalleryScreen.collect(applicationContext, chats) }) }
        binding.settingsLayer.isVisible = false
        binding.projectsLayer.root.isVisible = false
        binding.galleryLayer.root.isVisible = true
        binding.rootContainer.setBackgroundResource(R.color.bg)
        binding.galleryLayer.root.bringToFront()
        binding.drawerLayout.closeDrawers()
        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
        hideKeyboard()
    }

    private val gallery by lazy { GalleryScreen(binding.galleryLayer, galleryHost) }

    private val galleryHost = object : GalleryScreen.Host {
        override fun open(entry: GalleryScreen.Entry) = when (entry.kind) {
            GalleryScreen.Kind.PICTURE -> showPicture(entry.id, entry.name)
            GalleryScreen.Kind.VIDEO -> videoHost.fullScreen(entry.id, entry.name, 0, false) { _, _ -> }
            GalleryScreen.Kind.FILE -> file(entry)?.let { if (entry.zip == null) openFile(it, entry.name) else openZip(it) } ?: Unit
        }

        override fun hold(view: View, entry: GalleryScreen.Entry) = showMenu(view, listOf(
            MenuItem("Show in chat", R.drawable.ic_right) { showInChat(entry) },
            MenuItem("Download", R.drawable.ic_download) { save(entry) }
        ))

        override fun save(entry: GalleryScreen.Entry) = when (entry.kind) {
            GalleryScreen.Kind.PICTURE -> savePicture(entry.id)
            GalleryScreen.Kind.VIDEO -> saveVideo(entry.id)
            GalleryScreen.Kind.FILE -> file(entry)?.let { saveFile(it, entry.name) } ?: Unit
        }

        override fun close() = showChatLayer()

        private fun file(entry: GalleryScreen.Entry): File? = (entry.zip?.takeIf { it.exists() } ?: Files.file(this@MainActivity, entry.id))
            .also { if (it == null) toast("This file is not in the app any more") }
    }

    private fun showInChat(entry: GalleryScreen.Entry) {
        val chat = sessions.firstOrNull { it.id == entry.chat } ?: return toast("This chat was deleted")
        openChat(chat)
        chat.messages.firstOrNull { it.id == entry.message }?.takeIf { it.group != 0L }?.let { tabsHost.pick(it.group, it.engine) }
        val row = chatMessages.indexOfFirst { it.id == entry.message }
        if (row < 0) return
        follow = false
        (binding.rvChat.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(row, dp(8))
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.root.windowToken, 0)
        binding.etPrompt.clearFocus()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    /** Returns true, and says so, when the open chat is still working. */
    private fun busy(): Boolean {
        if (isRunning) toast("This chat is still working. Wait for the answer or stop it.")
        return isRunning
    }

    // ---------------------------------------------------------------- AI pages

    /** The page of [engine] for the chat that works here, or the one of the open chat. */
    private fun page(engine: Int): Page? = work.let { if (it != null) it.pages[engine] else frontPage(engine) }
    private fun web(engine: Int): WebView? = page(engine)?.web

    private fun frontPage(engine: Int): Page = front[engine] ?: run {
        makeRoom()
        newPage(engine).also {
            front[engine] = it
            front[activeEngine]?.web?.bringToFront()
        }
    }

    /** A page takes a lot of memory, so there are only as many as the phone can hold. */
    private val maxPages by lazy {
        val memory = ActivityManager.MemoryInfo().also { (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }.totalMem
        if (memory < 3_500_000_000) 4 else if (memory < 7_000_000_000) 6 else 8
    }

    /** Closes a page that nobody needs now when there are too many. Returns false when all are at work. */
    private fun makeRoom(): Boolean {
        if (pages.size < maxPages) return true
        val idle = pages.filter { p ->
            p.run == null && !(engineLayerOpen && p === front[activeEngine]) && !(p.engine == EngineConfigStore.IDX_CHATGPT && voiceParts != null)
        }.minByOrNull { if (it.engine == settings.mode) 1 else 0 }
        // A team keeps the pages of the AIs that had their turn. Their chats are saved and open again.
        val done = idle ?: pages.firstOrNull { p -> p.run?.let { it.turn != p.engine } == true } ?: return false
        closePage(done)
        return true
    }

    private fun closePage(page: Page) {
        pages.remove(page)
        if (front[page.engine] === page) front[page.engine] = null
        page.run?.let { if (it.pages[page.engine] === page) it.pages[page.engine] = null }
        page.run = null
        val web = page.web ?: return
        page.web = null
        binding.webViewContainer.removeView(web)
        // It may still have to press the stop button of its site.
        Handler(Looper.getMainLooper()).postDelayed({ web.destroy() }, 1500)
    }

    /** Gives the chat that works here a page of its own. Waits for one when all are at work. */
    private suspend fun claim(engine: Int): Page {
        val run = work ?: return frontPage(engine)
        run.turn = engine
        run.pages.forEach { if (it != null && it.engine != engine) it.web?.stayAwake(false) }
        run.pages[engine]?.let {
            it.web?.stayAwake(true)
            return it
        }
        var waited = false
        while (true) {
            val mine = front[engine]?.takeIf { it.run == null && run.session === currentSession }
            val page = mine ?: if (makeRoom()) newPage(engine) else null
            if (page == null) {
                if (!waited) setStepNote("Waiting until another chat is done")
                waited = true
                delay(1000)
                continue
            }
            if (waited) setStepNote("")
            page.run = run
            run.pages[engine] = page
            page.web?.stayAwake(true)
            if (run.session === currentSession && front[engine] == null) {
                front[engine] = page
                front[activeEngine]?.web?.bringToFront()
            }
            return page
        }
    }

    /** The work is done. The open chat keeps its pages, and the others are closed. */
    private fun release(run: Run) {
        for (i in 0 until ENGINE_COUNT) {
            val page = run.pages[i] ?: continue
            page.run = null
            page.web?.stayAwake(false)
            if (front[i] === page) continue
            if (front[i] == null) {
                front[i] = page
                showChatOn(page)
            } else closePage(page)
        }
    }

    private fun newPage(engine: Int) = Page(engine).also {
        pages += it
        openWeb(it)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openWeb(page: Page) {
        val i = page.engine
        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        val wv = AwakeWebView(this)
        val open = { engineLayerOpen && page === front[activeEngine] }
        wv.isCovered = { !open() }
        // In a team only the page whose turn it is has work.
        wv.mayRest = { page.run.let { it == null || it.turn != page.engine } && !page.loading && !open() && !(i == EngineConfigStore.IDX_CHATGPT && voiceParts != null) }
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
        // Muse waits with its messages while it believes that nobody looks at its page.
        if (i == EngineConfigStore.IDX_EXTRA && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(wv, JsOrchestratorEngine.STAY_AWAKE_JS, setOf("https://muse.ai", "https://*.muse.ai"))
        }
        watchFiles(wv) { engineLayerOpen && page.web === wv && wv.wasTouched }
        wv.webViewClient = engineClient(page)
        wv.webChromeClient = engineChromeClient(page)
        wv.setDownloadListener { url, userAgent, disposition, mimeType, _ ->
            // The app pressed the download button itself to get a picture in full size.
            if (page.grabbing) page.grabbed = url
            else if (url.startsWith("blob:") || url.startsWith("data:")) fetchInPage(wv, url)
            else downloadFromPage(url, userAgent, disposition, mimeType)
        }
        page.web = wv
        binding.webViewContainer.addView(wv, 0)
        if (page.run?.turn == i) wv.stayAwake(true)
        page.loading = true
        page.used = false
        page.detour = false
        page.viewFrom = null
        val chat = page.run?.session ?: thisChat
        if (i == EngineConfigStore.IDX_EXTRA) page.museShows = if (museHas(chat)) chat.id else ""
        wv.loadUrl(pageOf(i, chat).substringBefore('#'))
    }

    /** The address that belongs to the chat. */
    private fun pageOf(i: Int, session: ChatSession = thisChat) = session.engineUrls.getOrNull(i)?.ifBlank { null } ?: engines[i].url

    private fun load(i: Int, url: String) = page(i)?.let { load(it, url) }

    private fun load(page: Page, url: String) {
        val wv = page.web ?: return
        // Only the chat that works on a page may move it.
        if (page.run != null && page.run !== work) return
        page.loading = true
        page.used = false
        page.detour = false
        page.viewFrom = null
        page.hasFiles = false
        if (page.engine == EngineConfigStore.IDX_EXTRA) page.museShows = ""
        if (page === front[page.engine]) setEngineState(page.engine, EngineState.LOADING)
        // The old page stays for a moment and would swallow a message that is typed too early.
        wv.evaluateJavascript("window.__limeOld = true", null)
        wv.loadUrl(url.substringBefore('#'))
    }

    /** Opens the open chat on [page], unless it is there already. */
    private fun showChatOn(page: Page) {
        if (page.run != null || shows(page, pageOf(page.engine, currentSession))) return
        load(page, pageOf(page.engine, currentSession))
        if (page.engine == EngineConfigStore.IDX_EXTRA && museHas(currentSession)) page.museShows = currentSession.id
    }

    private fun placeOf(url: String) = url.substringBefore('#').trimEnd('/')

    /** True when Muse has an address of its own for this chat. */
    private fun museHas(session: ChatSession) =
        placeOf(pageOf(EngineConfigStore.IDX_EXTRA, session)) != placeOf(engines[EngineConfigStore.IDX_EXTRA].url)

    /** The number of a chat in the address of its page, or null when the page shows no saved chat. */
    private fun chatIdIn(i: Int, url: String): String? = CHAT_IN_URL.getOrNull(i)?.find(url)?.groupValues?.get(1)

    private fun hostOf(url: String) = Uri.parse(url).host.orEmpty().removePrefix("www.")

    /** True when [page] already shows what [url] would open, so that nothing has to load. */
    private fun shows(page: Page, url: String): Boolean {
        val i = page.engine
        // A new chat of Muse is opened there with the first message. See [readyMuse].
        if (i == EngineConfigStore.IDX_EXTRA) return !page.detour && (!museHas(currentSession) || page.museShows == currentSession.id)
        val now = page.web?.url.orEmpty()
        val wanted = chatIdIn(i, url)
        return !page.detour && hostOf(now) == hostOf(url) && chatIdIn(i, now) == wanted && (wanted != null || !page.used)
    }

    private fun engineClient(page: Page) = object : WebViewClient() {
        /** Links to other apps would only show an error page here. */
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
            request?.url?.scheme.orEmpty().lowercase() !in setOf("http", "https", "about", "blob", "data")

        override fun onPageFinished(view: WebView?, url: String?) {
            if (view == null || view !== page.web) return
            page.loading = false
            if (engineLayerOpen) catchDownloads(page)
            if (page === front[page.engine]) {
                checkEngine(page.engine, 1500)
                // Fetched early, so the list is ready when the side menu opens.
                if (page.engine == settings.mode) refreshAccountChats(force = false)
            }
            CookieManager.getInstance().flush()
        }

        /** Four AI pages use a lot of memory. If Android ends one of them, open it again. */
        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            if (view == null || view !== page.web) return true
            binding.webViewContainer.removeView(view)
            page.web = null
            view.destroy()
            if (page === front[page.engine]) setEngineState(page.engine, EngineState.LOADING)
            binding.root.postDelayed({
                if (!isDestroyed && page.web == null && page in pages) {
                    openWeb(page)
                    front[activeEngine]?.web?.bringToFront()
                }
            }, 1000)
            return true
        }
    }

    private fun engineChromeClient(page: Page) = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            if (page !== front[activeEngine]) return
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
            front[activeEngine]?.web?.reload()
        }
        engineTabs().forEachIndexed { i, tab -> tab.setOnClickListener { selectEngineTab(i) } }
    }

    private fun engineTabs() = listOf(binding.engineTab0, binding.engineTab1, binding.engineTab2, binding.engineTab3)

    private fun pace(wv: WebView, slow: Boolean) = wv.evaluateJavascript(JsOrchestratorEngine.buildPaceJs(slow), null)

    private fun selectEngineTab(index: Int) {
        activeEngine = index
        frontPage(index).web?.let {
            it.bringToFront()
            pace(it, slow = false)
        }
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
            EngineState.SIGNED_IN -> settings.trouble(i).ifEmpty { "Signed in" }
            EngineState.SIGN_IN -> "Sign in"
            EngineState.CAPTCHA -> "Verify"
            EngineState.NOT_READY -> "Not loaded"
        }
        label.setBackgroundResource(if (action) R.drawable.bg_button else 0)
        val trouble = state == EngineState.SIGNED_IN && settings.trouble(i).isNotEmpty()
        label.setTextColor(color(if (action) R.color.on_button else if (trouble) R.color.danger else R.color.muted))
        val side = if (action) dp(13) else 0
        label.setPadding(side, 0, side, 0)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- top bar and mode

    private fun setupTopBar() {
        binding.btnDrawer.setOnClickListener {
            binding.drawerLayout.openDrawer(GravityCompat.START)
            refreshAccountChats(force = false)
        }
        binding.btnTopSearch.setOnClickListener {
            searchOnOpen = true
            binding.drawerLayout.openDrawer(GravityCompat.START)
        }
        binding.btnTopProjects.setOnClickListener { showProjects() }
        binding.btnNewChat.setOnClickListener { startNewChat() }
        binding.tvChatProject.setOnClickListener { projectScreens.find(currentSession.projectId)?.let(::showProjects) }
        binding.btnMode.setOnClickListener { showModeSheet() }
    }

    private fun modeName(mode: Int) = when (mode) {
        MODE_TEAM -> "Team"
        MODE_COMPARE -> "Compare"
        MODE_PUBLISH -> "Publish"
        else -> engines[mode].name
    }

    private fun showModeSheet() {
        val sheet = BottomSheetDialog(this)
        val v = SheetModeBinding.inflate(layoutInflater)
        val options = listOf(
            Triple(MODE_TEAM, v.optTeam, v.optTeamCheck),
            Triple(MODE_PUBLISH, v.optPublish, v.optPublishCheck),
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
        if (mode == settings.mode) return
        settings.mode = mode
        if (mode >= 0) settings.lastSingle = mode
        startNewChat()
        renderMode()
        accountListJob?.cancel()
        accountListNote = ""
        refreshAccountChats(force = true)
        renderHistory()
    }

    private fun renderMode() {
        binding.btnMode.text = modeName(settings.mode)
        renderHome()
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
        renderHome()
    }

    /** The lines under the greeting: teams, the AIs of a comparison, or a few ideas for one AI. */
    private fun renderHome() {
        val box = binding.homeList
        box.removeAllViews()
        fun line(title: String, sub: String = "", icon: Int = R.drawable.ic_right, colour: Int = R.color.ink, action: () -> Unit): View {
            val row = ItemHomeBinding.inflate(layoutInflater, box, true)
            row.tvHomeTitle.text = title
            row.tvHomeTitle.setTextColor(color(colour))
            row.tvHomeSub.text = sub
            row.tvHomeSub.isVisible = sub.isNotEmpty()
            row.ivHome.setImageResource(icon)
            row.root.setOnClickListener { action() }
            return row.root
        }
        val mode = currentSession.mode
        binding.tvHomeHeader.isVisible = mode < 0
        when (mode) {
            MODE_TEAM -> {
                binding.tvHomeHeader.text = getString(R.string.your_teams)
                val names = engines.map { it.name }
                for (team in settings.teams) {
                    val order = TeamOrder.encode(team.steps)
                    val chosen = currentSession.team == order
                    line(team.name, team.order(names), if (chosen) R.drawable.ic_check else R.drawable.ic_right) {
                        currentSession.team = if (chosen) "" else order
                        renderHome()
                        if (!chosen) setPrompt(binding.etPrompt.text?.toString().orEmpty())
                    }.apply {
                        isSelected = chosen
                        setOnLongClickListener { editTeam(team); true }
                    }
                }
                line("New team", icon = R.drawable.ic_plus, colour = R.color.accent) { editTeam(null) }
            }
            MODE_COMPARE -> {
                binding.tvHomeHeader.text = getString(R.string.who_answers)
                val chosen = settings.compareWith
                for (engine in engines) line(engine.name, icon = if (engine.index in chosen) R.drawable.ic_check else 0) {
                    val now = if (engine.index in chosen) chosen - engine.index else chosen + engine.index
                    if (now.size < 2) toast("A comparison needs two AIs") else settings.compareWith = now
                    renderHome()
                }.isSelected = engine.index in chosen
            }
            MODE_PUBLISH -> {
                numberOldVideos()
                val videos = Posts.all(filesDir).filter { videoKept(it.video) }.takeLast(8).reversed()
                binding.tvHomeHeader.text = if (videos.isEmpty()) "Your videos appear here with their numbers" else "Your videos"
                for (video in videos) line(video.title, "ID ${video.id}" + if (video.posted.isEmpty()) "" else " · posted") { setPrompt("${video.id} ") }
            }
            else -> IDEAS.forEach { (title, start) -> line(title) { setPrompt(start) } }
        }
    }

    private fun editTeam(team: Team?) = TeamSheet(this, engines.map { it.name }).show(
        team,
        onDelete = {
            settings.teams = settings.teams - listOfNotNull(team).toSet()
            if (team != null && currentSession.messages.isEmpty() && currentSession.team == TeamOrder.encode(team.steps)) currentSession.team = ""
            renderHome()
        }
    ) { new ->
        val all = settings.teams
        settings.teams = if (team == null) all + new else all.map { if (it == team) new else it }
        // The team that was just made is the one the user wants to use.
        if (currentSession.messages.isEmpty()) currentSession.team = TeamOrder.encode(new.steps)
        renderHome()
    }

    // ---------------------------------------------------------------- prompt bar

    private fun setupPromptBar() {
        binding.btnAttach.setOnClickListener { showAddMenu() }
        binding.btnMic.setOnClickListener { startVoice() }
        binding.btnVoiceCancel.setOnClickListener { endVoice(keep = false) }
        binding.btnVoiceStop.setOnClickListener { finishVoice(send = false) }
        binding.btnVoiceSend.setOnClickListener { if (!busy()) finishVoice(send = true) }
        binding.btnSend.setOnClickListener { if (isRunning) stopTask() else sendFromPromptBar() }
    }

    /** Camera, photos, files and connectors, above the button. */
    private fun showAddMenu() {
        val v = PopupAddBinding.inflate(layoutInflater)
        val menu = PopupWindow(v.root, dp(220), ViewGroup.LayoutParams.WRAP_CONTENT, true).apply { elevation = dp(8).toFloat() }
        fun item(view: View, action: () -> Unit) = view.setOnClickListener {
            menu.dismiss()
            try {
                action()
            } catch (_: ActivityNotFoundException) {
                toast("This phone has no app for that")
            }
        }
        item(v.addCamera, ::takePhoto)
        item(v.addPhotos) { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
        item(v.addFiles) { chatFilePickerLauncher.launch(filePickerIntent()) }
        item(v.addPrompts) { PromptSheet(this, settings, ::addToPrompt).show(binding.etPrompt.text.toString().trim()) }
        item(v.addConnectors, ::showConnectors)
        v.root.measure(View.MeasureSpec.makeMeasureSpec(dp(220), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        menu.showAsDropDown(binding.btnAttach, 0, -(v.root.measuredHeight + binding.btnAttach.height + dp(8)))
    }

    /** A saved prompt comes after what is typed already. */
    private fun addToPrompt(text: String) {
        val typed = binding.etPrompt.text?.toString().orEmpty().trimEnd()
        setPrompt(if (typed.isEmpty()) text else "$typed\n$text")
    }

    private class MenuItem(val title: String, val icon: Int, val action: () -> Unit)

    /** A small menu at [anchor], above it when there is more room. */
    private fun showMenu(anchor: View, items: List<MenuItem>, atEnd: Boolean = false) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_popup)
            clipToOutline = true
            setPadding(0, dp(8), 0, dp(8))
        }
        val menu = PopupWindow(box, dp(230), ViewGroup.LayoutParams.WRAP_CONTENT, true).apply { elevation = dp(8).toFloat() }
        items.forEach { item ->
            val row = layoutInflater.inflate(R.layout.item_menu, box, false) as TextView
            row.text = item.title
            row.setCompoundDrawablesRelativeWithIntrinsicBounds(item.icon, 0, 0, 0)
            // Some of them are white or grey at their other places.
            androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(row, android.content.res.ColorStateList.valueOf(color(R.color.ink)))
            row.setOnClickListener {
                menu.dismiss()
                item.action()
            }
            box.addView(row)
        }
        val high = items.size * dp(50) + dp(16)
        val place = IntArray(2).also(anchor::getLocationInWindow)
        val up = place[1] - high - dp(4)
        val down = place[1] + anchor.height + dp(4)
        val room = binding.root.height - dp(24)
        // A long message can fill the screen. Then the menu stands on it.
        val y = if (up >= dp(24)) up else if (down + high <= room) down else maxOf(dp(24), (room - high) / 2)
        val x = if (atEnd) binding.root.width - dp(230 + 16) else place[0].coerceIn(dp(12), maxOf(dp(12), binding.root.width - dp(230 + 12)))
        menu.showAtLocation(binding.root, android.view.Gravity.TOP or android.view.Gravity.START, x, y)
    }

    /** Under an answer. */
    private fun answerMenu(anchor: View, msg: ChatMessage) {
        val at = chatMessages.indexOfFirst { it.id == msg.id }
        val question = chatMessages.take(maxOf(at, 0)).lastOrNull { it.isUser }
        showMenu(anchor, listOfNotNull(
            if (question != null) MenuItem("Ask another AI", R.drawable.ic_ask_other) { askAnother(question) } else null,
            if (reader.reading == msg.id) MenuItem("Stop reading", R.drawable.ic_stop_video) { reader.stop() }
            else MenuItem("Read aloud", R.drawable.ic_sound) { readAloud(msg) },
            MenuItem("Save as PDF", R.drawable.ic_file) { savePaper(msg, "pdf") },
            MenuItem("Save as Word", R.drawable.ic_file) { savePaper(msg, "docx") }
        ))
    }

    /** On a message of the user, after a long press. */
    private fun questionMenu(anchor: View, msg: ChatMessage) = showMenu(anchor, listOf(
        MenuItem("Edit and send again", R.drawable.ic_edit_small) { editAgain(msg) },
        MenuItem("Copy", R.drawable.ic_copy) {
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(ClipData.newPlainText("LimeAI", wordsOf(msg)))
            toast("Copied")
        },
        MenuItem("Save as prompt", R.drawable.ic_prompts) {
            val text = wordsOf(msg)
            if (text.isEmpty()) return@MenuItem
            settings.prompts = settings.prompts - text + text
            toast("Saved. You find it in the + menu.")
        }
    ), atEnd = true)

    private fun wordsOf(msg: ChatMessage) = msg.text.lastIndexOf(ChatAdapter.ATTACHED).let { if (it >= 0 && msg.text.endsWith("]")) msg.text.take(it) else msg.text }.trim()

    /** The files that were sent with a message, as far as they are still in the app, and whether that is all of them. */
    private fun filesOf(msg: ChatMessage): Pair<List<StagedAttachment>, Boolean> {
        val cut = msg.text.lastIndexOf(ChatAdapter.ATTACHED).takeIf { it >= 0 && msg.text.endsWith("]") } ?: return emptyList<StagedAttachment>() to true
        val names = msg.text.substring(cut + ChatAdapter.ATTACHED.length, msg.text.length - 1).split(", ")
        val files = MarkdownText.parse(msg.media).flatMap { s ->
            when (s) {
                is MarkdownText.Gallery -> s.pictures.mapNotNull { p ->
                    val file = if (p.video) Videos.file(this, p.id) else Pictures.file(this, p.id)
                    file?.let { StagedAttachment(Uri.fromFile(it), p.alt, if (p.video) Videos.typeOf(it) else Pictures.typeOf(it)) }
                }
                is MarkdownText.Attachment -> listOfNotNull(Files.file(this, s.id)?.let { StagedAttachment(Uri.fromFile(it), s.name, Files.typeOf(s.name)) })
                else -> emptyList()
            }
        }
        // A name can have a comma of its own.
        return files to (files.size >= names.size || files.joinToString(", ") { it.name } == names.joinToString(", "))
    }

    private fun editAgain(msg: ChatMessage) {
        fun fill() {
            val (files, all) = filesOf(msg)
            stagedAttachments.clear()
            stagedAttachments.addAll(files)
            renderAttachmentChips()
            setPrompt(wordsOf(msg))
            if (!all) toast("Not all files are in the app any more. Attach them again.")
        }
        if (binding.etPrompt.text.isNullOrBlank() && stagedAttachments.isEmpty()) fill()
        else MaterialAlertDialogBuilder(this)
            .setTitle("Replace what you have typed?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Replace") { _, _ -> fill() }
            .show()
    }

    /** The same question in a new chat with one of the other AIs. */
    private fun askAnother(question: ChatMessage) {
        val others = (0 until ENGINE_COUNT).filter { it != currentSession.mode }
        MaterialAlertDialogBuilder(this)
            .setTitle("Ask another AI")
            .setItems(others.map { engines[it].name }.toTypedArray()) { _, which ->
                if (!online()) return@setItems toast(NO_INTERNET)
                val (files, all) = filesOf(question)
                setMode(others[which])
                if (all) sendToAi(wordsOf(question), files)
                else {
                    stagedAttachments.clear()
                    stagedAttachments.addAll(files)
                    renderAttachmentChips()
                    setPrompt(wordsOf(question))
                    toast("Not all files are in the app any more. Attach them again.")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private val reader by lazy {
        Reader(this, object : Reader.Listener {
            override fun onReading(id: Long?) {
                chatAdapter.reading = id
            }

            override fun onNoVoice(language: String?) {
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(if (language == null) "This phone cannot read aloud" else "No $language voice")
                    .setMessage("${if (language == null) "It has no speech service." else "Your phone has no $language voice yet."} You can add one in the text to speech settings of the phone.")
                    .setNegativeButton("Close", null)
                    .setPositiveButton("Open settings") { _, _ ->
                        try {
                            startActivity(Intent("com.android.settings.TTS_SETTINGS"))
                        } catch (_: ActivityNotFoundException) {
                            toast("Look for text to speech in the settings of your phone")
                        }
                    }
                    .show()
            }
        })
    }

    private fun readAloud(msg: ChatMessage) {
        chatAdapter.pauseVideo()
        reader.read(msg.id, msg.text)
        if (reader.reading == null) toast("There is no text to read in this answer")
    }

    private fun savePaper(msg: ChatMessage, ending: String) {
        val title = currentSession.title.lineSequence().first().trim().ifEmpty { "LimeAI answer" }.take(60)
        mainScope.launch {
            val file = File(File(cacheDir, "papers").apply { mkdirs() }, "answer.$ending")
            val good = withContext(Dispatchers.IO) {
                try {
                    val blocks = Paper.blocks(applicationContext, msg.text)
                    file.outputStream().use { if (ending == "pdf") Paper.pdf(applicationContext, blocks, it) else Paper.word(applicationContext, blocks, it) }
                    true
                } catch (_: java.io.IOException) {
                    false
                }
            }
            if (good) saveFile(file, "$title.$ending") else toast("The file could not be saved. The phone may be full.")
        }
    }

    // ---------------------------------------------------------------- the internet

    private val network by lazy { getSystemService(android.net.ConnectivityManager::class.java) }

    /** Only when the phone has no connection at all. What a connection can do is not always told right. */
    private fun online() = network.activeNetwork != null

    private val networkWatch = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: android.net.Network) = look()
        override fun onLost(network: android.net.Network) = look()
        // Changing from Wi-Fi to mobile data takes a moment.
        private fun look() {
            binding.root.postDelayed({ if (!isDestroyed) showOffline() }, 1500)
        }
    }

    private fun showOffline() {
        binding.tvOffline.isVisible = !online()
    }

    private fun takePhoto() {
        val dir = File(cacheDir, "camera").apply { mkdirs() }
        photoName = "Photo-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.jpg"
        cameraLauncher.launch(FileProvider.getUriForFile(this, "$packageName.fileprovider", File(dir, photoName)))
    }

    /** GitHub is part of LimeAI. The other apps are connected on the page of each AI. */
    private fun showConnectors() {
        val sheet = BottomSheetDialog(this)
        val v = SheetConnectorsBinding.inflate(layoutInflater)
        if (GitHubSyncManager.isConnected(this)) v.conGitHubSub.text = getString(R.string.connected_as, GitHubSyncManager.getUsername(this))
        v.conGitHub.setOnClickListener {
            sheet.dismiss()
            if (GitHubSyncManager.isConnected(this)) showSettingsLayer() else connectGitHub()
        }
        listOf(v.con0, v.con1, v.con2, v.con3).forEachIndexed { i, row ->
            row.setOnClickListener {
                sheet.dismiss()
                val page = frontPage(i)
                if (page.run != null) {
                    toast("${engines[i].name} is working in this chat. Open a new chat first.")
                    return@setOnClickListener
                }
                page.detour = true
                page.web?.loadUrl(CONNECTOR_PAGES[i])
                showEngineLayer(i)
            }
        }
        sheet.setContentView(v.root)
        sheet.show()
    }

    // ---------------------------------------------------------------- voice

    private fun startVoice() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            listen()
        } else {
            voiceWanted = true
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun askForMicrophone() {
        MaterialAlertDialogBuilder(this)
            .setTitle("LimeAI may not use the microphone")
            .setMessage("Open the app settings, tap Permissions, and allow the microphone.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open settings") { _, _ ->
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
            .show()
    }

    private fun listen() {
        if (binding.rowSpeaking.isVisible) return
        if (settings.voiceByChatGpt) voice.record() else voice.start(settings.voiceLanguage)
    }

    /** While the user speaks, the buttons under the box are the ones for the voice. */
    private fun showVoice(on: Boolean, writing: Boolean = false) {
        binding.rowPrompt.isVisible = !on
        binding.rowSpeaking.isVisible = on
        binding.voiceWave.isVisible = !writing
        binding.voiceWriting.isVisible = writing
        binding.btnVoiceStop.isVisible = !writing
        binding.btnVoiceSend.isVisible = !writing
        binding.etPrompt.hint = if (on) "Listening" else "Message LimeAI"
    }

    /** Stops the microphone. The last words can still be on their way after that. */
    private fun finishVoice(send: Boolean) {
        voiceSends = send
        showVoice(on = true, writing = true)
        voice.finish()
    }

    /** Ends it right away, with or without the words that have arrived. */
    private fun endVoice(keep: Boolean) {
        voice.cancel()
        voiceJob?.cancel()
        voiceParts?.close()
        voiceParts = null
        showVoice(on = false)
        if (!keep) putText(textBeforeVoice)
    }

    private fun voiceIsDone(problem: String?) {
        showVoice(on = false)
        if (problem != null) toast(problem) else if (voiceSends && !isRunning) sendFromPromptBar()
    }

    /** The end of the text is always in view, however long it gets. */
    private fun putText(text: String) {
        binding.etPrompt.setText(text)
        binding.etPrompt.setSelection(text.length)
        binding.etPrompt.post { binding.etPrompt.run { bringPointIntoView(length()) } }
    }

    private fun addSpoken(before: String, text: String) = putText(listOf(before.trimEnd(), text.trim()).filter { it.isNotEmpty() }.joinToString(" "))

    private val voiceListener = object : VoiceInput.Listener {
        override fun onStarted() {
            textBeforeVoice = binding.etPrompt.text?.toString().orEmpty()
            voiceSends = false
            binding.voiceWave.clear()
            hideKeyboard()
            showVoice(on = true)
            if (settings.voiceByChatGpt) writeParts()
        }

        override fun onLevel(level: Float) = binding.voiceWave.add(level)

        override fun onText(text: String) = addSpoken(textBeforeVoice, text)

        override fun onPart(file: File) {
            voiceParts?.trySend(file)
        }

        override fun onEnded(problem: String?) {
            val parts = voiceParts ?: return voiceIsDone(problem)
            // [writeParts] ends when it has done the last one.
            if (problem != null) toast(problem)
            showVoice(on = true, writing = true)
            parts.close()
        }

        override fun onUnavailable() {
            showVoice(on = false)
            offerOtherVoice()
        }
    }

    private fun writeParts() {
        val parts = Channel<File>(Channel.UNLIMITED)
        voiceParts = parts
        voiceJob = mainScope.launch {
            var problem: String? = null
            var any = false
            for (file in parts) {
                any = true
                var o = writtenByChatGpt(file)
                if (o?.optString("state") == "FAILED") o = writtenByChatGpt(file)
                withContext(Dispatchers.IO) { file.delete() }
                val text = o?.takeIf { it.optString("state") == "OK" }?.optString("text")
                if (text != null) {
                    if (text.isNotBlank()) addSpoken(binding.etPrompt.text?.toString().orEmpty(), text)
                    continue
                }
                if (o?.optString("state") == "SIGNED_OUT") {
                    voice.cancel()
                    problem = "Sign in to ChatGPT under AI accounts first"
                    break
                }
                problem = "ChatGPT could not write down a part (${o?.optString("code").orEmpty().ifEmpty { "no answer" }})"
            }
            voiceParts = null
            voiceIsDone(problem ?: if (any) null else "Did not hear anything")
        }
    }

    private fun offerOtherVoice() {
        MaterialAlertDialogBuilder(this)
            .setTitle("This phone has no speech service")
            .setMessage(
                "The Google app has one. Install it or turn it on, and allow it to use the microphone.\n\n" +
                    "Or LimeAI records your voice and your own ChatGPT account writes it down. The recording is then sent to ChatGPT."
            )
            .setNegativeButton("Google app") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$GOOGLE_APP")))
                } catch (_: ActivityNotFoundException) {
                    toast("Look for the Google app in your app store")
                }
            }
            .setPositiveButton("Use ChatGPT") { _, _ ->
                settings.voiceByChatGpt = true
                renderSettings()
                listen()
            }
            .show()
    }

    private suspend fun writtenByChatGpt(file: File): JSONObject? {
        val wv = web(EngineConfigStore.IDX_CHATGPT) ?: return null
        val b64 = withContext(Dispatchers.IO) { Base64.encodeToString(file.readBytes(), Base64.NO_WRAP) }
        val id = UUID.randomUUID().toString()
        wv.evaluateJavascript(JsOrchestratorEngine.buildInitFileTransferJs(id, file.name, SpeechFile.typeOf(file)), null)
        b64.chunked(256 * 1024).forEach { wv.evaluateJavascript(JsOrchestratorEngine.buildAppendChunkJs(id, it), null) }
        return pageJob(EngineConfigStore.IDX_CHATGPT, AccountJs.transcribe(id, settings.voiceLanguage.substringBefore('-')))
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
        // What is typed stays in the box.
        if (!online()) {
            showOffline()
            return toast(NO_INTERNET)
        }
        // "upload" there means the Facebook page, not GitHub.
        if (currentSession.mode == MODE_PUBLISH) return sendToAi(prompt, files)
        val wish = PushIntent.read(prompt)
        if (wish.refuses) currentSession.pushRepo = ""
        if (wish.wants && currentSession.mode == MODE_COMPARE) {
            toast("Only one AI can upload. Tap Continue under an answer first.")
            return
        }
        when {
            !wish.wants -> sendToAi(prompt, files)
            GitHubSyncManager.isConnected(this) -> sendWithGitHub(prompt, files, wish)
            else -> {
                hideKeyboard()
                connectGitHub(onWithout = { if (!busy()) sendToAi(prompt, files) }) { sendWithGitHub(prompt, files, wish) }
            }
        }
    }

    private fun sendToAi(prompt: String, files: List<StagedAttachment>, only: List<Int> = emptyList()) {
        showUserMessage(prompt, files)
        runTask(prompt, files, only)
    }

    /** A button in an answer was tapped. In a comparison that only concerns the AI that offered it. */
    private fun choose(text: String) {
        if (busy()) return
        val asker = currentSession.messages.lastOrNull { it.group != 0L }?.let { pickedTab(it.group) }?.takeIf { it >= 0 && currentSession.mode == MODE_COMPARE }
        sendToAi(text, emptyList(), listOfNotNull(asker))
    }

    private fun showUserMessage(prompt: String, files: List<StagedAttachment>) {
        binding.etPrompt.text?.clear()
        stagedAttachments.clear()
        renderAttachmentChips()
        hideKeyboard()
        if (binding.rowSpeaking.isVisible) endVoice(keep = true)
        follow = true

        val names = files.joinToString(", ") { it.name }
        val shown = listOf(prompt, if (files.isEmpty()) "" else "${ChatAdapter.ATTACHED}$names]")
            .filter { it.isNotEmpty() }.joinToString("\n\n")
        val message = ChatMessage(isUser = true, senderLabel = "You", text = shown)
        addMessage(message)
        if (files.isNotEmpty()) keepSentFiles(currentSession, message, files)
    }

    private fun isMedia(file: StagedAttachment) = file.mimeType.startsWith("image/") || file.mimeType.startsWith("video/")

    /** Keeps the files of a message in the app, to show the pictures and videos in the chat and to send all of it again. */
    private fun keepSentFiles(session: ChatSession, message: ChatMessage, files: List<StagedAttachment>) {
        mainScope.launch {
            val media = withContext(Dispatchers.IO) {
                files.mapNotNull { file ->
                    val name = MarkdownText.nameIn(file.name)
                    try {
                        // A very long video would push everything else out of the room the app has.
                        val length = contentResolver.openAssetFileDescriptor(file.uri, "r")?.use { it.length } ?: 0
                        if (length > Storage.LIMIT / 2) return@mapNotNull null
                        contentResolver.openInputStream(file.uri)?.use { input ->
                            if (!isMedia(file)) {
                                // Reading more than the app has memory for would end it.
                                if (length > MAX_KEPT) null
                                else Files.keep(applicationContext, input.readBytes())?.let { "<LimeFile name=\"${attribute(name)}\" id=\"$it\"/>" }
                            } else if (file.mimeType.startsWith("video/")) Videos.keepSent(applicationContext, input)?.let { (id, w, h) -> "![$name](vid:$id \"${w}x$h\")" }
                            else Pictures.save(applicationContext, input.readBytes())?.let { id ->
                                val (w, h) = Pictures.shape(applicationContext, id) ?: (0 to 0)
                                "![$name](pic:$id \"${w}x$h\")"
                            }
                        }
                    } catch (_: Exception) {
                        // It is still sent, and its name stays in the message.
                        null
                    } catch (_: OutOfMemoryError) {
                        null
                    }
                }.joinToString("\n\n")
            }
            val at = session.messages.indexOfFirst { it.id == message.id }
            if (media.isEmpty() || at < 0) return@launch
            session.messages[at] = session.messages[at].copy(media = media)
            saveSessions()
            val row = chatMessages.indexOfFirst { it.id == message.id }
            if (session !== currentSession || row < 0) return@launch
            chatMessages[row] = session.messages[at]
            chatAdapter.notifyItemChanged(row)
            if (follow) binding.rvChat.doOnNextLayout { scrollToEnd() }
            tidyStorage()
        }
    }

    private fun redoLast() {
        val last = currentSession.messages.lastOrNull { it.isUser } ?: return
        // In a comparison only the AI in view tries again, and the others go on.
        val again = pickedTab(last.id).takeIf { currentSession.mode == MODE_COMPARE && it >= 0 }
        if (if (again == null) busy() else runInView() != null) return
        if (!online()) return toast(NO_INTERNET)
        val (files, all) = filesOf(last)
        if (!all) {
            toast("Not all files are in the app any more. Attach them again.")
            return
        }
        runTask(wordsOf(last), files, listOfNotNull(again))
    }

    private fun renderAttachmentChips() {
        binding.attachmentChipContainer.removeAllViews()
        binding.attachmentScroll.isVisible = stagedAttachments.isNotEmpty()
        stagedAttachments.forEach { file ->
            if (isMedia(file)) {
                binding.attachmentChipContainer.addView(mediaChip(file))
                return@forEach
            }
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

    /** A small picture of what will be sent, with a cross to take it away. */
    private fun mediaChip(file: StagedAttachment) = FrameLayout(this).apply {
        val video = file.mimeType.startsWith("video/")
        layoutParams = LinearLayout.LayoutParams(dp(84), dp(84)).apply { marginEnd = dp(8) }
        setBackgroundResource(R.drawable.bg_picture)
        clipToOutline = true
        addView(ImageView(this@MainActivity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = file.name
            Pictures.preview(this, file.uri, video, dp(84))
        }, FrameLayout.LayoutParams(dp(84), dp(84)))
        if (video) addView(ImageView(this@MainActivity).apply {
            setImageResource(R.drawable.ic_play)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
        addView(ImageButton(this@MainActivity).apply {
            setImageResource(R.drawable.ic_remove)
            // The sign is small, but the finger gets more room.
            background = InsetDrawable(ContextCompat.getDrawable(context, R.drawable.bg_over_picture), dp(8))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Remove ${file.name}"
            setOnClickListener {
                stagedAttachments.remove(file)
                renderAttachmentChips()
            }
        }, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.END))
    }

    /** [only] are the AIs of a comparison that get the message. When it is empty, all of them do. */
    private fun runTask(prompt: String, files: List<StagedAttachment>, only: List<Int> = emptyList()) {
        if (currentSession.mode == MODE_COMPARE) return compare(prompt, files, only)
        launchTask {
            val target = chatTarget()
            if (target != null) runWithGitHub(prompt, files, target, asked = false)
            else if (runAi(prompt, files) != null) tell(if (planWaits()) "The plan is ready" else "Your answer is ready", "")
        }
    }

    /** All AIs of the chat get the message at the same time, and none of them hears about the others. */
    private fun compare(prompt: String, files: List<StagedAttachment>, only: List<Int>) {
        val chat = currentSession
        val group = chat.messages.lastOrNull { it.isUser }?.id ?: return
        // Later messages go to the same AIs, also when the user chose others for new chats.
        if (chat.team.isEmpty()) chat.team = TeamOrder.encode(settings.compareWith.map { TeamOrder.Step(it) })
        val who = only.ifEmpty { TeamOrder.decode(chat.team).map { it.engine }.distinct() }
        if (group !in picked) picked[group] = who.first()
        for (engine in who) launchTask(engine = engine, group = group) {
            runSingle(prompt, files, null)
            if (runsOf(chat).size == 1 && chat.messages.any { it.group == group && !it.isStatus }) tell(if (who.size == 1) "Your answer is ready" else "Your answers are ready", "")
        }
        showRows()
    }

    /** The AIs that answered a question of a comparison or are doing it now. */
    private fun tabsOf(group: Long): List<Int> =
        (runs.filter { it.group == group }.map { it.engine } + currentSession.messages.filter { it.group == group }.map { it.engine }).distinct().sorted()

    private fun pickedTab(group: Long): Int = picked[group]
        ?: currentSession.messages.filter { it.group == group }.let { all -> all.firstOrNull { !it.isStatus } ?: all.firstOrNull() }?.engine ?: -1

    /** What the list shows of the open chat. Of the answers to one question that is only the one whose tab is open. */
    private fun rowsOf(chat: ChatSession): List<ChatMessage> {
        val groups = (chat.messages.map { it.group } + runs.filter { it.session === chat }.map { it.group }).filter { it != 0L }.toSet()
        if (groups.isEmpty()) return chat.messages.toList()
        val tabs = groups.filter { tabsOf(it).size > 1 }.associateWith(::pickedTab)
        return chat.messages.flatMap { m ->
            when {
                m.isUser && m.id in tabs -> listOf(m, ChatMessage(id = -m.id, isUser = false, senderLabel = ChatMessage.TABS, text = "", group = m.id))
                m.group in tabs && m.engine != tabs[m.group] -> emptyList()
                else -> listOf(m)
            }
        }
    }

    /** Brings the list in line with [rowsOf], and leaves every row alone that stays as it is. */
    private fun showRows() {
        val now = rowsOf(currentSession)
        if (now.map { it.id } != chatMessages.map { it.id }) {
            chatAdapter.setProgress(null)
            val before = chatMessages.toList()
            chatMessages.clear()
            chatMessages.addAll(now)
            DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = before.size
                override fun getNewListSize() = now.size
                override fun areItemsTheSame(old: Int, new: Int) = before[old].id == now[new].id
                override fun areContentsTheSame(old: Int, new: Int) = before[old] == now[new]
            }, false).dispatchUpdatesTo(chatAdapter)
            if (now.size > 1) chatAdapter.notifyItemRangeChanged(now.size - 2, 2)
            showWork()
        }
        now.forEachIndexed { i, m -> if (m.isTabs) chatAdapter.notifyItemChanged(i) }
    }

    private val tabsHost = object : ChatAdapter.Tabs {
        override fun of(group: Long) = tabsOf(group).map { engine ->
            ChatAdapter.Tab(
                engine, engines[engine].name, engine == pickedTab(group), runs.any { it.group == group && it.engine == engine }, group to engine in newInTab
            )
        }

        override fun pick(group: Long, engine: Int) {
            picked[group] = engine
            newInTab -= group to engine
            showRows()
        }

        /** The name stands on the tab already. */
        override fun named(msg: ChatMessage) = msg.group != 0L && msg.summary == engines.getOrNull(msg.engine)?.name && tabsOf(msg.group).size > 1
        override fun continueWith(msg: ChatMessage) =
            if (currentSession.mode == MODE_COMPARE && msg.group != 0L) engines.getOrNull(msg.engine)?.name else null

        override fun goOn(msg: ChatMessage) = goOnWith(msg.engine)
    }

    /** The comparison is over. From now on this is a normal chat with the AI that the user liked best. */
    private fun goOnWith(engine: Int) {
        val chat = currentSession
        runsOf(chat).forEach(::stop)
        chat.mode = engine
        chat.team = ""
        settings.mode = engine
        settings.lastSingle = engine
        frontPage(engine)
        front[activeEngine]?.web?.bringToFront()
        saveSessions()
        accountListNote = ""
        renderMode()
        chatAdapter.notifyItemRangeChanged(0, chatAdapter.itemCount)
        toast("${engines[engine].name} answers from here on")
    }

    /** What the AIs get to know when the result goes to GitHub. */
    private class GitHubContext(val note: String, val project: File?)

    /** Returns the answers with all their files, or null when there is none. */
    private suspend fun runAi(prompt: String, files: List<StagedAttachment>, github: GitHubContext? = null): List<String>? {
        if (thisChat.mode == MODE_PUBLISH) return publishTurn(prompt)
        if (thisChat.mode != MODE_TEAM) return runSingle(prompt, files, github)
        // A recap that fails has said why. Its words are not for the AIs after that.
        val recap = if (github == null) recapTurn(prompt, files) else null
        return if (recap != null) recap() else runTeam(prompt, files, github)
    }

    /** Starts the work of the open chat. It ends with an answer, a failure or the stop button, wherever the user is then. */
    private fun launchTask(quiet: Boolean = false, engine: Int = -1, group: Long = 0, block: suspend () -> Unit) {
        // The AIs of a comparison work side by side.
        runsOf(currentSession).filter { group == 0L || it.group != group }.forEach(::stop)
        val run = Run(currentSession, quiet, engine, group)
        runs += run
        run.job = mainScope.launch(runHere.asContextElement(run), kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                if (!isDestroyed) ended(run)
            }
        }
        if (!quiet) TaskService.start(this, workingChats())
        showWork()
        renderHistory()
        run.job?.start()
    }

    /** Puts the screen and the pages back. */
    private fun ended(run: Run) {
        if (!runs.remove(run)) return
        release(run)
        // The other AIs of a comparison may still be busy in this chat.
        val more = runOf(run.session) != null
        if (!more) File(cacheDir, "work/${run.session.id}").deleteRecursively()
        val others = workingChats()
        if (others == 0) TaskService.stop(this) else TaskService.start(this, others)
        if (run.session === currentSession) {
            showWork()
            if (run.group != 0L) showRows()
        } else if (!more && !run.quiet && run.session.messages.lastOrNull()?.isUser == false) unseen += run.session.id
        renderHistory()
        if (runs.isEmpty() && restylePending) restyle()
    }

    /** Ends the work of a chat and presses stop on the AI's page. */
    private fun stop(run: Run) {
        run.job?.cancel()
        run.live?.let { run.pages[it.engine]?.web?.evaluateJavascript(JsOrchestratorEngine.buildStopJs(), null) }
        ended(run)
    }

    /** The stop button. What has arrived so far stays. */
    private fun stopTask() {
        runsOf(currentSession).forEach(::stopWith)
    }

    private fun withoutPictures(text: String) = text.replace(Regex("!\\[[^\\]\\n]*]\\((?:pic|vid):[^)]*\\)"), "").trim()

    private fun stopWith(run: Run) {
        val part = run.live
        val text = part?.let { withoutPictures(liveText(it)) }.orEmpty()
        if (part == null || text.isEmpty()) addMessage(ChatMessage(isUser = false, senderLabel = ChatMessage.STATUS, text = "Stopped", engine = run.engine, group = run.group))
        else addMessage(ChatMessage(isUser = false, senderLabel = "Answer", text = text, summary = "${engines[part.engine].name}, stopped", engine = part.engine, steps = part.steps, group = run.group))
        // The user stopped it, so it is no news.
        newInTab -= run.group to run.engine
        run.live = part
        stop(run)
    }

    /** Shows how far the open chat is with its work, or that there is none. */
    private fun showWork() {
        // The dots move all the time, and a fast screen would draw everything twice as often for them.
        val rate = if (runs.isEmpty()) 0f else 60f
        if (window.attributes.preferredRefreshRate != rate) window.attributes = window.attributes.apply { preferredRefreshRate = rate }
        val run = runInView()
        binding.btnSend.setImageResource(if (isRunning) R.drawable.ic_stop else R.drawable.ic_send)
        binding.btnSend.contentDescription = if (isRunning) "Stop" else "Send"
        when {
            run?.live != null -> showLive()
            run == null || run.steps.isEmpty() -> chatAdapter.setProgress(null)
            else -> chatAdapter.setProgress(Progress(run.steps, run.canSkip))
        }
        showQuestion()
    }

    /** Tells about the work of a chat that is not in view: in the app, or as a notification when the user is elsewhere. */
    private fun tell(title: String, text: String) {
        val chat = thisChat
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            TaskService.tell(this, title, text.ifEmpty { chat.title }, chat.id)
        } else if (chat !== currentSession) {
            Snackbar.make(binding.rootContainer, "$title: ${chat.title}", Snackbar.LENGTH_LONG)
                .apply { if (binding.inputBox.isShown) setAnchorView(binding.inputBox) }
                .setAction("Open") { if (chat in sessions) openChat(chat) }
                .show()
        }
    }

    private fun setSteps(list: List<ProgressStep>, canSkip: Boolean = true) {
        val run = work ?: return
        val first = run.steps.isEmpty()
        run.steps = list
        run.canSkip = canSkip
        run.live = null
        if (!onScreen) return
        chatAdapter.setProgress(Progress(list, canSkip))
        binding.emptyState.isVisible = false
        if (first) binding.rvChat.scrollToPosition(chatAdapter.itemCount - 1)
    }

    /** Changes the small line under the work that is going on now. */
    private fun setStepNote(note: String) {
        val run = work ?: return
        run.live?.let {
            it.note = note
            showLive()
            return
        }
        if (run.steps.isEmpty()) return
        setSteps(run.steps.map { if (it.state == StepState.BUSY) it.copy(sub = note) else it }, run.canSkip)
    }

    /** From now on the chat shows what the page of [engine] shows. */
    private fun beginLive(engine: Int, next: String = "", canSkip: Boolean = false) {
        val run = work ?: return
        run.steps = emptyList()
        run.live = LiveAnswer(engine, next, canSkip)
        if (!onScreen) return
        binding.emptyState.isVisible = false
        showLive()
        if (follow) scrollToEnd()
    }

    /** Pictures are places without a picture until the answer is complete. */
    private fun liveText(l: LiveAnswer) =
        PAGE_PICTURE.replace(l.text) { "![${it.groupValues[1]}](pic:${it.groupValues[3]})" }
            .let { t -> PAGE_VIDEO.replace(t) { "![${it.groupValues[1]}](vid:${it.groupValues[3]})" } }.replace(NEEDS_FIX_AT_START, "").let(Crew::whileWriting)

    private val isSeen get() = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)

    private fun showLive() {
        val l = live ?: return
        // Nobody would see it. The newest state is drawn when the user comes back.
        if (!isSeen) return
        val named = (work ?: runInView())?.group?.let { it != 0L && tabsOf(it).size > 1 } == true
        if (onScreen) chatAdapter.setLive(Live(l.engine, if (named) "" else engines[l.engine].name, liveText(l), l.steps, l.note.ifEmpty { l.now }, l.next, l.canSkip))
    }

    private fun scrollToEnd() = binding.rvChat.post { if (follow) binding.rvChat.scrollBy(0, 1_000_000) }

    private fun whoIsNext(plan: List<TeamOrder.Step>, at: Int): String {
        val names = plan.drop(at + 1).map { engines[it.engine].name }
        return if (names.isEmpty()) "" else "${names.first()} is next" + names.drop(1).joinToString("") { ", then $it" }
    }

    /** What was said in this chat since [engine] spoke last. Each AI only sees its own page. */
    private fun messagesFor(engine: Int): List<ChatMessage> {
        val messages = thisChat.messages
        // Something that it made for another AI does not mean that it knows the rest.
        val since = messages.indexOfLast { it.engine == engine && !it.helps }
        val current = messages.indexOfLast { it.isUser }
        return messages.filterIndexed { i, m -> i > since && i != current && !m.isStatus && (m.isUser || m.engine >= 0 || since < 0) }
    }

    private fun unseenBy(engine: Int): String = messagesFor(engine).joinToString("\n\n") { m ->
        "### ${if (m.isUser) "User" else engines.getOrNull(m.engine)?.name ?: "Answer"}\n${MarkdownText.readable(m.text)}"
    }

    /** The pictures and videos in the text of an answer. */
    private fun picturesIn(text: String): List<MarkdownText.Picture> = MarkdownText.parse(text).flatMap {
        when (it) {
            is MarkdownText.Gallery -> it.pictures
            is MarkdownText.Row -> listOf(it.picture)
            else -> emptyList()
        }
    }.filter { it.id.isNotEmpty() }

    /** Pictures and files that [engine] has not seen yet, from the user and from the other AIs. */
    private suspend fun filesFor(engine: Int, checks: Boolean): List<StagedAttachment> {
        val messages = messagesFor(engine)
        return withContext(Dispatchers.IO) { filesOf(messages, engine, checks) }
    }

    private fun filesOf(messages: List<ChatMessage>, engine: Int, checks: Boolean): List<StagedAttachment> {
        val out = messages.flatMap { m ->
            if (m.isUser) filesOf(m).first
            // For a check the code is enough. Free accounts take only a few files a day.
            // The videos of a recap are for the user. An AI would only spend its free uploads on them.
            else if (m.engine == engine || (checks && m.helps) || m.details == "Recap") emptyList()
            else picturesIn(m.text).mapIndexedNotNull { i, p ->
                val file = (if (p.video) Videos.file(this@MainActivity, p.id) else Pictures.file(this@MainActivity, p.id)) ?: return@mapIndexedNotNull null
                val type = if (p.video) Videos.typeOf(file) else Pictures.typeOf(file)
                val name = if (m.helps) p.alt else Files.safeName(p.alt.take(40).ifBlank { "picture-${i + 1}" }.substringBeforeLast('.') + "." + type.substringAfter('/').substringBefore('+').replace("jpeg", "jpg"))
                StagedAttachment(Uri.fromFile(file), name, type)
            }
        }
        return out.filter { !it.mimeType.startsWith("video/") || engine == EngineConfigStore.IDX_GEMINI }.distinctBy { it.uri }.takeLast(MAX_PASSED)
    }

    /** What a page of this chat can use beside it: the files of the user and what the AIs made for each other. */
    private fun teamFiles(chat: ChatSession): Map<String, File> {
        val out = linkedMapOf(Film.KIT to motionKit)
        // Only on the main thread, because the list of messages changes there.
        for (m in chat.messages) {
            if (m.isUser) MarkdownText.parse(m.media).forEach { s -> if (s is MarkdownText.Attachment) Files.file(this, s.id)?.let { out[s.name] = it } }
            if (m.isUser || m.helps) picturesIn(if (m.isUser) m.media else m.text).forEach { p ->
                (if (p.video) Videos.file(this, p.id) else Pictures.file(this, p.id))?.let { out[p.alt] = it }
            }
        }
        return out
    }

    /** The motion kit as a file. Each version of the app writes its own once. */
    private val motionKit by lazy {
        File(filesDir, "kit-${BuildConfig.VERSION_CODE}/${Film.KIT}").also { f ->
            if (f.length() > 0) return@also
            filesDir.listFiles { d -> d.name.startsWith("kit-") }?.forEach { it.deleteRecursively() }
            f.parentFile?.mkdirs()
            assets.open(Film.KIT).use { from -> f.outputStream().use { from.copyTo(it) } }
        }
    }

    /** The chat up to now as text, or as a file on the page when it is long. */
    private suspend fun chatFor(engine: Int): String {
        val before = unseenBy(engine)
        // Claude does not keep a very long text in its box.
        if (before.length <= if (engine == EngineConfigStore.IDX_CLAUDE) MAX_CLAUDE else MAX_INLINE) return before
        val file = withContext(Dispatchers.IO) { workFile("chat-so-far.md").apply { writeText(before) } }
        injectLocalFileIntoWebView(engine, file, "text/markdown")
        delay(1500)
        return "It is long, so it is attached as ${file.name}. Read that file first."
    }

    /** The user's own words first, and then what this AI has to know about the others. */
    private suspend fun partRequest(
        plan: List<TeamOrder.Step>, at: Int, engine: Int, prompt: String, maker: Int, github: GitHubContext?, passed: List<StagedAttachment>, goOn: String
    ): String {
        val step = plan[at]
        val name = engines[engine].name
        val before = chatFor(engine)
        val note = github?.note.orEmpty()
        if (plan.size == 1 && before.isEmpty() && goOn.isEmpty()) return prompt + note
        val made = teamFiles(thisChat).keys
        val missing = messagesFor(engine).flatMap { Crew.needsIn(it.text) }.filter { it.kind != Crew.Kind.HELP && it.name !in made }.map { it.name }.distinct()
        return buildString {
            append(prompt).append(ProjectFiles.NOTE_START)
            if (plan.size > 1) {
                append("Several AIs work in this chat, and the user decides who does what. The order is ")
                append(plan.joinToString(", ") { engines[it.engine].name }).append(". You are ").append(name)
                append(if (engine == step.engine) "." else ", and you stand in for ${engines[step.engine].name}, which cannot go on.")
                if (step.part.isNotBlank()) append(" The user gave you this part: \"").append(step.part).append("\".")
                append(" Do your part now and do all of it. Leave the other parts to the others.")
                plan.getOrNull(at + 1)?.let { next ->
                    val other = engines[next.engine].name
                    append(" Your whole answer goes to $other by itself right after this. So write out in full what $other needs, and do not ask the user to copy or open anything.")
                }
                if (at > 0 && !step.checks) append(" Use what the others wrote below. A prompt that was written for you is your task: carry it out now and give the user the result.")
                if (isVideo(plan)) append("\n").append(Crew.videoBrief(step, at == 0, filmHere(), knows = thisChat.messages.any { it.engine == engine && !it.helps && at > 0 && Film.KIT in it.text }))
                if (step.checks && maker >= 0) {
                    append("\nYou look at the work of ${engines[maker].name}. If something in it has to be fixed, start your answer with $NEEDS_FIX and list every fix. ")
                    append("${engines[maker].name} then fixes it and you look again. If all is well, leave that word out and tell the user your result.")
                } else if (at == 0 || !isVideo(plan) || filmHere() == null) append(Crew.HOW_TO_ASK)
            } else append("You are ").append(name).append(". Other AIs answered in this chat before you.")
            append("\nAnswer in the language of the user.")
            if (plan.size > 1) append(Crew.HOW_TO_END)
            if (passed.isNotEmpty()) append("\nThese files from this chat are attached: ").append(passed.joinToString(", ") { it.name }).append(".")
            if (missing.isNotEmpty()) append("\nThese could not be made, so draw them with code or do without them: ").append(missing.joinToString(", ")).append(".")
            if (before.isNotEmpty()) append("\n\nThe chat before your turn:\n\n").append(before)
            append(note)
            append(goOn)
            append("\n\nNow it is your turn, $name.")
        }
    }

    private fun isVideo(plan: List<TeamOrder.Step>) =
        Crew.isVideoTeam(plan) || (plan.size > 1 && !plan[1].checks && thisChat.messages.any { it.isUser && Crew.wantsMotionVideo(it.text) })

    private suspend fun addPart(engine: Int, reply: String, details: String, who: String = engines[engine].name) {
        settings.setTrouble(engine, "")
        setEngineState(engine, engineStates[engine])
        val files = teamFiles(thisChat)
        // A video that has only its first scene is no finished work to keep as a file.
        val part = Film.pageIn(reply)?.let(Film::missing).orEmpty().isNotEmpty()
        val zip = if (part) null else withContext(Dispatchers.IO) { ZipPackager.packageResponseToZip(this@MainActivity, reply, thisChat.title, files) }
        addAnswer(reply, zip, who, details, engine)
    }

    /** Every chat has its own place for files that are only passed on. */
    private fun workFile(name: String) = File(File(cacheDir, "work/${thisChat.id}").apply { mkdirs() }, name)

    /** A short message that is about this AI and no other one. */
    private fun onlyNames(text: String, engine: Int): Boolean {
        val words = text.split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }
        return words.size <= 14 && words.map(TeamOrder::engineOf).filter { it >= 0 }.distinct() == listOf(engine)
    }

    private fun needsFix(reply: String) = NEEDS_FIX.trimEnd(':') in reply.take(60).uppercase()

    // ---------------------------------------------------------------- a team whose AIs help each other

    /** A finished part and the AI that finished it. [who] names everyone who worked on it. */
    private class Done(val engine: Int, val text: String, val who: String)

    /** The parts of the work, without what the AIs only made for each other. */
    private fun partsOf(messages: List<ChatMessage>) = messages.filter { !it.isUser && !it.isStatus && it.engine >= 0 && !it.helps }

    private fun canWork(engine: Int) = work?.limited?.contains(engine) != true && engineStates[engine] != EngineState.SIGN_IN && engineStates[engine] != EngineState.CAPTCHA

    private fun atLimit(engine: Int) {
        work?.limited?.add(engine)
        settings.setTrouble(engine, "Message limit reached")
        setEngineState(engine, engineStates[engine])
    }

    private fun drop(message: ChatMessage) {
        thisChat.messages.removeAll { it.id == message.id }
        saveSessions()
        if (thisChat === currentSession) showRows()
    }

    /**
     * Has a part of the work done. When the AI reaches its limit in the middle, another one goes on
     * from there with everything that exists already. [avoid] is not asked to stand in, and [open] is
     * unfinished work from before. [send] gets what the AI has to know to go on, and whether the
     * unfinished work is its own. Work in [pieces] is always whole as far as it goes.
     */
    private suspend fun getDone(
        first: Int, part: String, next: String, canSkip: Boolean, avoid: Int = -1, open: ChatMessage? = null, pieces: Boolean = false, send: suspend (engine: Int, goOn: String, own: Boolean) -> String?
    ): Done? {
        val run = work ?: return null
        var engine = first
        var unfinished = open
        var left = open?.text.orEmpty()
        val names = linkedSetOf<String>()
        open?.let { names += it.summary.removeSuffix(UNFINISHED).split(" and ") }
        var again = 0
        while (true) {
            if (engine in run.limited) {
                val name = engines[engine].name
                val other = STAND_INS.firstOrNull { it != avoid && canWork(it) }
                if (other == null) {
                    addStatus("$name has reached its message limit, and no other AI can go on right now." + if (left.isEmpty()) "" else " The work up to here is kept. Write \"go on\" later, and it goes on from here.")
                    return null
                }
                addStatus("$name has reached its message limit. ${engines[other].name} ${if (left.isEmpty()) "takes over this part" else "goes on from there"}.")
                engine = other
                again = 0
            }
            beginLive(engine, next, canSkip)
            run.problem = ""
            run.skipped = false
            run.mutes = Run.LIMITS
            val own = unfinished?.engine == engine
            if (pieces) run.keep = { text ->
                left = text
                names += engines[engine].name
                val now = ChatMessage(isUser = false, senderLabel = "Answer", text = text, summary = names.joinToString(" and ") + UNFINISHED, details = part, engine = engine)
                unfinished?.let(::drop)
                unfinished = now
                addMessage(now)
            }
            val reply = try {
                send(engine, if (left.isEmpty()) "" else Crew.goOn(if (own) "" else engines[unfinished?.engine ?: first].name, left), own)
            } finally {
                run.mutes = 0
                run.keep = null
            }
            val limited = "limit" in run.problem ||
                (reply != null && !run.skipped && !Crew.isWhole(reply) && ASK !in reply && diagnoseEngine(engine).rateLimited)
            if (reply == null && !limited) return null
            if (reply != null && !limited && (run.skipped || Crew.isWhole(reply) || ASK in reply || !Crew.isCut(reply) || again >= MAX_AGAIN)) {
                val steps = live
                unfinished?.let(::drop)
                live = steps
                names += engines[engine].name
                return Done(engine, if (left.isEmpty() || pieces) Crew.withoutEnd(reply) else Crew.join(left, Crew.withoutEnd(reply)), names.joinToString(" and "))
            }
            val thought = live?.takeIf { it.engine == engine }
            val use = if (pieces) "" else Crew.usable(reply ?: thought?.let { withoutPictures(liveText(it)) }.orEmpty())
            if (use.isNotEmpty()) {
                left = if (left.isEmpty()) use else Crew.join(left, use)
                names += engines[engine].name
                unfinished?.let(::drop)
                unfinished = ChatMessage(
                    isUser = false, senderLabel = "Answer", text = left, summary = names.joinToString(" and ") + UNFINISHED, details = part, engine = engine, steps = thought?.steps.orEmpty()
                ).also { addMessage(it) }
            }
            if (limited) atLimit(engine) else again++
        }
    }

    /** A message about work that this AI knows. One that stands in for it reads the chat first. */
    private suspend fun tellAbout(engine: Int, knows: Int, text: String, goOn: String, own: Boolean, files: List<StagedAttachment> = emptyList()): String? {
        if (own) return goOnWithOwn(engine, goOn)
        val passed = (if (engine == knows) emptyList() else filesFor(engine, checks = true)) + files
        if (!attachFiles(engine, passed)) return null
        val before = if (engine == knows) "" else "Several AIs work in this chat. You are ${engines[engine].name} and stand in for ${engines[knows].name}, which cannot go on.\n\nThe chat before your turn:\n\n${chatFor(engine)}\n\n"
        return sendAndWaitForReply(engine, before + goOn.trim().let { if (it.isEmpty()) "" else "$it\n\n" } + text)
    }

    private suspend fun goOnWithOwn(engine: Int, goOn: String): String? =
        if (attachFiles(engine, emptyList())) sendAndWaitForReply(engine, "${goOn.trim()}\n${Crew.HOW_TO_END}\n[Go-on-${UUID.randomUUID().toString().take(4)}]") else null

    /** What came back for a request, in the form in which the chat keeps it, or null when it is not what was asked for. */
    private fun resultFor(need: Crew.Need, reply: String): String? {
        if (need.kind == Crew.Kind.HELP) return Crew.withoutEnd(reply).takeIf { it.isNotBlank() && ASK !in it }
        val video = need.kind == Crew.Kind.VIDEO
        val p = picturesIn(reply).firstOrNull { it.video == video } ?: return null
        return "![${need.name}](${if (video) "vid" else "pic"}:${p.id}${if (p.width > 0) " \"${p.width}x${p.height}\"" else ""})"
    }

    private fun isThere(need: Crew.Need, chat: ChatSession) =
        if (need.kind == Crew.Kind.HELP) chat.messages.any { it.helps && it.details.startsWith("${need.name}, for ") } else need.name in teamFiles(chat)

    /** Gets what [asker] asked for from the other AIs, one after the other. When one cannot make it, the next one tries. */
    private suspend fun gather(needs: List<Crew.Need>, asker: Int) {
        val run = work ?: return
        var last = -1
        for ((i, need) in needs.withIndex()) {
            if (isThere(need, thisChat)) continue
            val able = if (need.kind == Crew.Kind.HELP) STAND_INS - asker else if (need.kind == Crew.Kind.VIDEO) CLIP_MAKERS else PICTURE_MAKERS
            // Pictures of one AI look alike.
            val order = (listOf(need.by, last) + able).filter { it in able }.distinct()
            var skipped = false
            for (engine in order) {
                if (engine in run.noHelp || !canWork(engine)) continue
                beginLive(engine, "${need.name} for ${engines[asker].name}" + if (needs.size > 1) ", ${i + 1} of ${needs.size}" else "", canSkip = true)
                run.problem = ""
                run.skipped = false
                run.mutes = Run.ALL
                val reply = try {
                    if (attachFiles(engine, emptyList())) sendAndWaitForReply(engine, Crew.order(need)) else null
                } finally {
                    run.mutes = 0
                }
                skipped = run.skipped
                if (skipped) break
                if ("limit" in run.problem) atLimit(engine) else if (reply == null) run.noHelp += engine
                val result = reply?.let { resultFor(need, it) } ?: continue
                settings.setTrouble(engine, "")
                addAnswer(result, null, engines[engine].name, "${need.name}, for ${engines[asker].name}\n\n${need.what}", engine, helps = true)
                last = engine
                break
            }
            if (!isThere(need, thisChat)) addStatus(if (skipped) "${need.name} was skipped." else "No AI could make ${need.name}, so the work goes on without it.")
        }
    }

    // ---------------------------------------------------------------- a video that is made scene by scene

    /** The newest page of the video in this chat, finished or not. A page from before the newest plan belongs to another video. */
    private fun filmHere(): String? {
        for (m in thisChat.messages.asReversed()) {
            if (m.isUser || m.isStatus || m.helps) continue
            Film.pageIn(m.text)?.let { return it }
            if (Crew.PLAN_QUESTION in m.text) return null
        }
        return null
    }

    /** A video that was written without the motion kit. */
    private fun pageOfVideo(): String? = thisChat.messages.asReversed().firstNotNullOfOrNull { m ->
        if (m.isUser || m.isStatus || m.helps) null else MarkdownText.parse(m.text).filterIsInstance<MarkdownText.Code>().lastOrNull { "renderAt" in it.body && Preview.kindOf(it) == Preview.Kind.HTML }?.let(Preview::page)
    }

    /** Runs the video behind the chat. With [pictures] it also makes sheets with pictures of the scenes in [only], or of all. */
    private suspend fun screen(page: String, pictures: Boolean, only: Set<String> = emptySet()): Screening.Result? {
        setStepNote("Watching the video")
        val folder = if (pictures) workFile("scenes").also { it.deleteRecursively() } else null
        return try {
            Screening(this, binding.webViewContainer, teamFiles(thisChat)).run(page, folder, only)
        } finally {
            setStepNote("")
        }
    }

    /** For a check: what is wrong as far as the app can tell, with pictures of the scenes. */
    private suspend fun watch(page: String, only: Set<String> = emptySet()): Screening.Result {
        val missing = Film.missing(page).map { "The scene \"${it.name}\", ${it.times}, is missing. It has to be written as the plan has it." }
        val seen = screen(page, pictures = true, only)
        return Screening.Result(missing + (seen?.problems ?: listOf("The page of the video does not run.")), seen?.sheets.orEmpty())
    }

    private fun sheetsOf(seen: Screening.Result?) = seen?.sheets.orEmpty().map { StagedAttachment(Uri.fromFile(it), it.name, "image/jpeg") }

    /**
     * Writes the scenes that are missing, or changes a complete video. Scenes with finished designs come
     * in one message. The others come one by one, and every scene runs once before the next one. The
     * maker corrects what is wrong. [first] makes the message with everything that the AI has to know.
     * Returns null when the AI cannot go on.
     */
    private suspend fun makeFilm(engine: Int, next: String, canSkip: Boolean, first: suspend (more: String) -> String?): String? {
        val run = work ?: return null
        var page = filmHere() ?: return null
        val all = Film.planned(page)
        val todo = Film.missing(page)
        if (todo.isEmpty()) {
            val reply = first("") ?: return null
            val scripts = Film.scriptsIn(reply)
            // An answer without a change can be a question or an explanation.
            return if (scripts.isEmpty()) reply else Film.message(Film.put(page, scripts), Film.wordsOf(reply)) + "\n\n${Crew.END}"
        }
        val start = screen(page, pictures = false)
        // A page that ran before the new scene and does not run with it has a mistake in that scene.
        fun problemsOf(seen: Screening.Result?) = seen?.problems ?: if (start == null) emptyList() else listOf("The page of the video does not run any more with this scene in it.")
        var known = start?.problems.orEmpty().toSet()
        val together = Film.hasDesigns(page)
        if (together) {
            fun begin() = beginLive(engine, (if (todo.size == 1) "The last scene" else "${todo.size} scenes") + if (next.isEmpty()) "" else ". $next", canSkip)
            begin()
            val names = todo.map { it.name }.toSet()
            // Only what was missing, so that a sample that came along changes nothing.
            fun only(reply: String) = Film.scriptsIn(reply).filter { s -> Film.made(s).any { it in names } }
            val scripts = only(first(Film.allOrder(todo)) ?: return null)
            if (scripts.isEmpty() && !run.skipped && diagnoseEngine(engine).rateLimited) {
                run.problem = "message limit"
                return null
            }
            if (scripts.isNotEmpty()) {
                page = Film.put(page, scripts)
                run.keep?.invoke(Film.message(page))
                val problems = if (run.skipped) emptyList() else problemsOf(screen(page, pictures = false)).filter { p -> p !in known && Film.missing(page).isEmpty() }
                if (problems.isNotEmpty()) {
                    begin()
                    val fixed = only(sendAndWaitForReply(engine, Film.repairAll(problems, todo.size)) ?: return null)
                    if (fixed.isNotEmpty()) {
                        val second = Film.put(page, fixed)
                        if (problemsOf(screen(second, pictures = false)).size <= problems.size) page = second
                        run.keep?.invoke(Film.message(page))
                    }
                }
            }
            if (run.skipped || Film.missing(page).isEmpty()) return Film.message(page) + "\n\n${Crew.END}"
            known = screen(page, pictures = false)?.problems.orEmpty().toSet()
        }
        for ((i, scene) in Film.missing(page).withIndex()) {
            val at = all.indexOf(scene) + 1
            fun begin() = beginLive(engine, "Scene $at of ${all.size}" + if (next.isEmpty()) "" else ". $next", canSkip)
            begin()
            var reply = (if (i == 0 && !together) first(Film.firstOrder(scene)) else sendAndWaitForReply(engine, Film.nextOrder(scene, at, at == all.size))) ?: return null
            var scripts = Film.scriptsIn(reply)
            if (scripts.isEmpty() && !run.skipped) {
                if (diagnoseEngine(engine).rateLimited) {
                    run.problem = "message limit"
                    return null
                }
                begin()
                reply = sendAndWaitForReply(engine, Film.again(scene, at)) ?: return null
                scripts = Film.scriptsIn(reply)
            }
            if (scripts.isNotEmpty()) {
                var better = Film.put(page, scripts)
                var problems = if (run.skipped) emptyList() else problemsOf(screen(better, pictures = false))
                val new = problems.filter { it !in known && isAbout(it, scene, all) }
                if (new.isNotEmpty()) {
                    // What is there is good enough to keep, should the correction not come.
                    run.keep?.invoke(Film.message(better))
                    begin()
                    val fixed = Film.scriptsIn(sendAndWaitForReply(engine, Film.repair(scene, at, new)) ?: return null)
                    if (fixed.isNotEmpty()) {
                        val second = Film.put(better, fixed)
                        val left = problemsOf(screen(second, pictures = false))
                        if (left.size <= problems.size) {
                            better = second
                            problems = left
                        }
                    }
                }
                page = better
                known = problems.toSet()
                run.keep?.invoke(Film.message(page))
            }
            if (run.skipped) break
        }
        return Film.message(page) + "\n\n${Crew.END}"
    }

    /** Later scenes are not there yet, so what the kit says about the gap after this one is no mistake. */
    private fun isAbout(problem: String, scene: Film.Scene, all: List<Film.Scene>) =
        if (problem.startsWith("Scene ")) problem.startsWith("Scene ${scene.name}:") || problem.startsWith("Scene ${scene.name} ") else !problem.startsWith("Nothing is shown") || all.last() == scene

    /** The ZIP of an answer was made before the pictures were there. */
    private suspend fun packAgain() {
        val at = thisChat.messages.indexOfLast { it.engine >= 0 && !it.helps && !it.isUser && !it.isStatus }
        val old = thisChat.messages.getOrNull(at)?.takeIf { it.zipFile != null } ?: return
        val files = teamFiles(thisChat)
        val zip = withContext(Dispatchers.IO) { ZipPackager.packageResponseToZip(this@MainActivity, old.text, thisChat.title, files) } ?: return
        val saved = settings.autoSaveZip && withContext(Dispatchers.IO) { ZipPackager.saveToDownloads(this@MainActivity, zip.file) }
        val now = old.copy(zipFile = zip.file, zipFileCount = zip.fileCount, zipSaved = saved)
        val place = thisChat.messages.indexOfFirst { it.id == old.id }
        if (place < 0) return
        thisChat.messages[place] = now
        saveSessions()
        val row = chatMessages.indexOfFirst { it.id == old.id }
        if (thisChat !== currentSession || row < 0) return
        chatMessages[row] = now
        chatAdapter.notifyItemChanged(row)
    }

    private fun answerTo(needs: List<Crew.Need>) = buildString {
        val (there, missing) = needs.partition { isThere(it, thisChat) }
        val (words, files) = there.partition { it.kind == Crew.Kind.HELP }
        append("LimeAI asked the other AIs for you.")
        if (files.isNotEmpty()) append(" These files are attached: ").append(files.joinToString(", ") { it.name }).append(".")
        for (n in words) thisChat.messages.lastOrNull { it.helps && it.details.startsWith("${n.name}, for ") }?.let {
            append("\n\n### ${n.name}, answered by ${engines[it.engine].name}\n").append(MarkdownText.readable(it.text))
        }
        if (missing.isNotEmpty()) append("\n\nNobody could make this, so do without it: ").append(missing.joinToString(", ") { it.name }).append(".")
        append("\n\nNow finish your part and send the whole result, in the language of the user.").append(Crew.HOW_TO_END)
    }

    /** True while the plan of the team waits for the user. */
    private fun planWaits() = thisChat.messages.lastOrNull { !it.isStatus }?.let { !it.isUser && Crew.PLAN_QUESTION in it.text } == true

    /**
     * The user says in the chat which AI does what, and that order stays for the chat. Without
     * any such words one AI answers. A check that finds mistakes sends the work back to its maker.
     */
    // ---- Recaps: the PC cuts the video, the AIs look, write and speak

    /** What a message of a team chat does when it is about a recap, or null when it is not. */
    private fun recapTurn(prompt: String, files: List<StagedAttachment>): (suspend () -> List<String>?)? {
        val link = Recap.linkIn(prompt)
        val video = files.firstOrNull { it.mimeType.startsWith("video/") }
        if ((link != null || video != null) && Recap.wanted(prompt)) return suspend { startRecap(prompt, link, video) }
        if (link != null || files.isNotEmpty()) return null
        val saved = Recap.Saved.of(filesDir, thisChat.id)
        val shown = if (saved == null) Recap.shown(thisChat.messages.toList()) ?: return null else null
        val count = saved?.parts?.length() ?: shown!!.parts.length()
        val missing = saved?.missing ?: shown!!.missing
        val wish = saved?.wish ?: shown!!.wish
        fun make(numbers: List<Int>, wish: String): suspend () -> List<String>? = { recapWork { pc -> makeParts(pc, saved ?: takeUp(pc, shown!!), numbers, wish) } }
        val redo = Recap.redo(prompt)?.takeIf { it in 1..count }
        return when {
            redo != null -> make(listOf(redo), "$wish\nAbout this part: $prompt")
            !Recap.goesOn(prompt) -> null
            missing.isNotEmpty() -> make(missing, wish)
            // Not a word for the AIs: they would be given every video.
            thisChat.messages.lastOrNull { !it.isUser && !it.isStatus }?.details == "Recap" -> suspend {
                addStatus("All parts are made. For one of them once more, write \"part 2 again\".")
                emptyList<String>()
            }
            else -> null
        }
    }

    /** The app has lost its notes about a recap. The chat still lists the parts, and the PC still has the video. */
    private suspend fun takeUp(pc: PcLink, shown: Recap.Shown): Recap.Saved {
        setStepNote("Looking for the video on your PC")
        val sizes = withContext(Dispatchers.IO) { shown.videos.mapNotNull { Videos.file(this@MainActivity, it)?.length() }.toSet() }
        val job = Recap.jobFor(shown, onPc { pc.call("GET", "/jobs") }.getJSONArray("jobs"), sizes)
            ?: throw PcLink.Trouble("Your PC does not have this video any more. Send the link again.")
        val seconds = onPc { pc.call("GET", "/jobs/$job") }.getDouble("duration")
        return Recap.Saved.create(filesDir, thisChat.id, job, shown.wish, seconds, shown.captions, shown.parts, emptyList()).also { it.takenUp(shown.done) }
    }

    /** Gemini looks at piece [i] of the video. Its notes, or null when it did not answer. */
    private suspend fun lookAt(pc: PcLink, job: String, look: JSONObject, i: Int, about: String): String? {
        val srt = look.optString("subtitles").takeIf { it.isNotEmpty() && it != "null" }?.let { name ->
            val file = workFile("pc-$name")
            onPc { pc.download("/jobs/$job/look/$name", file); file.readText() }
        }.orEmpty()
        val chunks = look.getJSONArray("chunks")
        val chunk = chunks.getJSONObject(i)
        val pictures = chunk.getJSONArray("pictures")
        val names = (0 until pictures.length()).map { pictures.getString(it) } + listOfNotNull(chunk.optString("sound").takeIf { it.isNotEmpty() && it != "null" })
        val start = chunk.getDouble("start")
        val end = chunk.getDouble("end")
        beginLive(EngineConfigStore.IDX_GEMINI, "Claude plans the parts")
        setStepNote(about)
        val got = names.map { name ->
            val file = workFile("$job-$name")
            onPc { pc.download("/jobs/$job/look/$name", file) }
            StagedAttachment(Uri.fromFile(file), name, if (name.endsWith(".jpg")) "image/jpeg" else "audio/mp4")
        }
        val ask = Recap.look(i + 1, chunks.length(), start, end, names.any { it.endsWith(".m4a") }, Recap.subtitles(srt, start, end))
        return getDone(EngineConfigStore.IDX_GEMINI, "Recap", "Claude plans the parts", false) { engine, _, _ ->
            setStepNote(about)
            if (attachFiles(engine, got)) sendAndWaitForReply(engine, ask) else null
        }?.text
    }

    /** A recap that was taken up again has no notes. The AIs look at the stretch of part [n] before its script is written. */
    private suspend fun seeAgain(pc: PcLink, saved: Recap.Saved, n: Int, about: String): Boolean {
        val looked = saved.looked ?: return true
        val part = saved.parts.getJSONObject(n - 1)
        val look = onPc { pc.call("GET", "/jobs/${saved.job}") }
        val chunks = look.getJSONArray("chunks")
        for (i in 0 until chunks.length()) {
            val chunk = chunks.getJSONObject(i)
            if (i in looked || chunk.getDouble("end") <= part.optDouble("from") || chunk.getDouble("start") >= part.optDouble("to")) continue
            saved.saw(i, lookAt(pc, saved.job, look, i, "${about}Looking at this stretch again") ?: return false)
        }
        return true
    }

    private suspend fun <T> onPc(work: () -> T): T = withContext(Dispatchers.IO) { work() }

    /** Runs [work] with a PC that is paired, ready and new enough, and says what went wrong with it. */
    private suspend fun recapWork(work: suspend (PcLink) -> List<String>): List<String>? {
        val pc = PcLink(this)
        if (!pc.isPaired) {
            addStatus("To cut videos, connect your PC first: Settings, then My PC.")
            return emptyList()
        }
        try {
            beginLive(EngineConfigStore.IDX_GEMINI)
            setStepNote("Asking your PC")
            readyPc(pc)
            onPc { pc.call("POST", "/settings", JSONObject().put("voice_speed", pc.speed.toString())) }
            return work(pc)
        } catch (e: PcLink.Trouble) {
            addStatus(e.message.orEmpty())
        } catch (e: java.io.IOException) {
            addStatus("The connection to the PC broke: ${e.message}")
        } catch (_: org.json.JSONException) {
            addStatus("The PC sent something that this app does not understand. Is the program on the PC the newest one?")
        }
        return null
    }

    /** The program on the PC keeps up with the app: it is told to take its own newer version. */
    private suspend fun readyPc(pc: PcLink) {
        var status = onPc { pc.status() }
        if (status.optInt("version") < PcLink.NEEDED) {
            setStepNote("Updating the program on your PC")
            val old = "The program on your PC is old. Download LimeAI-PC.zip again, copy its files into the same folder, " +
                "close the black window and run Setup.bat once. From then on it updates itself."
            try {
                onPc { pc.call("POST", "/update") }
            } catch (_: PcLink.Trouble) {
                throw PcLink.Trouble(old)
            }
            var tries = 0
            while (status.optInt("version") < PcLink.NEEDED) {
                if (++tries > 30) throw PcLink.Trouble(old)
                delay(2000)
                status = runCatching { onPc { pc.status() } }.getOrDefault(status)
            }
        }
        if (!status.optBoolean("ready")) throw PcLink.Trouble("The video tools are missing on the PC. Run Setup.bat there once more.")
    }

    /** Shows what the PC does until its work is in the state [done]. The stop button stops the PC too. */
    private suspend fun watchPc(pc: PcLink, job: String, done: String, about: String = ""): JSONObject {
        var lost = 0
        try {
            while (true) {
                val view = try {
                    onPc { pc.call("GET", "/jobs/$job") }.also { lost = 0 }
                } catch (e: PcLink.Trouble) {
                    // The WiFi is gone for a moment now and then.
                    if (++lost > 20) throw e
                    null
                }
                when (view?.optString("state")) {
                    done -> return view
                    "error", "stopped" -> throw PcLink.Trouble(view.optString("message"))
                }
                if (view != null) setStepNote("${about}PC: ${view.optString("message")}" + view.optInt("progress").let { if (it in 1..99) " ($it%)" else "" })
                delay(2000)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { runCatching { pc.call("POST", "/jobs/$job/stop") } }
            throw e
        }
    }

    /** The PC gets the video, Gemini looks at it piece by piece, Claude plans the parts, and they are made. */
    private suspend fun startRecap(prompt: String, link: String?, video: StagedAttachment?): List<String>? = recapWork { pc ->
        // "continue" from now on means this video. The same link once more keeps the old list until the new one is made.
        val before = Recap.Saved.of(filesDir, thisChat.id)
        if (before != null && (link == null || Recap.linkIn(before.wish) != link)) Recap.Saved.forget(filesDir, thisChat.id)
        val job = if (link != null) onPc { pc.call("POST", "/jobs", JSONObject().put("url", link)) }.getString("id") else {
            setStepNote("Sending the video to your PC")
            sendToPc(pc, video!!)
        }
        val look = watchPc(pc, job, "ready")
        val seconds = look.getDouble("duration")
        val pieces = look.getJSONArray("chunks").length()
        val moments = mutableListOf<String>()
        for (i in 0 until pieces) moments += lookAt(pc, job, look, i, "Watching the video, ${i + 1} of $pieces") ?: return@recapWork emptyList()

        val parts = askForRecap(Recap.outline(prompt, seconds, moments), "Planning the parts", Recap::outlineIn) ?: return@recapWork emptyList()
        val captions = !Recap.burned(moments)
        val saved = Recap.Saved.create(filesDir, thisChat.id, job, prompt, seconds, captions, parts.first, moments)
        val list = (0 until saved.parts.length()).joinToString("\n") { i ->
            val part = saved.parts.getJSONObject(i)
            "${i + 1}. ${part.optString("title")} (${Recap.time(part.optDouble("from"))} to ${Recap.time(part.optDouble("to"))})"
        }
        val count = saved.parts.length()
        val intro = (if (count == 1) "**Making 1 video**" else "**Making $count videos.** They arrive one by one. If it stops, write \"continue\".") +
            "\n\n$list" + if (captions) "" else "\n\nThe video has English subtitles of its own, so none are added."
        addAnswer(intro, null, parts.second.who, "Recap", parts.second.engine)
        listOf(intro) + makeParts(pc, saved, saved.missing, prompt)
    }

    /** Asks Claude, or whoever stands in, until [read] finds what is wanted in the answer. */
    private suspend fun <T> askForRecap(ask: Recap.Ask, about: String, read: (String) -> T?): Pair<T, Done>? {
        val notes = ask.notes.takeIf { it.isNotEmpty() }?.let { text ->
            val file = workFile("moments.txt").apply { writeText(text) }
            StagedAttachment(Uri.fromFile(file), "moments.txt", "text/plain")
        }
        beginLive(EngineConfigStore.IDX_CLAUDE)
        val done = getDone(EngineConfigStore.IDX_CLAUDE, "Recap", "", false) { engine, goOn, _ ->
            setStepNote(about)
            if (notes == null || goOn.isNotEmpty() || attachFiles(engine, listOf(notes))) sendAndWaitForReply(engine, ask.text + goOn) else null
        } ?: return null
        read(done.text)?.let { return it to done }
        beginLive(done.engine)
        val again = sendAndWaitForReply(done.engine, Recap.repair("there is no complete json code block in the answer")) ?: return null
        read(again)?.let { return it to done }
        val retry = if (Recap.Saved.of(filesDir, thisChat.id) != null) "Write \"continue\" to try again." else "Send the link again to try once more."
        addStatus("The answer had no complete script. $retry")
        return null
    }

    private suspend fun sendToPc(pc: PcLink, video: StagedAttachment): String {
        val copy = workFile("upload-" + video.name)
        try {
            onPc {
                contentResolver.openInputStream(video.uri)?.use { from -> copy.outputStream().use { from.copyTo(it) } }
                    ?: throw PcLink.Trouble("The video could not be read.")
            }
            val name = if (video.name.substringAfterLast('.', "").lowercase() in setOf("mp4", "mkv", "mov", "webm", "m4v", "avi")) video.name else video.name + ".mp4"
            val job = onPc { pc.call("POST", "/jobs", JSONObject().put("upload", name)) }.getString("id")
            onPc { pc.upload("/jobs/$job/source", copy.length()) { copy.inputStream() } }
            return job
        } finally {
            copy.delete()
        }
    }

    /** One part after the other: its script, then the PC cuts it, and it comes into the chat and onto the phone. */
    private suspend fun makeParts(pc: PcLink, saved: Recap.Saved, numbers: List<Int>, wish: String): List<String> {
        val count = saved.parts.length()
        val made = mutableListOf<String>()
        for (n in numbers) {
            val about = if (count > 1) "Part $n of $count. " else ""
            if (!seeAgain(pc, saved, n, about)) break
            val script = askForRecap(Recap.script(wish, saved.parts, n, saved.moments, saved.seconds, pc.speed), "${about}Writing the script", Recap::planIn) ?: break
            val engine = script.second.engine
            var plan = script.first
            val limits = Recap.limits(saved.seconds, pc.speed)
            // Twice at most. A script that is still not quite right does not stop the video.
            for (attempt in 1..2) {
                val problem = Recap.complaint(plan, limits) ?: break
                beginLive(engine)
                setStepNote("${about}Asking for a better script")
                val better = sendAndWaitForReply(engine, Recap.repair(problem))?.let(Recap::planIn)
                    ?.takeIf { Recap.badness(it, limits) < Recap.badness(plan, limits) } ?: break
                plan = better
            }
            beginLive(engine)
            setStepNote("${about}Giving the script to your PC")
            suspend fun render(plan: JSONObject) {
                val part = plan.getJSONArray("parts").getJSONObject(0).put("number", n)
                val order = JSONObject().put("captions", saved.captions).put("parts", org.json.JSONArray().put(part))
                onPc { pc.call("POST", "/jobs/${saved.job}/render", JSONObject().put("plan", order)) }
            }
            try {
                render(plan)
            } catch (e: PcLink.Trouble) {
                // The AI can correct times that lie outside of the video. Nothing else is its business.
                if (!Regex("\\b(plan|line|part)\\b", RegexOption.IGNORE_CASE).containsMatchIn(e.message.orEmpty())) throw e
                beginLive(engine)
                val better = sendAndWaitForReply(engine, Recap.repair(e.message.orEmpty()))?.let(Recap::planIn) ?: throw e
                render(better)
            }
            val view = watchPc(pc, saved.job, "done", about)
            val out = view.getJSONArray("outputs").getJSONObject(0)
            setStepNote("${about}Bringing the video to the phone")
            val id = Videos.newId()
            val file = onPc { pc.read("/jobs/${saved.job}/out/${out.getString("name")}") { input, length -> Videos.save(this, id, input, length) } }
                ?: throw PcLink.Trouble("A video did not arrive whole. Write \"continue\" to try again.")
            val onPhone = withContext(Dispatchers.IO) { Videos.saveToGallery(this@MainActivity, file) } != null
            val length = out.optDouble("seconds").toInt()
            val title = out.optString("title").ifEmpty { saved.parts.getJSONObject(n - 1).optString("title") }
            val head = "**Part $n of $count: $title** (${length / 60}:${String.format(java.util.Locale.US, "%02d", length % 60)})"
            val notes = view.optJSONArray("notes")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            val where = if (onPhone) "Saved on your phone in Movies/LimeAI." else "Tap the video to save it."
            val post = Posts.of(filesDir, id, if (count > 1) "Part $n of $count: $title" else title, saved.parts.getJSONObject(n - 1).optString("story"))
            val written = plan.getJSONArray("parts").getJSONObject(0)
            post.caption = written.optString("caption").trim().take(600).takeIf(Publish::english).orEmpty()
            post.tags = Publish.tags(written.opt("tags"))
            Posts.save(filesDir, post)
            val text = (listOfNotNull(head, "![video-$n](vid:$id)", "ID **${post.id}**", post.text.ifBlank { null }, where) + notes).joinToString("\n\n")
            addAnswer(text, null, "Your PC", "Recap")
            saved.made(n)
            made += text
            if (n != numbers.last()) tell("Part $n of $count is ready", title)
        }
        // After the videos, so that they never wait for a picture. Parts from before that have none get theirs too.
        if (made.size == numbers.size) {
            val here = thisChat.messages.filter { !it.isUser }.flatMap { Posts.videosIn(it.text) }.map { it.first }.toSet()
            made += makeThumbs(Posts.all(filesDir).filter { it.video in here && videoKept(it.video) && !hasThumb(it) }, "", "Recap")
        }
        return made
    }

    private fun showPc() {
        val pc = PcLink(this)
        if (!pc.isPaired) return connectPc()
        MaterialAlertDialogBuilder(this)
            .setTitle(pc.name.ifEmpty { "My PC" })
            .setItems(arrayOf("Voice speed: ${pc.speed}x", "Set the voice key (Gemini)", "Connect again", "Disconnect")) { _, which ->
                when (which - 1) {
                    -1 -> chooseSpeed(pc)
                    0 -> askForText("Gemini API key", "", "From aistudio.google.com. It is kept on your PC") { key ->
                        if (key.isNotEmpty()) tellPc("Voice key saved on the PC") { pc.call("POST", "/settings", JSONObject().put("gemini_key", key)) }
                    }
                    1 -> connectPc()
                    else -> {
                        pc.forget()
                        renderSettings()
                    }
                }
            }
            .show()
    }

    private fun chooseSpeed(pc: PcLink) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Voice speed of recaps")
            .setSingleChoiceItems(PcLink.SPEEDS.map { "${it}x" }.toTypedArray(), PcLink.SPEEDS.indexOf(pc.speed)) { dialog, which ->
                // The PC is told when the next video is made.
                pc.speed = PcLink.SPEEDS[which]
                dialog.dismiss()
            }
            .show()
    }

    private fun connectPc() {
        askForText("Address of your PC", "", "For example 192.168.0.5") { address ->
            if (address.isEmpty()) return@askForText
            askForText("Code from the PC", "", "Six digits") { code -> tellPc("Your PC is connected") { PcLink(this).pair(address, code) } }
        }
    }

    private fun tellPc(done: String, work: () -> Any) {
        mainScope.launch {
            val said = try {
                onPc(work)
                done
            } catch (e: java.io.IOException) {
                (e as? PcLink.Trouble)?.message ?: "The PC cannot be reached. Is the LimeAI PC window open?"
            }
            toast(said)
            renderSettings()
        }
    }

    private suspend fun runTeam(userPrompt: String, files: List<StagedAttachment>, github: GitHubContext?): List<String>? {
        val said = TeamOrder.read(userPrompt)
        val newVideo = Crew.wantsMotionVideo(userPrompt)
        // The user sees the plan of a video before the work goes on.
        val ordered = if (newVideo && said.steps.size > 1 && Crew.isPlan(said.steps[0].part)) listOf(said.steps[0].copy(shows = true)) + said.steps.drop(1) else said.steps
        if ((ordered.size > 1 || said.only || said.justRule) && TeamOrder.decode(thisChat.team) != ordered) {
            thisChat.team = TeamOrder.encode(ordered)
            val order = ordered.joinToString(", then ") { engines[it.engine].name }
            addStatus("This chat now works in this order: $order. Say it differently at any time to change it.")
        }
        if (said.justRule) return emptyList()
        if (ordered.isEmpty() && newVideo && thisChat.team.isEmpty()) {
            val team = settings.teams.firstOrNull { Crew.isVideoTeam(it.steps) } ?: Team.READY[0]
            thisChat.team = TeamOrder.encode(team.steps)
            addStatus("${team.name}: ${team.order(engines.map { it.name })}. Say who does what at any time to change it.")
        }
        val plan = ordered.ifEmpty { TeamOrder.decode(thisChat.team) }.ifEmpty { listOf(TeamOrder.Step(EngineConfigStore.IDX_GEMINI)) }

        /** The step that a message came from. Another AI may have stood in for it. */
        fun stepOf(m: ChatMessage) = plan.indexOfFirst { it.engine == m.engine && it.part == m.details }.takeIf { it >= 0 }
            ?: plan.indexOfFirst { it.part.isNotEmpty() && it.part == m.details }.takeIf { it >= 0 } ?: plan.indexOfFirst { it.engine == m.engine }

        val answers = mutableListOf<String>()
        val current = thisChat.messages.indexOfLast { it.isUser }
        val before = partsOf(thisChat.messages.take(maxOf(0, current)))
        val last = before.lastOrNull()
        val again = partsOf(thisChat.messages.drop(maxOf(0, current))).isNotEmpty()
        val open = partsOf(thisChat.messages).lastOrNull()?.takeIf { ordered.isEmpty() && it.summary.endsWith(UNFINISHED) && (again || Crew.isYes(userPrompt)) && stepOf(it) >= 0 }
        val shown = last?.takeIf { ordered.isEmpty() && Crew.PLAN_QUESTION in it.text }
        val unchecked = ordered.isEmpty() && last != null && stepOf(last).let { it >= 0 && !plan[it].checks && plan.getOrNull(it + 1)?.checks == true }
        val agreed = shown?.takeIf { open == null && Crew.isYes(userPrompt) }
        val first = when {
            ordered.isNotEmpty() -> 0
            open != null -> stepOf(open)
            agreed != null -> minOf(stepOf(agreed) + 1, plan.lastIndex)
            // An AI that asked something back gets this message, and the order goes on from there.
            last != null && ASK in last.text -> maxOf(0, stepOf(last))
            // The work is done, only the check of it is missing.
            unchecked && (Crew.isYes(userPrompt) || onlyNames(userPrompt, plan[stepOf(last!!) + 1].engine)) -> stepOf(last) + 1
            // A change to something that exists needs no new plan.
            plan[0].shows && !newVideo && before.any { stepOf(it) > 0 } -> 1
            else -> 0
        }
        var maker = partsOf(thisChat.messages).lastOrNull { m -> stepOf(m).let { it in 0 until first && !plan[it].checks } }?.engine
            ?: plan.take(first).lastOrNull { !it.checks }?.engine ?: -1
        agreed?.let { gather(Crew.needsIn(it.text), it.engine) }
        for ((at, step) in plan.withIndex()) {
            if (at < first) continue
            beginLive(step.engine, whoIsNext(plan, at), canSkip = at < plan.lastIndex)
            val asked = at == first && open == null && agreed == null && canWork(step.engine) && pageAsks(step.engine)
            val filming = !asked && !step.checks && at > 0 && isVideo(plan) && filmHere() != null
            val seen = if (step.checks && isVideo(plan)) (filmHere() ?: pageOfVideo())?.let { watch(it) } else null
            val done = getDone(step.engine, step.part, whoIsNext(plan, at), at < plan.lastIndex, if (step.checks) maker else -1, open.takeIf { at == first }, pieces = filming) { engine, goOn, own ->
                if (filming) return@getDone makeFilm(engine, whoIsNext(plan, at), at < plan.lastIndex) { more ->
                    val news = projectNews(engine)
                    val passed = filesFor(engine, checks = false)
                    if (!attachFiles(engine, news.files + passed + files, github?.project)) return@makeFilm null
                    sendAndWaitForReply(engine, partRequest(plan, at, engine, userPrompt + news.note, maker, github, passed, more))?.also { projectSeenBy(engine) }
                }
                if (own) return@getDone goOnWithOwn(engine, goOn)
                // It may have answered after all, when the app had given up.
                if (step.checks && at == first && engine == step.engine && !asked) lateAnswer(engine)?.let { return@getDone it }
                val answering = asked && engine == step.engine
                val news = if (answering) ProjectNews() else projectNews(engine)
                val passed = if (answering) emptyList() else filesFor(engine, step.checks) + sheetsOf(seen)
                if (!attachFiles(engine, news.files + passed + files, github?.project.takeUnless { answering }, prepare = !answering)) return@getDone null
                val request = if (answering) userPrompt else partRequest(plan, at, engine, userPrompt + news.note, maker, github, passed, (seen?.let { Film.seen(it.problems, it.sheets.size) }.orEmpty()) + goOn)
                val reply = sendAndWaitForReply(engine, request) ?: return@getDone null
                if (!answering) projectSeenBy(engine)
                if (engine != EngineConfigStore.IDX_GEMINI) return@getDone reply
                // The saved answer comes without the mark for its end.
                withGeminiButtons(request, reply).let { if (Crew.isWhole(reply) && !Crew.isWhole(it)) "$it\n${Crew.END}" else it }
            }
            if (done == null) {
                // A check that did not happen does not make the work before it worthless.
                if (step.checks) {
                    addStatus("Everything is ready, only the check by ${engines[step.engine].name} is missing. Write \"go on\", and it gets another try.")
                    continue
                }
                return answers.ifEmpty { null }
            }
            var text = Crew.tagged(done.text)
            var engine = done.engine
            // An AI can copy the number of an earlier video in this chat.
            if (isVideo(plan) && !step.checks && Film.pageIn(text) != null && (!Film.isNumbered(text) || at == 0 && filmHere()?.let { Film.missing(it).isEmpty() } == true)) text = Film.numbered(text, settings.nextFilm())
            answers += text
            val waits = step.shows && at < plan.lastIndex && ASK !in text
            addPart(engine, text.replace(NEEDS_FIX_AT_START, "") + if (waits) Crew.PLAN_CARD else "", step.part, done.who)
            if (waits || ASK in text) return answers

            var asks = 0
            while (true) {
                val needs = Crew.needsIn(text)
                if (needs.isEmpty() || asks++ >= MAX_ASKS) break
                gather(needs, engine)
                val code = MarkdownText.parse(text).filterIsInstance<MarkdownText.Code>()
                if (needs.none { it.kind == Crew.Kind.HELP }) {
                    // The code already has the names of the pictures in it, so nothing is left to do.
                    if (needs.all { n -> code.any { n.name in it.body } }) {
                        packAgain()
                        break
                    }
                    if (plan.getOrNull(at + 1)?.checks == false) break
                }
                val knows = engine
                val more = getDone(engine, step.part, whoIsNext(plan, at), at < plan.lastIndex) { who, goOn, own ->
                    if (own || who != knows) return@getDone tellAbout(who, knows, answerTo(needs) + "\n[Help-${at + 1}-$asks]", goOn, own)
                    val got = needs.mapNotNull { n -> teamFiles(thisChat)[n.name]?.let { StagedAttachment(Uri.fromFile(it), n.name, Files.typeOf(n.name)) } }
                    if (attachFiles(who, got)) sendAndWaitForReply(who, answerTo(needs) + "\n[Help-${at + 1}-$asks]") else null
                } ?: break
                text = Crew.tagged(more.text)
                engine = more.engine
                answers += text
                addPart(engine, text.replace(NEEDS_FIX_AT_START, ""), step.part, more.who)
                if (ASK in text) return answers
            }

            if (!step.checks || maker < 0) {
                maker = engine
                continue
            }
            var verdict = text
            var round = 2
            while (needsFix(verdict) && round <= MAX_ROUNDS) {
                val name = engines[engine].name
                val makerNow = maker
                val film = if (isVideo(plan)) filmHere() else null
                val fixed = getDone(maker, "", "Fixing, round $round. $name checks it again afterwards.", canSkip = true, avoid = engine) { who, goOn, own ->
                    tellAbout(
                        who, makerNow,
                        "$name checked ${if (who == makerNow) "your work" else "the work"} and found this:\n\n${MarkdownText.readable(verdict)}\n\n" +
                            (if (film != null) Film.FIX else "Fix every point and send the finished work again. Send every changed file in full, in the same form as before. ") + "Answer in the language of the user.${Crew.HOW_TO_END}\n[Fix-Round-$round]", goOn, own
                    )
                } ?: break
                maker = fixed.engine
                val scripts = if (film == null) emptyList() else Film.scriptsIn(fixed.text)
                val work = if (film == null || scripts.isEmpty()) Crew.tagged(fixed.text) else Film.message(Film.put(film, scripts), Film.wordsOf(fixed.text))
                answers += work
                addPart(maker, work, "Round $round, after the check by $name", fixed.who)
                val needs = Crew.needsIn(work)
                if (needs.isNotEmpty()) {
                    gather(needs, maker)
                    packAgain()
                }
                val changed = scripts.flatMap(Film::made).toSet()
                val now = if (isVideo(plan)) (filmHere() ?: pageOfVideo())?.let { watch(it, changed) } else null
                val report = now?.let { Film.seen(it.problems, it.sheets.size) }.orEmpty() + if (changed.isEmpty() || now?.sheets.isNullOrEmpty()) "" else " They show the scenes that were changed: ${changed.joinToString(", ")}."
                // The rest of a long page is as it was.
                // The pictures show it better than the code, and a long text is hard on the page of the site.
                val news = when {
                    scripts.isEmpty() -> MarkdownText.readable(work)
                    !now?.sheets.isNullOrEmpty() -> Film.wordsOf(fixed.text)
                    else -> scripts.joinToString("\n\n") { "```js\n$it\n```" }
                }
                val checker = engine
                val makerName = engines[maker].name
                val checked = getDone(checker, "", whoIsNext(plan, at), canSkip = true, avoid = maker) { who, goOn, own ->
                    tellAbout(
                        who, checker,
                        "$makerName fixed its work. Look at it again. If something still has to be fixed, start your answer with $NEEDS_FIX and list it. " +
                            "If all is well, leave that word out and tell the user your result, in the language of the user.\n\n$news$report\n${Crew.HOW_TO_END}\n[Check-Round-$round]", goOn, own, sheetsOf(now)
                    )
                } ?: break
                verdict = Crew.tagged(checked.text)
                engine = checked.engine
                answers += verdict
                addPart(engine, verdict.replace(NEEDS_FIX_AT_START, ""), "Round $round", checked.who)
                round++
            }
        }
        return answers
    }

    private suspend fun runSingle(userPrompt: String, files: List<StagedAttachment>, github: GitHubContext?): List<String>? {
        val engine = work?.engine?.takeIf { it >= 0 } ?: thisChat.mode
        beginLive(engine)
        val answering = pageAsks(engine)
        val news = if (answering) ProjectNews() else projectNews(engine)
        if (!attachFiles(engine, news.files + files, github?.project.takeUnless { answering }, prepare = !answering)) return null
        // An answer to the page's own question goes there word for word.
        val request = if (answering) userPrompt else userPrompt + news.note + github?.note.orEmpty()
        var reply = sendAndWaitForReply(engine, request) ?: return null
        if (!answering) projectSeenBy(engine)
        if (engine == EngineConfigStore.IDX_GEMINI) reply = withGeminiButtons(request, reply)
        addPart(engine, reply, "")
        return listOf(reply)
    }

    private suspend fun addAnswer(text: String, zip: ZipPackager.PackagedZip?, summary: String, details: String, engine: Int = -1, helps: Boolean = false) {
        mainScope.launch { tidyStorage() }
        val thought = live?.takeIf { it.engine == engine }
        val saved = zip != null && settings.autoSaveZip &&
            withContext(Dispatchers.IO) { ZipPackager.saveToDownloads(this@MainActivity, zip.file) }
        addMessage(
            ChatMessage(
                isUser = false,
                senderLabel = "Answer",
                text = Posts.numbered(filesDir, text),
                zipFile = zip?.file,
                zipFileCount = zip?.fileCount ?: 0,
                zipSaved = saved,
                summary = summary,
                details = details,
                engine = engine,
                steps = thought?.steps.orEmpty(),
                heading = thought?.heading.orEmpty(),
                helps = helps
            )
        )
        accountListOld = true
    }

    /** The page waits for an answer to a question that it showed after its last answer. */
    private suspend fun pageAsks(engine: Int): Boolean {
        val compared = work?.group?.let { it != 0L } == true
        val last = thisChat.messages.lastOrNull { !it.isUser && !it.isStatus && (!compared || it.engine == engine) } ?: return false
        if (ASK !in last.text || last.engine != engine) return false
        return claim(engine).web?.let { readSnapshot(it, engine, "") }?.ask.orEmpty().isNotEmpty()
    }

    /** Gets the page ready for the message. Returns false, and says why in the chat, when that is not possible. */
    private suspend fun attachFiles(engine: Int, files: List<StagedAttachment>, project: File? = null, prepare: Boolean = true): Boolean {
        readyPage(engine) ?: return false
        // Before the files, because changing the mode afterwards could drop them.
        if (engine == EngineConfigStore.IDX_GEMINI && prepare) prepareGemini()
        if (files.isEmpty() && project == null) return true
        setStepNote(if (files.size + (if (project == null) 0 else 1) == 1) "Attaching a file" else "Attaching files")
        page(engine)?.hasFiles = true
        project?.let { injectLocalFileIntoWebView(engine, it, "text/plain") }
        if (files.isNotEmpty() && project != null) delay(1500)
        if (files.isNotEmpty()) injectFilesIntoWebView(engine, files)
        delay(1500)
        setStepNote("")
        return true
    }

    /** Chooses the preferred model and "Task" on the Gemini page. The message is sent only after this. */
    private suspend fun prepareGemini() {
        val wv = web(EngineConfigStore.IDX_GEMINI) ?: return
        val wanted = settings.geminiModel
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
        val wv = web(EngineConfigStore.IDX_GEMINI) ?: return answer
        if (ASK in answer) return answer
        val id = chatIdIn(EngineConfigStore.IDX_GEMINI, wv.url.orEmpty()) ?: return answer
        repeat(12) {
            val o = evalJson(wv, JsOrchestratorEngine.buildRequestGeminiHistoryJs(id))
            when (o?.optString("state")) {
                "OK" -> {
                    // Only the answer to this very message counts, not an older one.
                    val messages = parseMessages(EngineConfigStore.IDX_GEMINI, o)
                    val asked = messages.lastOrNull { it.isUser }?.text.orEmpty().filterNot { it.isWhitespace() }
                    val same = asked.take(60) == prompt.filterNot { it.isWhitespace() }.take(60)
                    val saved = messages.lastOrNull()?.takeIf { same && !it.isUser }?.text ?: return answer
                    // Only the page knows the names of the apps that were made.
                    return if (MarkdownText.hasTags(MarkdownText.withoutApps(saved))) MarkdownText.withApps(MarkdownText.withPictures(saved, answer), answer) else answer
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

    /**
     * What the page shows. [asked] is how often the message stands there, [after] tells that the
     * text comes after it, and [guessed] that the page has no known mark for answers.
     */
    private data class ResponseSnapshot(
        val count: Int = 0, val text: String = "", val streaming: Boolean = false, val next: List<String> = emptyList(),
        val asked: Int = 0, val after: Boolean = false, val guessed: Boolean = false,
        val activity: List<String> = emptyList(), val ask: String = "",
        /** WAIT or FAILED while the page has not got the message sent. */
        val unsent: String = ""
    )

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
        val o = web(engine)?.let { evalJson(it, JsOrchestratorEngine.buildDiagnosePageJs()) }
            ?: return PageDiagnosis()
        return PageDiagnosis(
            hasInput = o.optBoolean("hasInput"),
            hasCaptcha = o.optBoolean("hasCaptcha"),
            needsLogin = o.optBoolean("needsLogin"),
            guest = o.optBoolean("guest"),
            rateLimited = o.optBoolean("rateLimited")
        )
    }

    private suspend fun readSnapshot(wv: WebView, engine: Int, anchor: String, seenBefore: Int = LAST_PLACE): ResponseSnapshot {
        val o = evalJson(wv, JsOrchestratorEngine.buildReadLatestResponseJs(engine, anchor, seenBefore)) ?: return ResponseSnapshot()
        fun list(key: String) = o.optJSONArray(key).let { l -> (0 until (l?.length() ?: 0)).map { l!!.optString(it) } }
        return ResponseSnapshot(
            o.optInt("count"), o.optString("text"), o.optBoolean("streaming"), list("next"),
            o.optInt("asked"), o.optBoolean("after"), o.optBoolean("guessed"), list("activity"), o.optString("ask"), o.optString("unsent")
        )
    }

    /** Says what is wrong in the chat and offers a button that opens the page in question. */
    private fun reportProblem(engine: Int, reason: String) {
        val name = engines[engine].name
        work?.let {
            it.problem = reason
            if (it.mutes == Run.ALL || (it.mutes == Run.LIMITS && "limit" in reason)) return
        }
        addStatus("$name $reason")
        if (engineStates[engine] == EngineState.SIGNED_IN) settings.setTrouble(engine, if ("limit" in reason) "Message limit reached" else "Last message failed")
        setEngineState(engine, engineStates[engine])
        if (thisChat !== currentSession) return tell("$name needs your attention", "")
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

    private suspend fun readyPage(engine: Int): WebView? {
        claim(engine)
        val wv = (if (engine == EngineConfigStore.IDX_EXTRA) readyMuse() else openPage(engine)) ?: return null
        if (work != null) wv.evaluateJavascript(JsOrchestratorEngine.KEEP_GOING_JS, null)
        pace(wv, slow = false)
        return wv
    }

    /** Muse opens with its main chat. Every chat of LimeAI gets a side chat of its own there. */
    private suspend fun readyMuse(): WebView? {
        val muse = EngineConfigStore.IDX_EXTRA
        val session = thisChat
        val own = page(muse) ?: return null
        if (own.detour) load(muse, pageOf(muse))
        if (museHas(session)) {
            if (own.museShows != session.id || placeOf(own.web?.url.orEmpty()) != placeOf(pageOf(muse))) load(muse, pageOf(muse))
            return openPage(muse)?.also { own.museShows = session.id }
        }
        if (own.museShows == session.id) return openPage(muse)
        val spoke = session.messages.any { it.engine == muse }
        val aside = pageOf(muse).endsWith(MUSE_ASIDE)
        if (spoke && !aside) {
            // From the time when everything went to the main chat. It goes on there.
            if (own.museShows.isNotEmpty()) load(muse, engines[muse].url)
            return openPage(muse)?.also { own.museShows = session.id }
        }
        var page = openPage(muse) ?: return null
        setStepNote("Opening a new chat")
        own.museBefore = page.url.orEmpty()
        val run = UUID.randomUUID().toString()
        var o = JSONObject()
        for (tick in 0 until 100) {
            o = evalJson(page, JsOrchestratorEngine.buildOpenNewChatJs(run)) ?: o
            if (o.optString("state") in setOf("OK", "FAILED")) break
            delay(250)
        }
        setStepNote("")
        val opened = o.optString("state") == "OK"
        if (opened) {
            session.engineUrls[muse] = engines[muse].url + MUSE_ASIDE
            if (aside && spoke) addStatus("Muse has no address for this chat, so it goes on in a new one there.")
        } else {
            if (own.museShows.isNotEmpty()) {
                load(muse, engines[muse].url)
                page = openPage(muse) ?: return null
            }
            addStatus("Muse did not open a new chat, so this goes to its main chat. (${o.optString("why").ifEmpty { "no answer" }})")
        }
        own.museShows = session.id
        return page
    }

    /** Waits until the page of the chat can take a message. Says in the chat what is wrong if it cannot. */
    private suspend fun openPage(engine: Int): WebView? {
        val own = page(engine) ?: return null
        if (!own.loading && !(chatIdIn(engine, own.web?.url.orEmpty()) == chatIdIn(engine, pageOf(engine)) && !own.detour)) load(own, pageOf(engine))
        var problems = 0
        for (tick in 0 until 80) {
            val d = diagnoseEngine(engine)
            if (d.hasInput) {
                if (tick > 2) setStepNote("")
                return own.web
            }
            // A page that is still opening can look like a sign-in page for a moment.
            val problem = problemIn(d.copy(rateLimited = false))
            problems = if (problem == null) 0 else problems + 1
            if (problem != null && problems >= 6) {
                reportProblem(engine, problem)
                return null
            }
            if (tick == 3) setStepNote("Opening ${engines[engine].name}")
            delay(500)
        }
        reportProblem(engine, "did not load. Check your internet connection.")
        return null
    }

    private suspend fun sendAndWaitForReply(engine: Int, prompt: String): String? {
        if (live?.engine != engine) beginLive(engine)
        val page = readyPage(engine) ?: return null
        val anchor = anchorOf(prompt)
        val before = readSnapshot(page, engine, anchor)
        val withFiles = page(engine)?.hasFiles == true
        try {
            if (!deliver(engine, prompt, anchor, before)) return null
            rememberPage(engine)
            var got = waitForReply(engine, anchor, before) ?: return null
            if (got.stuck) {
                // The message hangs. After loading the page again, it is either there or gone.
                load(engine, web(engine)?.url.orEmpty())
                if (engine == EngineConfigStore.IDX_EXTRA && museHas(thisChat)) page(engine)?.museShows = thisChat.id
                val fresh = readyPage(engine) ?: return null
                var now = ResponseSnapshot()
                var gone = 0
                for (tick in 0 until 50) {
                    delay(TICK_MS)
                    now = readSnapshot(fresh, engine, anchor, before.asked)
                    gone = if (now.asked > before.asked) 0 else gone + 1
                    if (gone >= 12 || (gone == 0 && now.unsent.isEmpty())) break
                }
                val lost = gone > 0
                // Only a message that is gone is sent again, and never without the files that came with it.
                if (lost && !withFiles && !deliver(engine, prompt, anchor, now)) return null
                val goesOn = if (lost) !withFiles else now.unsent.isEmpty()
                if (goesOn) got = waitForReply(engine, anchor, if (lost) now else before) ?: return null
                if (got.stuck) {
                    reportProblem(engine, "could not send the message. Its own page says that it is still sending. Check your internet connection and try again.")
                    return null
                }
            }
            // Pictures and suggested messages come in a moment after the last word.
            delay(900)
            val wv = web(engine) ?: return got.text.ifBlank { null }
            val end = readSnapshot(wv, engine, anchor, before.asked)
            val whole = if (end.text.length >= got.text.length) end.text else got.text
            // When it is done, the page often says in one line what was done.
            live?.let { l -> l.heading = end.activity.lastOrNull { it.length >= 12 && ' ' in it && it !in l.steps && !Thoughts.isGeneral(it) }.orEmpty() }
            if (got.ask.isNotEmpty()) return "${keepPictures(wv, whole, prompt)}\n\n${got.ask}".trim()
            val next = end.next.filter { it !in whole }
            val buttons = if (next.isEmpty()) "" else next.joinToString("", "\n\n<Elicitations>", "</Elicitations>") {
                "<Elicitation label=\"${attribute(it)}\"/>"
            }
            return keepPictures(wv, whole, prompt) + buttons
        } finally {
            rememberPage(engine)
        }
    }

    /** Notes which chat in the account this one is, after a message went there. */
    private fun rememberPage(engine: Int) {
        val own = page(engine) ?: return
        val chat = thisChat
        val url = own.web?.url.orEmpty()
        if (isDestroyed || !own.used || hostOf(url) != hostOf(engines[engine].url)) return
        val id = chatIdIn(engine, url)
        if (id == null && engine in ACCOUNT_ENGINES) return
        // Without a side chat, or without an address for it, there is nothing to come back to.
        if (engine == EngineConfigStore.IDX_EXTRA && (
                own.museShows != chat.id || pageOf(engine) == engines[engine].url ||
                    placeOf(url) in setOf(placeOf(own.museBefore), placeOf(engines[engine].url)) || UNSAVED_CHAT.containsMatchIn(placeOf(url))
                )
        ) return
        if (chat.engineUrls.getOrNull(engine) == url && chat.accountChats[engine] == id) return
        chat.engineUrls[engine] = url
        if (id != null) chat.accountChats[engine] = id
        saveSessions()
    }

    /** Sends the message and returns true only when the page took it. */
    private suspend fun deliver(engine: Int, prompt: String, anchor: String, before: ResponseSnapshot): Boolean {
        var why = ""
        for (round in 0..1) {
            val own = page(engine) ?: break
            val wv = own.web ?: break
            val run = UUID.randomUUID().toString()
            evalJs(wv, JsOrchestratorEngine.buildSendPromptJs(prompt, run))
            own.used = true
            var state = "RUNNING"
            var left = false
            var nothing = 0
            for (tick in 0 until 600) {
                delay(250)
                val o = evalJson(wv, JsOrchestratorEngine.buildSendStateJs(run))
                nothing = if (o == null) nothing + 1 else 0
                state = o?.optString("state") ?: if (nothing > 8) "LOST" else "RUNNING"
                why = o?.optString("why").orEmpty()
                left = left || o?.optBoolean("left") == true
                if (state != "RUNNING") break
            }
            if (state == "SENT" || state == "UNSURE") {
                own.hasFiles = false
                return true
            }
            if (state == "LOST") {
                // The site can open a new page for a new chat, with the message already in it.
                val page = readyPage(engine) ?: return false
                delay(1000)
                if (readSnapshot(page, engine, anchor).asked > before.asked) return true
            }
            // The site can have it although it does not look like it. Sending it once more would be worse.
            if (hasArrived(engine, anchor, before, looks = if (left) 10 else 1)) return true
            if (round == 1) break
            if (own.hasFiles) {
                // Attached files would be gone after a reload. The page gets a moment, and then one more try as it is.
                if (left || state != "FAILED") break
                delay(5000)
                continue
            }
            load(own, own.web?.url?.takeIf { chatIdIn(engine, it) != null } ?: pageOf(engine))
            readyPage(engine) ?: return false
            if (engine == EngineConfigStore.IDX_GEMINI) prepareGemini()
        }
        reportProblem(engine, problemIn(diagnoseEngine(engine)) ?: "did not take the message${if (why.isEmpty()) "" else " ($why)"}. Tap Open to see its page, or send it again.")
        return false
    }

    private suspend fun hasArrived(engine: Int, anchor: String, before: ResponseSnapshot, looks: Int): Boolean {
        for (look in 1..looks) {
            val now = web(engine)?.let { readSnapshot(it, engine, anchor, before.asked) } ?: return false
            if (now.asked > before.asked || now.count > before.count || now.streaming) {
                page(engine)?.hasFiles = false
                return true
            }
            if (look < looks) delay(1000)
        }
        return false
    }

    /** An answer that came after the app had given up on it, or that is still being written. */
    private suspend fun lateAnswer(engine: Int): String? {
        val wv = readyPage(engine) ?: return null
        val letters = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        fun bare(t: String) = letters.replace(MarkdownText.readable(t), "").take(80)
        val now = readSnapshot(wv, engine, "")
        val known = thisChat.messages.filter { it.engine == engine && !it.isStatus }.map { bare(it.text.replace(NEEDS_FIX_AT_START, "")) }.toSet()
        fun isKnown(t: String) = bare(t.replace(NEEDS_FIX_AT_START, "")).let { it.isEmpty() || it in known }
        if (isKnown(now.text) && !now.streaming) return null
        val got = waitForReply(engine, "", if (isKnown(now.text)) now else ResponseSnapshot())?.takeIf { !it.stuck && !isKnown(it.text) } ?: return null
        rememberPage(engine)
        return keepPictures(wv, got.text, "")
    }

    /** Saves the pictures of an answer on the phone and puts their names into the text. */
    private suspend fun keepPictures(wv: WebView, text: String, prompt: String): String {
        val withVideos = keepVideos(wv, keepFiles(wv, text), prompt)
        val ids = PAGE_PICTURE.findAll(withVideos).map { it.groupValues[2] }.distinct().toList()
        if (ids.isEmpty()) return withVideos
        setStepNote(if (ids.size == 1) "Loading a picture" else "Loading ${ids.size} pictures")
        val saved = mutableMapOf<String, String>()
        withTimeoutOrNull(240_000) {
            ids.take(MAX_PICTURES).forEach { id ->
                pictureFrom(wv, id)?.let { bytes -> withContext(Dispatchers.IO) { Pictures.save(this@MainActivity, bytes) } }?.let { saved[id] = it }
            }
        }
        return PAGE_PICTURE.replace(withVideos) { m ->
            saved[m.groupValues[2]]?.let { "![${m.groupValues[1]}](pic:$it${m.groupValues[3]})" }.orEmpty()
        }.trim()
    }

    /** Loads the files of an answer right away, because ChatGPT deletes them after a while. */
    private suspend fun keepFiles(wv: WebView, text: String): String {
        val names = PAGE_FILE.findAll(text).map { it.groupValues[1] }.distinct().toList()
        if (names.isEmpty()) return text
        setStepNote(if (names.size == 1) "Loading the file" else "Loading ${names.size} files")
        val saved = mutableMapOf<String, String>()
        withTimeoutOrNull(150_000) { names.take(MAX_PICTURES).forEach { name -> fileFrom(wv, nameOf(name), Videos.newId())?.let { saved[name] = it } } }
        setStepNote("")
        return PAGE_FILE.replace(text) { m -> saved[m.groupValues[1]]?.let { "<LimeFile name=\"${m.groupValues[1]}\" id=\"$it\"/>" } ?: m.value }
    }

    private fun attribute(text: String) = text.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

    private fun nameOf(inText: String) = inText.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    /** Presses the button of file [name] on the page and keeps what comes as number [id]. */
    private suspend fun fileFrom(wv: WebView, name: String, id: String): String? {
        val own = pages.firstOrNull { it.web === wv }
        val run = UUID.randomUUID().toString()
        own?.grabbed = ""
        own?.grabbing = true
        val state = try {
            withTimeoutOrNull(40_000) {
                var state: JSONObject
                while (true) {
                    state = evalJson(wv, JsOrchestratorEngine.buildGrabFileJs(name, run)) ?: JSONObject()
                    // The app has what it needs when the page starts a download.
                    if (state.optString("state") != "RUNNING" || own?.grabbed?.startsWith("https:") == true) break
                    delay(250)
                }
                state
            } ?: JSONObject()
        } finally {
            own?.grabbing = false
            evalJs(wv, "(window.__limeFile || {}).stop = true")
        }
        readData(wv, state.optInt("size"), JsOrchestratorEngine::buildReadFileJs)?.let { bytes ->
            return withContext(Dispatchers.IO) { Files.keep(applicationContext, bytes, id) }
        }
        val page = wv.url.orEmpty()
        return withContext(Dispatchers.IO) {
            listOf(own?.grabbed.orEmpty(), state.optString("link")).filter { it.startsWith("https:") }.distinct().firstNotNullOfOrNull { link ->
                val bytes = Pictures.open(link, USER_AGENT, page, "*/*") { input, length ->
                    if (length > Files.MAX_ONE) null else input.readAtMost(Files.MAX_ONE.toInt())
                }
                // A page instead of the file means that the link needs a sign-in or has ended.
                val html = bytes != null && Files.extension(name) !in setOf("html", "htm") && String(bytes, 0, minOf(bytes.size, 60), Charsets.ISO_8859_1).trimStart().let { it.startsWith("<!doctype html", true) || it.startsWith("<html", true) }
                if (bytes == null || html) null else Files.keep(applicationContext, bytes, id)
            }
        }
    }

    private fun java.io.InputStream.readAtMost(most: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = read(buffer)
            if (n < 0) return out.toByteArray()
            out.write(buffer, 0, n)
            if (out.size() > most) return null
        }
    }

    /** Opens file [f] of an answer of [engine], or saves it on the phone. Loads it from the chat at the AI first if it has to. */
    private fun useFile(f: MarkdownText.Attachment, engine: Int, save: Boolean) {
        Files.file(this, f.id)?.let {
            it.setLastModified(System.currentTimeMillis())
            return if (save) saveFile(it, f.name) else openFile(it, f.name)
        }
        if (engine !in 0 until ENGINE_COUNT) return toast("This file is not in the app any more")
        val session = currentSession
        val name = engines[engine].name
        if (runOf(session)?.quiet == false) return toast("Open it when this answer is done")
        val id = f.id.ifEmpty { Videos.newId() }
        var job: Job? = null
        val wait = MaterialAlertDialogBuilder(this).setTitle("Loading the file").setMessage("Getting it from $name")
            .setNegativeButton("Cancel", null).setOnDismissListener { job?.cancel() }.show()
        job = mainScope.launch {
            val file = again { findFile(f.name, id) }
            job = null
            wait.dismiss()
            if (file != null) {
                if (f.id.isEmpty()) rememberFile(session, f.name, id)
                chatAdapter.notifyItemRangeChanged(0, chatAdapter.itemCount)
                if (save) saveFile(file, f.name) else openFile(file, f.name)
            } else MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("The file could not be loaded")
                .setMessage("$name did not give the file to the app. Open this chat on $name's own page and tap the file there, or ask $name to make it again.")
                .setNegativeButton("Close", null)
                .setPositiveButton("Open $name") { _, _ ->
                    showChatOn(frontPage(engine))
                    showEngineLayer(engine)
                }.show()
        }
    }

    /** Writes the number of a file that was loaded later into its answer. */
    private fun rememberFile(session: ChatSession, name: String, id: String) {
        val at = session.messages.indexOfLast { m -> PAGE_FILE.findAll(m.text).any { nameOf(it.groupValues[1]) == name } }
        val message = session.messages.getOrNull(at) ?: return
        session.messages[at] = message.copy(text = PAGE_FILE.replace(message.text) { m -> if (nameOf(m.groupValues[1]) == name) "<LimeFile name=\"${m.groupValues[1]}\" id=\"$id\"/>" else m.value })
        if (session === currentSession) chatMessages.indexOfFirst { it.id == message.id }.takeIf { it >= 0 }?.let { chatMessages[it] = session.messages[at] }
        saveSessions()
    }

    private suspend fun findFile(name: String, id: String): File? {
        val session = thisChat
        val message = session.messages.lastOrNull { m -> ANY_FILE.findAll(m.text).any { nameOf(it.groupValues[1]) == name } } ?: return null
        if (!knownAt(session, message.engine)) return null
        val wv = readyPage(message.engine) ?: return null
        repeat(12) {
            delay(900)
            fileFrom(wv, name, id)?.let { return Files.file(applicationContext, it) }
        }
        return null
    }

    /** True when the app knows where [session] is at [engine]. */
    private fun knownAt(session: ChatSession, engine: Int): Boolean {
        val muse = EngineConfigStore.IDX_EXTRA
        return engine in 0 until ENGINE_COUNT &&
            if (engine == muse) page(muse)?.museShows == session.id || (museHas(session) && !pageOf(muse).endsWith(MUSE_ASIDE)) else accountIdOf(session, engine) != null
    }

    private fun saveFile(file: File, name: String) {
        mainScope.launch {
            val done = withContext(Dispatchers.IO) { Files.saveToPhone(applicationContext, file, Files.safeName(name)) }
            if (done != null) Toast.makeText(this@MainActivity, done, Toast.LENGTH_LONG).show() else share(file, Files.typeOf(name), Files.safeName(name))
        }
    }

    private fun openFile(file: File, name: String) {
        val ending = Files.extension(name)
        if (ending in READABLE && file.length() < 2_000_000) {
            mainScope.launch {
                val text = withContext(Dispatchers.IO) { file.readText() }
                openCode(MarkdownText.Code(ending, name, text), emptyList(), Files.safeName(name))
            }
            return
        }
        val safe = Files.safeName(name)
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(FileProvider.getUriForFile(this, "$packageName.fileprovider", file, safe), Files.typeOf(name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(view)
        } catch (_: ActivityNotFoundException) {
            toast("No app on this phone opens ${ending.uppercase(Locale.US)} files")
            share(file, Files.typeOf(name), safe)
        }
    }

    // ---------------------------------------------------------------- the code of an answer on a screen of its own

    private var preview: PreviewScreen? = null
    /** What the page may ask for. It asks from another thread, so this is only read there. */
    @Volatile private var previewFiles = emptyMap<String, File>()

    private fun openCode(code: MarkdownText.Code, others: List<MarkdownText.Code>, name: String) {
        preview?.close()
        hideKeyboard()
        previewFiles = teamFiles(currentSession)
        preview = PreviewScreen(this, code, others, name, !shownInNightMode, previewHost)
    }

    private val previewHost = object : PreviewScreen.Host {
        override fun watch(web: AwakeWebView, wanted: () -> Boolean) = watchFiles(web, wanted)

        override fun copy(text: String) {
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(ClipData.newPlainText("LimeAI", text))
            toast("Copied")
        }

        private fun use(name: String, text: String, then: (File) -> Unit) {
            mainScope.launch {
                val file = withContext(Dispatchers.IO) {
                    try {
                        File(File(cacheDir, "work").apply { mkdirs() }, "code").apply { writeText(text) }
                    } catch (_: java.io.IOException) {
                        null
                    }
                }
                if (file == null) toast("The phone has no room for $name") else then(file)
            }
        }

        override fun saveCode(name: String, text: String) = use(name, alone(text)) { saveFile(it, name) }
        /** A page that leaves the app takes the motion kit along. */
        private fun alone(text: String) = Film.alone(text) { motionKit.readText() }

        override fun shareCode(name: String, text: String) = use(name, alone(text)) { share(it, Files.typeOf(name), name) }

        override fun pickFiles(callback: ValueCallback<Array<Uri>>): Boolean {
            pendingWebFileCallback?.onReceiveValue(null)
            pendingWebFileCallback = callback
            return try {
                webViewFilePickerLauncher.launch(filePickerIntent())
                true
            } catch (_: ActivityNotFoundException) {
                pendingWebFileCallback = null
                false
            }
        }

        override fun say(text: String) = toast(text)

        override fun closed() {
            preview = null
        }

        override fun fileFor(name: String): Pair<File, String>? {
            val file = previewFiles[name] ?: return null
            return file to Screening.typeOf(name, file)
        }
    }

    // ---------------------------------------------------------------- files that a page makes itself

    private val inbox by lazy { Files.Inbox(File(cacheDir, "pages")) }
    private val inboxThread = Dispatchers.IO.limitedParallelism(1)

    /** Takes the files that a page or an app inside it makes, such as a PNG. A WebView cannot download those. [wanted] tells if a person asked for them. */
    private fun watchFiles(wv: AwakeWebView, wanted: () -> Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) || !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        WebViewCompat.addWebMessageListener(wv, "limeFiles", setOf("*")) { _, message, _, _, _ ->
            if (wanted()) message.data?.let(::receivePart)
        }
        WebViewCompat.addDocumentStartJavaScript(wv, JsOrchestratorEngine.CATCH_FILES_JS, setOf("*"))
    }

    private fun receivePart(part: String) {
        mainScope.launch {
            val got = withContext(inboxThread) { inbox.take(part) } ?: return@launch
            val done = withContext(Dispatchers.IO) { Files.saveToPhone(applicationContext, got.file, got.name, got.type) }
            if (done == null) return@launch share(got.file, Files.typeOf(got.name, got.type), got.name)
            Toast.makeText(this@MainActivity, done, Toast.LENGTH_LONG).show()
            withContext(Dispatchers.IO) { got.file.delete() }
        }
    }

    private fun catchDownloads(page: Page?) {
        if (page?.engine == EngineConfigStore.IDX_CHATGPT || page?.run != null) return
        page?.web?.evaluateJavascript("window.__limeCatch && window.__limeCatch()", null)
    }

    private fun fetchInPage(wv: WebView, url: String) {
        wv.evaluateJavascript("window.__limeFetchFile ? (window.__limeFetchFile(${JSONObject.quote(url)}, ''), 'OK') : 'NO'") { if (it != "\"OK\"") toast("This file can't be downloaded here") }
    }

    /** Loads the videos of an answer right away, because their links stop working after a while. */
    private suspend fun keepVideos(wv: WebView, text: String, prompt: String): String {
        val sure = PAGE_VIDEO.findAll(text).map { it.groupValues[2] }.distinct().toList()
        // Muse can show a video as a plain still. Then only opening it tells.
        val muse = wv === web(EngineConfigStore.IDX_EXTRA) && sure.isEmpty() && VIDEO_WORDS.containsMatchIn("$text\n$prompt")
        val maybe = if (muse) PAGE_PICTURE.findAll(text).map { it.groupValues[2] }.distinct().toList().takeLast(3) else emptyList()
        if (sure.isEmpty() && maybe.isEmpty()) return text
        setStepNote("Loading the video")
        val saved = mutableMapOf<String, String>()
        withTimeoutOrNull(300_000) { (sure + maybe).take(MAX_PICTURES).forEach { id -> videoFrom(wv, id, id in maybe)?.let { saved[id] = it } } }
        setStepNote("")
        fun put(m: MatchResult) = saved[m.groupValues[2]]?.let { "![${m.groupValues[1]}](vid:$it${m.groupValues[3]})" }
        return PAGE_PICTURE.replace(PAGE_VIDEO.replace(text) { put(it) ?: ELSEWHERE }) { put(it) ?: it.value }.replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    /** Returns the name to use in the text, or null when there is no video behind [id]. */
    private suspend fun videoFrom(wv: WebView, id: String, maybe: Boolean): String? {
        val still = if (maybe) null else pictureFrom(wv, id)
        val state = filmState(wv, id, inPage = false, maybe = maybe)
        if (maybe && state.optString("state") != "OK") return null
        val links = linksIn(state)
        if (still == null && links.isEmpty() && state.optInt("size") == 0) return null
        val name = Videos.newId()
        val page = wv.url.orEmpty()
        withContext(Dispatchers.IO) { Videos.remember(applicationContext, name, page, links, still) }
        if (maybe) pictureFrom(wv, id)?.let { withContext(Dispatchers.IO) { Videos.remember(applicationContext, name, page, links, it) } }
        getVideo(wv, id, name, state) { if (it > 0) setStepNote("Loading the video, $it%") }
        return name
    }

    /** Asks the page for video [id]. A download that this starts there goes to the links. */
    private suspend fun filmState(wv: WebView, id: String, inPage: Boolean, maybe: Boolean = false): JSONObject {
        val own = pages.firstOrNull { it.web === wv }
        own?.grabbed = ""
        own?.grabbing = true
        val state = try {
            grabState(wv) { JsOrchestratorEngine.buildGrabFilmJs(id, inPage, maybe) }
        } finally {
            own?.grabbing = false
        }
        own?.grabbed?.takeIf { it.startsWith("https:") }?.let { state.put("links", JSONArray(listOf(it) + linksIn(state))) }
        return state
    }

    private fun linksIn(state: JSONObject) = state.optJSONArray("links").let { l -> (0 until (l?.length() ?: 0)).map { l!!.optString(it) } }

    /** Gets the file of video [name] in one of all the ways there are. [first] is what the page said about number [id] of it. */
    private suspend fun getVideo(wv: WebView, id: String, name: String, first: JSONObject, onPart: (Int) -> Unit): File? {
        val links = linksIn(first)
        if (links.isNotEmpty()) loadVideo(name, onPart)?.let { return it }
        val linkWhy = Videos.why[name].orEmpty()
        // The page can read what the app may not, and it has a download button.
        val state = filmState(wv, id, inPage = links.isNotEmpty())
        dataFrom(wv, id, state.optInt("size"))?.let { bytes ->
            withContext(Dispatchers.IO) { Videos.save(applicationContext, name, bytes.inputStream()) }?.let { return it }
        }
        val more = linksIn(state) - links.toSet()
        if (more.isNotEmpty()) {
            withContext(Dispatchers.IO) { Videos.remember(applicationContext, name, wv.url.orEmpty(), more + links, null) }
            loadVideo(name, onPart)?.let { return it }
        }
        Videos.why[name] = listOf(linkWhy, state.optString("why")).filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { "no address" }
        return null
    }

    /** Opens the chat of video [name] at its AI and takes the video from there once more, because links end after some days. */
    private suspend fun videoAgain(name: String, onPart: (Int) -> Unit): File? {
        if (runOf(currentSession)?.quiet == false) {
            Videos.why[name] = "an answer is on its way"
            return null
        }
        return again { findVideo(name, onPart) }
    }

    /** Does [work] in the open chat without showing it as an answer. */
    private suspend fun again(work: suspend () -> File?): File? {
        val session = currentSession
        if (runOf(session)?.quiet == false) return null
        val done = CompletableDeferred<File?>()
        launchTask(quiet = true) {
            try {
                done.complete(work())
            } finally {
                done.complete(null)
            }
        }
        val run = runOf(session)
        try {
            return done.await()
        } finally {
            if (run != null && run in runs) stop(run)
        }
    }

    private suspend fun findVideo(name: String, onPart: (Int) -> Unit): File? {
        fun no(why: String): File? {
            Videos.why[name] = listOf(Videos.why[name].orEmpty(), why).filter { it.isNotEmpty() }.joinToString(", ")
            return null
        }
        val session = thisChat
        val muse = EngineConfigStore.IDX_EXTRA
        val at = session.messages.indexOfFirst { "(vid:$name" in it.text }
        val message = session.messages.getOrNull(at) ?: return no("no chat")
        val engine = message.engine
        if (engine !in 0 until ENGINE_COUNT) return no("no chat")
        if (!knownAt(session, engine)) return no("chat has no address")
        // Only Muse shows which answer belongs to which message.
        if (engine != muse && session.messages.drop(at + 1).any { it.engine == engine }) return no("older answer")
        val wv = readyPage(engine) ?: return no("page did not open")
        val asked = session.messages.take(at).lastOrNull { it.isUser }?.text.orEmpty().substringBefore(ChatAdapter.ATTACHED)
        val place = IN_VIDEO.findAll(message.text).indexOfFirst { it.groupValues[1] == name }
        for (tick in 0 until 20) {
            delay(700)
            val text = readSnapshot(wv, engine, anchorOf(asked)).text
            val film = PAGE_VIDEO.findAll(text).toList().getOrNull(place)
            // It can look like a plain picture until it is opened.
            val found = film ?: if (tick > 8 && engine == muse) PAGE_PICTURE.findAll(text).toList().getOrNull(place) else null
            val id = found?.groupValues?.get(2) ?: continue
            val state = filmState(wv, id, inPage = false, maybe = film == null)
            val links = linksIn(state)
            if (links.isNotEmpty()) withContext(Dispatchers.IO) { Videos.remember(applicationContext, name, wv.url.orEmpty(), links, null) }
            return getVideo(wv, id, name, state, onPart)
        }
        return no("not on the page")
    }

    /** Gets the video from its links. Null when they do not work, or do not work any more. */
    private suspend fun loadVideo(id: String, onPart: (Int) -> Unit): File? = withTimeoutOrNull(280_000) {
        val scope = this
        var shown = 0
        withContext(Dispatchers.IO) {
            Videos.download(applicationContext, id, USER_AGENT) { part ->
                scope.ensureActive()
                if (part >= shown + 5) {
                    shown = part
                    runOnUiThread { if (scope.isActive) onPart(part) }
                }
            }
        }
    }

    private suspend fun grabState(wv: WebView, script: () -> String): JSONObject {
        var state = JSONObject()
        withTimeoutOrNull(100_000) {
            while (true) {
                state = evalJson(wv, script()) ?: state
                if (state.optString("state") != "RUNNING") break
                delay(250)
            }
        }
        return state
    }

    /** Reads what the page has got for number [id], piece by piece. */
    private suspend fun dataFrom(wv: WebView, id: String, size: Int): ByteArray? =
        readData(wv, size) { from, to -> JsOrchestratorEngine.buildReadPictureJs(id, from, to) }

    private suspend fun readData(wv: WebView, size: Int, script: (Int, Int) -> String): ByteArray? {
        if (size <= 0) return null
        val data = StringBuilder(size)
        while (data.length < size) {
            val part = JSONTokener(evalJs(wv, script(data.length, data.length + 512 * 1024))).nextValue() as? String
            if (part.isNullOrEmpty()) return null
            data.append(part)
        }
        return withContext(Dispatchers.IO) {
            try {
                Base64.decode(data.toString(), Base64.DEFAULT)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    private suspend fun pictureFrom(wv: WebView, id: String): ByteArray? {
        val own = pages.firstOrNull { it.web === wv }
        own?.grabbed = ""
        own?.grabbing = true
        val state = try {
            grabState(wv) { JsOrchestratorEngine.buildGrabPictureJs(id) }
        } finally {
            own?.grabbing = false
        }
        val small = (if (state.optString("state") == "OK") dataFrom(wv, id, state.optInt("size")) else null)?.takeIf { Pictures.size(it) != null }
        val links = state.optJSONArray("all").let { l -> (0 until (l?.length() ?: 0)).map { l!!.optString(it) } }
        val caught = own?.grabbed.orEmpty()
        val page = wv.url.orEmpty()
        return withContext(Dispatchers.IO) {
            fun size(bytes: ByteArray?) = bytes?.let(Pictures::size)
            fun points(bytes: ByteArray?) = size(bytes)?.let { it.first.toLong() * it.second } ?: 0L
            var picture = small
            // The page may only read its small copy, while the phone can load the big one.
            if (picture == null || !state.optBoolean("full")) {
                val want = state.optLong("want")
                val shape = state.optDouble("shape", 0.0)
                for (link in (listOf(caught) + links).filter { it.startsWith("https:") }.distinct().take(8)) {
                    val bytes = Pictures.download(link, USER_AGENT, page) ?: continue
                    val (w, h) = size(bytes) ?: continue
                    // Another picture of the page has another shape.
                    if (shape > 0 && kotlin.math.abs(w.toDouble() / h / shape - 1) > 0.03) continue
                    if (points(bytes) > points(picture)) picture = bytes
                    if (points(picture) >= maxOf(want, 1_300_000L)) break
                }
            }
            picture
        }
    }

    /** The end of a message, to find it again on the page. The last line alone can be too short for that. */
    private fun anchorOf(prompt: String) = prompt.trim().takeLast(ANCHOR)

    /** [stuck] when the page could not send the message. */
    private data class Reply(val text: String = "", val ask: String = "", val stuck: Boolean = false) {
        val isEmpty get() = text.isBlank() && ask.isEmpty()
    }

    /**
     * How many ticks to wait before the page is read again. Reading and drawing a long answer is a
     * lot of work, and it needs no reading twice a second when nobody looks or when nothing is there yet.
     */
    private fun restBetween(length: Int, waited: Int): Int {
        val rest = when {
            !isSeen || !onScreen || engineLayerOpen -> 4
            length > 12_000 -> 4
            length > 4_000 -> 3
            length > 1_500 || (length == 0 && waited > 40) -> 2
            else -> 1
        }
        return if (isHot()) rest * 2 else rest
    }

    /** Android says that the phone is warm already. */
    private fun isHot() = android.os.Build.VERSION.SDK_INT >= 29 &&
        (getSystemService(POWER_SERVICE) as android.os.PowerManager).currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_MODERATE

    /** Shows the answer in the chat while it is written, and returns it when the page is done. */
    private suspend fun waitForReply(engine: Int, anchor: String, before: ResponseSnapshot): Reply? = try {
        readUntilDone(engine, anchor, before)
    } finally {
        web(engine)?.let { pace(it, slow = false) }
    }

    private suspend fun readUntilDone(engine: Int, anchor: String, before: ResponseSnapshot): Reply? {
        var last = Reply()
        var activity = emptyList<String>()
        var same = 0
        var silent = 0
        var unsent = 0
        var wv = web(engine)
        work?.skip = false
        var tick = 0
        var remembered = -10
        var drawn = 0
        var looked = 0
        while (tick < MAX_TICKS) {
            val rest = if (unsent > 0) 1 else restBetween(last.text.length, tick)
            for (i in 0 until rest) {
                delay(TICK_MS)
                if (work?.skip == true) break
            }
            tick += rest
            val page = web(engine)
            if (page == null || page !== wv) {
                // Android closed the page to get memory. The answer goes on at the site, so the page opens again.
                if (page != null) wv = readyPage(engine) ?: return null
                continue
            }
            pace(page, slow = !(engineLayerOpen && front[activeEngine]?.web === page))
            val snap = readSnapshot(page, engine, anchor, before.asked)
            if (tick - remembered >= 20) {
                remembered = tick
                rememberPage(engine)
            }
            val isNew = snap.text.isNotBlank() &&
                (snap.count > before.count || snap.text != before.text || (snap.asked > before.asked && snap.after))
            val now = Reply(if (isNew) snap.text else last.text, if (snap.ask == before.ask) "" else snap.ask)
            same = if (now == last && snap.activity == activity) same + rest else 0
            last = now
            activity = snap.activity
            live?.takeIf { it.engine == engine }?.let {
                it.text = now.text
                it.steps = Thoughts.add(it.steps, activity)
                it.now = activity.lastOrNull().orEmpty()
                if (same == 0 || tick - drawn >= 20) {
                    drawn = tick
                    showLive()
                }
            }
            if (work?.skip == true) {
                work?.skip = false
                work?.skipped = true
                return now.takeIf { !it.isEmpty }
            }
            if (snap.unsent.isNotEmpty() && now.isEmpty) {
                if (unsent++ == 0) setStepNote("Sending")
                if (unsent == NUDGE_TICKS || (snap.unsent == "FAILED" && unsent == 4)) evalJs(wv, JsOrchestratorEngine.buildNudgeJs())
                if (unsent >= STUCK_TICKS) return Reply(stuck = true)
                continue
            }
            if (unsent > 0) {
                unsent = 0
                setStepNote("")
            }
            if (!now.isEmpty) {
                silent = 0
                val enough = when {
                    now.ask.isNotEmpty() -> 4
                    // A page that still shows "stop" may only be thinking or making a picture.
                    snap.streaming -> if (activity.isEmpty()) 90 else 300
                    snap.guessed -> 16
                    else -> 5
                }
                if (same >= enough) return now
            } else {
                silent = if (same == 0) 0 else silent + rest
                if (silent == 0) looked = 0
                val look = silent - looked >= 39
                if (look) looked = silent
                if (look && !snap.streaming) problemIn(diagnoseEngine(engine))?.let {
                    reportProblem(engine, it)
                    return null
                }
                if (silent >= if (snap.streaming) 1800 else if (activity.isEmpty()) 240 else 600) {
                    reportProblem(engine, "did not answer.")
                    return null
                }
            }
        }
        if (last.isEmpty) reportProblem(engine, "did not answer in time.")
        return last.takeIf { !it.isEmpty }
    }

    private suspend fun injectLocalFileIntoWebView(engineIdx: Int, file: File, mimeType: String) {
        val wv = web(engineIdx) ?: return
        val id = handOver(wv, file.name, mimeType) { file.inputStream() } ?: return
        commitFiles(engineIdx, wv, listOf(id))
    }

    private suspend fun injectFilesIntoWebView(engineIdx: Int, files: List<StagedAttachment>) {
        val wv = web(engineIdx) ?: return
        val ids = files.mapIndexedNotNull { i, file ->
            // A page can take two files with one name for the same file.
            val name = if (files.take(i).none { it.name == file.name }) file.name else "${i + 1}-${file.name}"
            handOver(wv, name, file.mimeType) { contentResolver.openInputStream(file.uri) }
        }
        if (ids.size < files.size) addStatus(if (files.size == 1) "The file could not be read, so it was not sent" else "${files.size - ids.size} files could not be read, so they were not sent")
        if (ids.isNotEmpty()) commitFiles(engineIdx, wv, ids)
    }

    /** Waits until the page has the files, because a message that is sent earlier goes without them. */
    private suspend fun commitFiles(engine: Int, wv: WebView, ids: List<String>) {
        val run = UUID.randomUUID().toString()
        evalJs(wv, JsOrchestratorEngine.buildCommitFilesJs(ids, oneByOne = engine == EngineConfigStore.IDX_EXTRA, run))
        var o: JSONObject? = null
        var nothing = 0
        withTimeoutOrNull(180_000) {
            while (nothing < 8) {
                delay(300)
                o = evalJson(wv, JsOrchestratorEngine.buildAttachStateJs(run))
                nothing = if (o == null) nothing + 1 else 0
                if (o != null && o?.optString("state") != "RUNNING") break
            }
        }
        val got = o?.optInt("got", -1) ?: -1
        if (got in 1 until ids.size) addStatus("${engines[engine].name} took only $got of ${ids.size} files")
    }

    /** Gives the page a file bit by bit and unchanged, so that a long video does not fill the memory. */
    private suspend fun handOver(wv: WebView, name: String, mimeType: String, open: () -> java.io.InputStream?): String? {
        val id = UUID.randomUUID().toString()
        val input = withContext(Dispatchers.IO) {
            try {
                open()
            } catch (_: Exception) {
                null
            }
        } ?: return null
        wv.evaluateJavascript(JsOrchestratorEngine.buildInitFileTransferJs(id, name, mimeType), null)
        return try {
            // Every part is a whole number of three bytes, so the page can read it alone.
            val buffer = ByteArray(192 * 1024)
            var part = 0
            while (true) {
                val text = withContext(Dispatchers.IO) {
                    var n = 0
                    while (n < buffer.size) {
                        val more = input.read(buffer, n, buffer.size - n)
                        if (more < 0) break
                        n += more
                    }
                    if (n == 0) null else Base64.encodeToString(buffer, 0, n, Base64.NO_WRAP)
                } ?: break
                val script = JsOrchestratorEngine.buildAppendChunkJs(id, text)
                // Now and then the page has to keep up.
                if (++part % 8 == 0) evalJs(wv, script) else wv.evaluateJavascript(script, null)
            }
            id
        } catch (_: java.io.IOException) {
            null
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { input.close() }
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
            onChoice = ::choose,
            onSkip = { runInView()?.skip = true },
            onPicture = ::showPicture,
            onOpenSite = { showEngineLayer(it) },
            onOpenApp = ::openApp,
            onBrowser = ::openBrowser,
            onLink = ::openLink,
            onOpenCode = { code, others -> openCode(code, others, Preview.nameOf(code)) },
            onFile = ::useFile,
            onLiveDrawn = { if (follow) binding.rvChat.doOnNextLayout { scrollToEnd() } },
            onSavePicture = ::savePicture,
            videoHost = videoHost,
            onWriteAnswer = { setPrompt("") },
            onMore = ::answerMenu,
            onStopReading = { reader.stop() },
            onHoldMessage = ::questionMenu,
            tabs = tabsHost
        )
        chatAdapter.textSize = settings.textSize
        // The list would keep the last tapped text in view and jump back to it while a task runs.
        binding.rvChat.layoutManager = object : LinearLayoutManager(this) {
            override fun getFocusedChild(): View? = null
        }
        binding.rvChat.adapter = chatAdapter
        binding.rvChat.itemAnimator = null
        binding.rvChat.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (rv.scrollState != RecyclerView.SCROLL_STATE_IDLE) follow = !rv.canScrollVertically(1)
            }
        })
    }

    /** The app opens with a new chat. Only when Android builds the screen again, the chat on it stays open. */
    private fun initChatSessions(state: Bundle?) {
        sessions = ChatSessionStore.loadAll(this)
        val texts = sessions.flatMap { s -> s.messages.map { it.text + it.media } }
        mainScope.launch(Dispatchers.IO) {
            if (ChatSessionStore.allRead) {
                Pictures.prune(applicationContext, texts.asSequence())
                Videos.prune(applicationContext, texts.asSequence())
                Files.prune(applicationContext, texts.asSequence())
            }
            if (runs.isEmpty()) File(cacheDir, "work").deleteRecursively()
            listOf("camera", "updates").flatMap { File(cacheDir, it).listFiles().orEmpty().toList() }.forEach { if (System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L) it.delete() }
            withContext(Dispatchers.Main) { tidyStorage() }
        }
        val open = state?.getString("chat")?.let { id -> sessions.firstOrNull { it.id == id } }
        currentSession = open ?: freshSession().also {
            it.projectId = state?.getString("chatProject").orEmpty()
            sessions.add(0, it)
        }
    }

    private fun freshSession() =
        ChatSession(mode = settings.mode, engineUrls = ChatSessionStore.freshEngineUrls(engines))

    private fun saveSessions() {
        val good = ChatSessionStore.saveAll(this, sessions.filter { it.messages.isNotEmpty() })
        if (!good && !saveFailed) toast("This chat could not be saved. The phone may be full.")
        saveFailed = !good
    }

    private fun addMessage(message: ChatMessage) {
        val chat = thisChat
        val msg = work?.takeIf { it.group != 0L }?.let { message.copy(engine = it.engine, group = it.group) } ?: message
        if (msg.isUser && chat.messages.isEmpty()) {
            chat.title = msg.text.lineSequence().first().take(60)
        }
        chat.messages.add(msg)
        chat.updatedAt = System.currentTimeMillis()
        saveSessions()
        val answer = !msg.isUser && !msg.isStatus
        if (msg.group != 0L && picked[msg.group] != msg.engine) {
            // Under another tab than the one that is open.
            newInTab += msg.group to msg.engine
            if (answer) live = null
            if (chat === currentSession) showRows()
        } else if (chat === currentSession) {
            binding.emptyState.isVisible = false
            chatMessages.add(msg)
            if (answer && chatAdapter.endLive()) {
                // The answer takes the place where it was written, so the reader keeps the place too.
                live = null
                scrollToEnd()
            } else {
                chatAdapter.notifyItemInserted(chatMessages.size - 1)
                if (chatMessages.size > 1) chatAdapter.notifyItemChanged(chatMessages.size - 2)
                if (live == null) (binding.rvChat.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(chatMessages.size - 1, dp(8))
                else scrollToEnd()
            }
        } else if (answer) live = null
        renderHistory()
    }

    private fun addStatus(text: String) =
        addMessage(ChatMessage(isUser = false, senderLabel = ChatMessage.STATUS, text = text))

    @SuppressLint("NotifyDataSetChanged")
    private fun renderSession() {
        chatMessages.clear()
        chatMessages.addAll(rowsOf(currentSession))
        chatAdapter.clearWork()
        chatAdapter.notifyDataSetChanged()
        binding.emptyState.isVisible = chatMessages.isEmpty()
        showWork()
        binding.rvChat.scrollToPosition(maxOf(0, chatAdapter.itemCount - 1))
        renderGreeting()
        renderChatProject()
        renderHistory()
    }

    private fun openSession(session: ChatSession) {
        if (session !== currentSession) {
            // Loading an old chat is of no use when nobody looks at it.
            runsOf(currentSession).filter { it.quiet }.forEach(::stop)
            if (currentSession.messages.isEmpty()) sessions.remove(currentSession)
            saveSessions()
        }
        currentSession = session
        unseen -= session.id
        follow = true
        val mine = runsOf(session)
        for (i in 0 until ENGINE_COUNT) {
            val working = mine.firstNotNullOfOrNull { it.pages[i] }
            val shown = front[i]
            if (working != null && working !== shown) {
                if (shown != null && shown.run == null) closePage(shown)
                front[i] = working
            } else if (shown?.run != null && shown.run !in mine) front[i] = null
            front[i]?.let(::showChatOn)
        }
        if (session.mode >= 0) frontPage(session.mode)
        front[activeEngine]?.web?.bringToFront()
        renderSession()
    }

    /** The app was closed while an AI was working. The AI went on, so its answer can be in the account by now. */
    private fun catchUp() {
        val session = currentSession
        val engine = session.mode
        if (engine !in ACCOUNT_ENGINES || isRunning || session.messages.lastOrNull()?.isUser != true) return
        val id = accountIdOf(session, engine) ?: return
        readNews(engine, id, session)
    }

    private fun readNews(engine: Int, id: String, session: ChatSession) {
        mainScope.launch {
            val mine = ownOf(session, engine)
            val loaded = readHistory(engine, id)
            if (currentSession !== session || isRunning) return@launch
            if (loaded.size > mine.size) takeOver(session, mine, loaded)
            showOpenQuestion(engine, session)
        }
    }

    /** Shows what the AI does on its own computer. This also works while it is still busy there. */
    private fun openBrowser(engine: Int, view: MarkdownText.Browser) {
        val address = view.url.takeIf { it.startsWith("https://") || it.startsWith("http://") }.orEmpty()
        openOnPage(engine, view.title.ifEmpty { "${engines[engine].name}'s browser" }, address) { JsOrchestratorEngine.buildSeeBrowserJs(view.title, address, it) }
    }

    /**
     * Presses a button on the page of the AI for the user. The page stays covered until the thing is
     * open, so nobody has to look for it in the chat there. [address] is used when there is no such button.
     */
    private fun openOnPage(engine: Int, name: String, address: String, script: (loose: Boolean) -> String) {
        val page = frontPage(engine)
        showChatOn(page)
        showEngineLayer(engine, name)
        binding.tvOpening.text = getString(R.string.opening, name.ifEmpty { "it" })
        binding.openingCover.animate().cancel()
        binding.openingCover.alpha = 1f
        binding.openingCover.isVisible = true
        val session = currentSession
        fun here() = currentSession === session && appOpen && activeEngine == engine && front[engine] === page
        fun instead(url: String) {
            showChatLayer()
            openPage(url, name)
        }
        mainScope.launch {
            // An address that the page has no button for opens by itself.
            for (tick in 0 until if (address.isEmpty()) 45 else 20) {
                val wv = page.web
                if (!here()) return@launch
                val o = if (wv == null) null else evalJson(wv, script(tick > 12))
                when (o?.optString("state")) {
                    "URL" -> return@launch instead(o.optString("url"))
                    "OK" -> {
                        // The page has to go back to the chat afterwards.
                        if (page.run == null) page.detour = true else page.viewFrom = wv?.url.orEmpty()
                        when (val url = pressed(wv as AwakeWebView, ::here)) {
                            null -> Unit
                            "" -> VideoCard.fade(binding.openingCover, false)
                            else -> instead(url)
                        }
                        return@launch
                    }
                }
                delay(700)
            }
            if (!here()) return@launch
            if (address.isNotEmpty()) return@launch instead(address)
            VideoCard.fade(binding.openingCover, false)
            toast("Look for it on this page and tap it there")
        }
    }

    /** Waits until the pressed button has opened something. Returns the address if it is a page of its own, or null when the user left. */
    private suspend fun pressed(wv: AwakeWebView, here: () -> Boolean): String? {
        for (tick in 0 until 10) {
            delay(400)
            if (!here()) return null
            val o = evalJson(wv, JsOrchestratorEngine.PRESSED_JS)
            when (o?.optString("state")) {
                "URL" -> return o.optString("url")
                "OPEN" -> {
                    // The new window comes in with a movement, and may still get an address.
                    delay(500)
                    if (!here()) return null
                    return evalJson(wv, JsOrchestratorEngine.PRESSED_JS)?.takeIf { it.optString("state") == "URL" }?.optString("url").orEmpty()
                }
                // Some buttons only listen to a real finger.
                "SAME" -> if (tick == 2 && o.optDouble("x", -1.0) > 0) wv.tapAt(o.optDouble("x"), o.optDouble("y"))
            }
        }
        toast("Tap it here to open it")
        return ""
    }

    /** The page shows its chat again. The AI goes on with its work. */
    private fun leaveBrowser(page: Page) {
        val from = page.viewFrom ?: return
        val wv = page.web ?: return
        page.viewFrom = null
        if (placeOf(wv.url.orEmpty()) != placeOf(from) && wv.canGoBack()) wv.goBack()
        else wv.evaluateJavascript(JsOrchestratorEngine.LEAVE_BROWSER_JS, null)
    }

    /** A link in an answer. Pages of the AI itself need its login, which only this app has. */
    private fun openLink(engine: Int, url: String) {
        val own = engines.getOrNull(engine)?.let { hostOf(it.url) }.orEmpty()
        val to = hostOf(url)
        if (engine == EngineConfigStore.IDX_EXTRA || (own.isNotEmpty() && (to == own || to.endsWith(".$own")))) return openPage(url, "")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            toast("No app can open this link")
        }
    }

    private var webScreen: WebScreen? = null

    private fun openPage(url: String, title: String) {
        webScreen?.close()
        chatAdapter.pauseVideo()
        webScreen = WebScreen(this, url, title, !shownInNightMode, USER_AGENT, webHost)
    }

    /** The Facebook page that posts, behind the chat. */
    private var poster: BackPage? = null

    private fun closePoster() {
        poster?.close()
        poster = null
    }

    /** What waits for the user's word in a Publish chat. */
    private sealed class Waiting {
        /** The video was posted before. */
        class Again(val order: Publish.Order) : Waiting()
        /** The page is where it got stuck. */
        class Stuck(val order: Publish.Order, val things: org.json.JSONArray) : Waiting()
        /** The user says on which page videos are posted. The browser was at [shown]. */
        class Which(val order: Publish.Order, val shown: String) : Waiting()
    }

    private val waiting = mutableMapOf<String, Waiting>()
    private var posting = false

    /** Videos that were made before videos had numbers get theirs now, in their chats too. */
    private fun numberOldVideos() {
        var changed = false
        for (chat in sessions.sortedBy { it.updatedAt }) {
            for (i in chat.messages.indices) {
                val m = chat.messages[i]
                if (m.isUser || "(vid:" !in m.text || "\nID **" in m.text) continue
                val numbered = Posts.numbered(filesDir, m.text)
                if (numbered == m.text) continue
                chat.messages[i] = m.copy(text = numbered)
                changed = true
            }
        }
        if (changed) saveSessions()
    }

    /** Whether the video can still be had: in the app, from its page, or from the phone's gallery. */
    private fun videoKept(id: String) = Videos.file(this, id) != null || Videos.hasLinks(this, id) || Videos.inGallery(this, id) != null

    private suspend fun answerPublish(text: String, details: String = "Publish"): List<String> {
        addAnswer(text, null, "Facebook", details)
        return listOf(text)
    }

    private suspend fun publishTurn(prompt: String): List<String>? {
        if (posting) return answerPublish("A video is being posted right now. Wait until it is done.")
        numberOldVideos()
        val chat = thisChat.id
        val before = waiting[chat]
        val (plain, said) = Publish.plainIn(prompt)
        val order = Publish.read(said, java.time.LocalDateTime.now()).also { it.plain = plain }
        if (order.id == null) {
            Publish.labelIn(prompt)?.let { on ->
                settings.aiLabel = on
                return answerPublish(if (on) "From now on your reels get the AI label of Facebook." else "From now on your reels go without the AI label of Facebook. It can ask for the label on realistic videos that were made with AI.")
            }
            if (plain && before is Waiting.Stuck) {
                waiting.remove(chat)
                closePoster()
                return postVideo(before.order.also { it.plain = true })
            }
            if (before is Waiting.Which && !Publish.saysNo(prompt)) {
                val name = Publish.pageIn(prompt) ?: if (Publish.saysYes(prompt)) before.shown else prompt.trim().trim('"').take(75)
                waiting.remove(chat)
                settings.facebookPage = name
                return postVideo(before.order)
            }
            Publish.pageIn(prompt)?.let { name ->
                settings.facebookPage = name
                if (before is Waiting.Stuck) return postVideo(before.order, goOn = true)
                return answerPublish("Videos are posted on **$name** from now on.")
            }
        }
        // While the page waits for a word, one about the thumbnail can be meant for it.
        Publish.thumbs(prompt)?.takeIf { it.ids.isNotEmpty() || before !is Waiting.Stuck }?.let { return thumbsTurn(it) }
        if (order.id == null) {
            when {
                before is Waiting.Again && Publish.saysYes(prompt) -> {
                    waiting.remove(chat)
                    return postVideo(before.order)
                }
                before != null && Publish.saysNo(prompt) -> {
                    waiting.remove(chat)
                    if (before is Waiting.Stuck) closePoster()
                    return answerPublish("Cancelled. Nothing was posted.")
                }
                before is Waiting.Stuck && Publish.saysGoOn(prompt) -> return postVideo(before.order, goOn = true)
                before is Waiting.Stuck -> return tellPage(before, prompt)
                else -> return answerPublish("Write the number of a video and what to do with it, for example \"123456 post\", \"123456 schedule tomorrow 8pm\" or \"123456 thumbnail\". The numbers stand under the videos and on the home of this mode.")
            }
        }
        if (before != null) {
            waiting.remove(chat)
            if (before is Waiting.Stuck) closePoster()
        }
        val video = Posts.find(filesDir, order.id) ?: return answerPublish("There is no video with ID ${order.id}.")
        if (order.kind == Publish.Kind.NOTHING) return answerPublish("Nothing was posted.")
        if (order.kind == Publish.Kind.ASK) return answerPublish(order.say)
        val last = video.posted.lastOrNull()
        if (last != null && !order.again) {
            waiting[chat] = Waiting.Again(order)
            val page = last.optString("page").ifEmpty { "your page" }
            val at = last.optLong("planned").takeIf { it > 0 }
            val time = { ms: Long -> Publish.said(java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(ms), java.time.ZoneId.systemDefault())) }
            val how = when {
                !last.optBoolean("sure") -> "was sent to $page on ${time(last.optLong("at"))}, but Facebook did not confirm it. Look at your page first."
                at != null -> "is already scheduled on $page for ${time(at)}."
                else -> "is already posted on $page, since ${time(last.optLong("at"))}."
            }
            return answerPublish("Video ${video.id} $how\n\nTo upload it again, write \"yes\". Otherwise write \"cancel\", or another ID.")
        }
        return postVideo(order)
    }

    /** Asks an AI for the caption of a video that has none. */
    private suspend fun writeCaption(video: Posts.Video) {
        val engine = EngineConfigStore.IDX_GEMINI
        val ask = Publish.captionAsk(titleOf(video), storyOf(video))
        var found: Pair<String, String>? = null
        for (again in 0..1) {
            beginLive(engine)
            setStepNote("Writing the caption")
            val reply = sendAndWaitForReply(engine, if (again == 0) ask else "Send only the json code block, in English.") ?: break
            found = Publish.captionIn(reply)
            if (found != null) break
        }
        video.caption = found?.first ?: video.title.takeIf(Publish::english) ?: "Watch till the end."
        video.tags = found?.second?.ifBlank { null } ?: Publish.PLAIN_TAGS
        // A plain one is not kept: the next post asks again.
        if (found != null) Posts.save(filesDir, video)
    }

    /** The file of a video. One that the app had to delete for room is still in the gallery. */
    private suspend fun videoFile(id: String): File? = withContext(Dispatchers.IO) {
        Videos.file(applicationContext, id) ?: Videos.fromGallery(applicationContext, id) ?: Videos.download(applicationContext, id, USER_AGENT) {}
    }

    /** The title of a video, with its part when its chat knows that. */
    private fun titleOf(video: Posts.Video): String {
        if (Regex("^Part \\d+ of \\d+").containsMatchIn(video.title)) return video.title
        val said = sessions.firstNotNullOfOrNull { chat -> chat.messages.firstOrNull { !it.isUser && "(vid:${video.video}" in it.text } }?.text ?: return video.title
        return Posts.videosIn(said).firstOrNull { it.first == video.video }?.second?.takeIf { it.startsWith("Part ") } ?: video.title
    }

    /** What happens in a video. A recap keeps the story of each part. */
    private fun storyOf(video: Posts.Video): String {
        val part = Regex("^Part (\\d+) of \\d+").find(titleOf(video))?.groupValues?.get(1)?.toIntOrNull()
        val told = part?.let { n ->
            sessions.firstOrNull { chat -> chat.messages.any { "(vid:${video.video}" in it.text } }
                ?.let { Recap.Saved.of(filesDir, it.id) }?.parts?.optJSONObject(n - 1)?.optString("story")
        }
        return told?.ifBlank { null } ?: Publish.story(video.story)
    }

    /** Whether the video has a thumbnail that is still on the phone. */
    private fun hasThumb(video: Posts.Video) = Pictures.file(this, video.thumb) != null

    /** Gemini makes a thumbnail for each of [videos], one after the other. Returns the answers. The first failure ends it. */
    private suspend fun makeThumbs(videos: List<Posts.Video>, wish: String, details: String): List<String> {
        val made = mutableListOf<String>()
        for ((i, video) in videos.withIndex()) {
            val title = titleOf(video)
            val note = "Making the thumbnail of ${video.id}" + if (videos.size > 1) " (${i + 1} of ${videos.size})" else ""
            val (thumb, why) = thumbFor(video, title, wish, note)
            if (thumb == null) {
                val rest = if (videos.size - i > 1) " Write \"all thumbnails\" in Publish to make the missing ones later." else " Write \"${video.id} thumbnail\" in Publish to try again."
                addStatus("There is no thumbnail for ${video.id} yet. $why".trim() + rest)
                break
            }
            // Read again: it may have been posted in the meantime.
            val now = Posts.find(filesDir, video.id) ?: video
            now.thumb = thumb
            Posts.save(filesDir, now)
            val saved = withContext(Dispatchers.IO) { Pictures.saveToGallery(applicationContext, thumb) } != null
            val size = Pictures.shape(this, thumb)?.let { " \"${it.first}x${it.second}\"" }.orEmpty()
            val text = "**Thumbnail of ${title.replace("*", "")}**\n\n![thumbnail](pic:$thumb$size)\n\nID **${video.id}**" +
                (if (saved) "\n\nSaved on your phone in Pictures/LimeAI." else "")
            addAnswer(text, null, "Gemini", details)
            made += text
        }
        return made
    }

    /** The name of the picture, or null and why there is none. */
    private suspend fun thumbFor(video: Posts.Video, title: String, wish: String, note: String): Pair<String?, String> {
        val engine = EngineConfigStore.IDX_GEMINI
        beginLive(engine)
        setStepNote(note)
        val file = videoFile(video.video) ?: return null to "The video is not on the phone any more."
        val frames = withContext(Dispatchers.IO) {
            Videos.frames(file).mapIndexed { n, frame ->
                val to = workFile("frame-${video.id}-${n + 1}.jpg")
                to.outputStream().use { frame.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
                StagedAttachment(Uri.fromFile(to), to.name, "image/jpeg") to (frame.height > frame.width)
            }
        }
        if (frames.isEmpty()) return null to "The video could not be read."
        val tall = frames[0].second
        if (!attachFiles(engine, frames.map { it.first })) return null to ""
        setStepNote(note)
        var reply = sendAndWaitForReply(engine, Publish.thumbAsk(title, storyOf(video), Publish.partIn(title), tall, wish)) ?: return null to ""
        var best: String? = null
        for (round in 0..1) {
            val id = picturesIn(reply).lastOrNull { !it.video }?.id
            val size = id?.let { Pictures.shape(this, it) }
            if (id != null) best = id
            if (id != null && (size == null || (size.second > size.first) == tall) || round == 1) break
            setStepNote(note)
            reply = sendAndWaitForReply(
                engine,
                if (id == null) "There is no picture in your answer. Create the thumbnail itself now, as a picture."
                else "The picture has the wrong shape. Create the same thumbnail again, ${if (tall) "vertical, 9:16" else "wide, 16:9"}."
            ) ?: break
        }
        return best to if (best != null) "" else "Gemini made no picture. It said: \"${withoutPictures(MarkdownText.readable(reply)).replace(Regex("\\s+"), " ").take(160)}\"."
    }

    /** The thumbnail as a JPEG file with a name, as sites want it. */
    private fun thumbFile(video: Posts.Video): File? {
        val from = Pictures.file(this, video.thumb) ?: return null
        val picture = android.graphics.BitmapFactory.decodeFile(from.path) ?: return null
        val to = workFile("thumbnail-${video.id}.jpg")
        to.outputStream().use { picture.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }
        return to
    }

    /** The thumbnails that the user asks for in a Publish chat. */
    private suspend fun thumbsTurn(asked: Publish.Thumbs): List<String>? {
        val all = Posts.all(filesDir)
        asked.ids.firstOrNull { id -> all.none { it.id == id } }?.let { return answerPublish("There is no video with ID $it.") }
        val videos = if (asked.ids.isNotEmpty()) asked.ids.map { id -> all.first { it.id == id } } else all.filter { videoKept(it.video) && !hasThumb(it) }
        if (videos.isEmpty()) return answerPublish(if (all.isEmpty()) "There are no videos yet." else "All your videos have a thumbnail. For a new one, write its ID and \"thumbnail\".")
        return makeThumbs(videos, asked.wish, "Publish").ifEmpty { null }
    }

    private suspend fun postVideo(order: Publish.Order, goOn: Boolean = false): List<String>? {
        var video = Posts.find(filesDir, order.id!!) ?: return answerPublish("There is no video with ID ${order.id}.")
        val at = order.at
        fun tooLate() = at != null && at.isBefore(java.time.LocalDateTime.now().plusMinutes(Publish.SOONEST_MINUTES - 1))
        val late = "That time is too close now. Write the ID again with a later time."
        if (tooLate()) {
            waiting.remove(thisChat.id)
            closePoster()
            return answerPublish(late)
        }
        if (!facebookSignedIn()) return answerPublish("Sign in to Facebook first: Settings, then Facebook page. Then send the ID again.")
        val file = videoFile(video.video) ?: return answerPublish("The video of ${video.id} is not on the phone any more, so it cannot be posted.")
        if (!order.plain && !hasThumb(video)) {
            if (makeThumbs(listOf(video), "", "Publish").isEmpty()) {
                return answerPublish("Video ${video.id} was not posted, because it has no thumbnail yet. To post it without one, write your message again and add \"without thumbnail\".")
            }
            video = Posts.find(filesDir, video.id) ?: video
        }
        if (video.caption.isBlank() || !Publish.english(video.text)) writeCaption(video)
        if (tooLate()) return answerPublish(late)
        val script = facebookScript()

        posting = true
        setSteps(listOf(ProgressStep("Posting ${video.id} on your page", "", StepState.BUSY)), canSkip = false)
        var keep = false
        try {
            // A page that got stuck is still there, with what was done on it.
            val screen = poster?.takeIf { goOn && it.open && it.tag == video.id } ?: run {
                closePoster()
                if (order.plain) BackPage(this, binding.rootContainer, FACEBOOK_PAGE, DESKTOP_AGENT, video.id).also { poster = it }
                else BackPage(this, binding.rootContainer, FACEBOOK_HOME, DESKTOP_AGENT, video.id, FACEBOOK_SITES).also { poster = it }
            }
            waiting.remove(thisChat.id)
            val videoUri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file, "video-${video.id}.${file.extension}")
            if (!screen.given && screen.files.isEmpty()) screen.file = videoUri
            val pressing = { page: String ->
                // Written down before the button is pressed: if the app dies now, it still asks before a second upload.
                video.posted.add(
                    JSONObject().put("page", page).put("at", System.currentTimeMillis()).put("sure", false)
                        .put("planned", at?.atZone(java.time.ZoneId.systemDefault())?.toInstant()?.toEpochMilli() ?: 0L)
                )
                Posts.save(filesDir, video)
            }
            val result = if (order.plain) FacebookPoster(facebookPage(screen, script)).post(video.text, at, pressing) else {
                val picture = withContext(Dispatchers.IO) { thumbFile(video) }
                screen.files = mapOf("video" to videoUri) + (picture?.let { mapOf("picture" to androidx.core.content.FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", it, it.name)) }.orEmpty())
                ReelPoster(facebookPage(screen, script), settings.facebookPage, settings.aiLabel).post(video.text, at, picture != null, pressing)
            }
            return when (result) {
                is FacebookPoster.Result.Which -> {
                    waiting[thisChat.id] = Waiting.Which(order, result.shown)
                    answerPublish("On which page do I post your videos? Facebook is open as **${result.shown}** now. Write \"yes\" for this one, or the name of your page exactly as Facebook shows it. I keep it in mind for the next time.")
                }
                is FacebookPoster.Result.Done -> {
                    video.posted.last().put("sure", true)
                    Posts.save(filesDir, video)
                    val page = result.page.ifEmpty { "your Facebook page" }
                    answerPublish((if (at == null) "Posted video ${video.id} on **$page**." else "Scheduled video ${video.id} on **$page** for ${Publish.said(at)}.") + "\n\n" + video.text)
                }
                is FacebookPoster.Result.Unsure -> {
                    val picture = picture(screen)
                    answerPublish("I pressed ${if (at == null) "Publish" else "Schedule"} for video ${video.id} on **${result.page.ifEmpty { "your page" }}**, but Facebook did not confirm it. Look at your page before you send it again.$picture")
                }
                is FacebookPoster.Result.Stopped -> {
                    keep = screen.open
                    stuck(order, screen, result.why)
                }
            }
        } finally {
            posting = false
            // The stop button ends up here too.
            if (!keep) closePoster()
        }
    }

    private fun facebookScript() = assets.open("facebook.js").bufferedReader().use { it.readText() }

    /** Shows where the page stands, and keeps it for what the user says next. */
    private suspend fun stuck(order: Publish.Order, screen: BackPage, why: String): List<String> {
        if (!screen.open) return answerPublish("$why\n\nSend the ID again to start over.")
        val things = facebookPage(screen, facebookScript()).run("list")?.optJSONArray("things") ?: org.json.JSONArray()
        val about = facebookPage(screen, facebookScript()).run("about")?.optString("text").orEmpty()
        val here = facebookPage(screen, facebookScript()).run("here")?.optString("text").orEmpty()
        val picture = picture(screen)
        waiting[thisChat.id] = Waiting.Stuck(order, things)
        return answerPublish("$why${if (here.isBlank()) "" else "\n\n$here"}$picture\n\nTell me what to do on this page, or write \"continue\" or \"cancel\".", about.ifBlank { "Publish" })
    }

    /** One step on the page as the user says it. */
    private suspend fun tellPage(state: Waiting.Stuck, wish: String): List<String>? {
        val screen = poster?.takeIf { it.open && it.tag == state.order.id } ?: run {
            waiting.remove(thisChat.id)
            return answerPublish("The Facebook page is closed. Send the ID again.")
        }
        val engine = EngineConfigStore.IDX_GEMINI
        beginLive(engine)
        setStepNote("Reading what you want")
        val step = sendAndWaitForReply(engine, Publish.stepAsk(state.things, wish))?.let(Publish::stepIn)
            ?: return answerPublish("I did not understand what to press. Say it with the words on the button.")
        val n = step.optInt("n", -1)
        val label = (0 until state.things.length()).map { state.things.getJSONObject(it) }.firstOrNull { it.optInt("n") == n }?.optString("label").orEmpty()
        val what = step.optString("do")
        if (what != "tap" && what != "type") return answerPublish("I did nothing. ${step.optString("why")}".trim())
        if (label.isBlank() && what == "tap") return answerPublish("I did not find that on the page.")
        if (Publish.forbidden(label)) return answerPublish("I do not press \"$label\". That can cost money or remove something. Do it yourself in Settings, Facebook page.")
        val page = facebookPage(screen, facebookScript())
        if (Regex("^(Publish|Schedule|Post|Share|Share now|Schedule (post|reel))$").matches(label)) {
            val video = Posts.find(filesDir, state.order.id!!)
            video?.posted?.add(JSONObject().put("page", "").put("at", System.currentTimeMillis()).put("sure", false).put("planned", 0L))
            video?.let { Posts.save(filesDir, it) }
        }
        val done = page.tap("#$n")
        if (done && what == "type") {
            page.pause(500)
            page.run("mark", "#$n")
            page.pause(500)
            page.run("fill", org.json.JSONArray().put("#$n").put(step.optString("text")).toString())
        }
        page.pause(3000)
        return stuck(state.order, screen, if (done) "Done: ${if (what == "tap") "I pressed" else "I wrote into"} \"$label\". This is the page now." else "I could not press \"$label\".")
    }

    /** A picture of the Facebook page for the chat. */
    private suspend fun picture(screen: BackPage): String {
        val shot = screen.shot() ?: return ""
        val name = withContext(Dispatchers.IO) {
            val bytes = java.io.ByteArrayOutputStream().also { shot.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
            Pictures.save(applicationContext, bytes)
        } ?: return ""
        return "\n\n![Facebook](pic:$name)"
    }

    private fun facebookPage(screen: BackPage, script: String) = object : FacebookPoster.Page {
        private val web get() = screen.web

        override suspend fun run(job: String, arg: String): JSONObject? {
            val wv = web ?: return null
            return evalJson(wv, "($script)(${JSONObject.quote(job)}, ${JSONObject.quote(arg)})")
        }

        override suspend fun tap(name: String): Boolean {
            // Twice: the first brings it into view, and the place is read when the page stands still.
            if (run("spot", name)?.optBoolean("found") != true) return false
            delay(500)
            val at = run("spot", name) ?: return false
            val x = at.optDouble("x", -1.0)
            val y = at.optDouble("y", -1.0)
            if (!at.optBoolean("found") || x !in 0.0..1.0 || y !in 0.0..1.0) return false
            web?.tapAt(x, y) ?: return false
            return true
        }

        override suspend fun keys(text: String) {
            val wv = web ?: return
            wv.requestFocus()
            val map = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD)
            for (c in text) {
                val events = if (c == '\t' || c == '\n') null else map.getEvents(charArrayOf(c))
                if (events != null) events.forEach { wv.dispatchKeyEvent(it) }
                else for (action in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) {
                    wv.dispatchKeyEvent(android.view.KeyEvent(action, if (c == '\n') android.view.KeyEvent.KEYCODE_ENTER else android.view.KeyEvent.KEYCODE_TAB))
                }
                delay(60)
            }
        }

        override val given get() = screen.given
        override fun hand(what: String) = screen.hand(what)
        override val open get() = screen.open
        override suspend fun pause(ms: Long) = delay(ms)
        override fun note(text: String) = setStepNote(text)
    }

    /** Facebook as a computer shows it: only there can a page plan its videos ahead. */
    private fun openFacebook() {
        webScreen?.close()
        chatAdapter.pauseVideo()
        webScreen = WebScreen(this, FACEBOOK_PAGE, "Facebook page", !shownInNightMode, DESKTOP_AGENT, webHost, FACEBOOK_SITES)
    }

    private fun facebookSignedIn() = CookieManager.getInstance().getCookie("https://www.facebook.com").orEmpty().contains("c_user=")

    private val webHost = object : WebScreen.Host {
        override fun watch(web: AwakeWebView, wanted: () -> Boolean) = watchFiles(web, wanted)

        override fun download(web: WebView, url: String, userAgent: String, disposition: String?, mimeType: String?) =
            if (url.startsWith("blob:") || url.startsWith("data:")) fetchInPage(web, url) else downloadFromPage(url, userAgent, disposition, mimeType)

        override fun pickFiles(callback: ValueCallback<Array<Uri>>) = previewHost.pickFiles(callback)

        override fun say(text: String) = toast(text)

        override fun closed() {
            webScreen = null
            CookieManager.getInstance().flush()
            renderSettings()
        }
    }

    /** Opens the app or document [title] that [engine] made in the open chat. It runs on the AI's own page. */
    private fun openApp(engine: Int, title: String) {
        if (frontPage(engine).run != null) toast("Open it when this answer is done")
        else openOnPage(engine, title, "") { JsOrchestratorEngine.buildOpenAppJs(title, it) }
    }

    private fun startNewChat(project: Project? = null) {
        binding.drawerLayout.closeDrawers()
        val projectId = project?.id.orEmpty()
        // No new comparisons are started.
        if (settings.mode == MODE_COMPARE) {
            settings.mode = MODE_TEAM
            renderMode()
        }
        if (currentSession.messages.isEmpty() && currentSession.mode == settings.mode) {
            currentSession.projectId = projectId
            renderChatProject()
            return
        }
        val fresh = freshSession().also { it.projectId = projectId }
        sessions.add(0, fresh)
        openSession(fresh)
    }

    /** Opens a chat of any mode, and the mode with it. */
    private fun openChat(session: ChatSession) {
        if (session !== currentSession) {
            settings.mode = session.mode
            if (session.mode >= 0) settings.lastSingle = session.mode
            openSession(session)
            renderMode()
            catchUp()
        }
        showChatLayer()
        binding.drawerLayout.closeDrawers()
    }

    private fun chatMenu(session: ChatSession) {
        val project = projectScreens.find(session.projectId)
        val items = listOfNotNull(
            "Rename" to { renameSession(session) },
            (if (session.pinned) "Unpin" else "Pin") to { session.pinned = !session.pinned; chatsChanged() },
            (if (project == null) "Add to project" else "Move to another project") to { moveChat(session) },
            project?.let { "Remove from ${it.name}" to { putInProject(session, null) } },
            "Delete" to { deleteSession(session) }
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(session.title)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    private fun chatsChanged() {
        saveSessions()
        renderHistory()
        renderChatProject()
        if (binding.projectsLayer.root.isVisible) projectScreens.render()
    }

    private fun moveChat(session: ChatSession) {
        val choices = projectScreens.projects.filter { !it.archived && it.id != session.projectId }
        MaterialAlertDialogBuilder(this)
            .setTitle("Move to project")
            .setItems((choices.map { it.name } + "New project").toTypedArray()) { _, which ->
                val chosen = choices.getOrNull(which)
                if (chosen != null) putInProject(session, chosen) else projectScreens.create { putInProject(session, it) }
            }
            .show()
    }

    private fun putInProject(session: ChatSession, project: Project?) {
        session.projectId = project?.id.orEmpty()
        project?.let(projectScreens::touch)
        chatsChanged()
        toast(if (project == null) "Removed from the project" else "Moved to ${project.name}")
    }

    private fun renderChatProject() {
        val project = projectScreens.find(currentSession.projectId)
        binding.tvChatProject.isVisible = project != null
        binding.tvChatProject.text = project?.name
    }

    // ---------------------------------------------------------------- projects

    private val projectHost = object : ProjectScreens.Host {
        override fun chatsOf(project: Project) =
            sessions.filter { it.projectId == project.id && it.messages.isNotEmpty() }.sortedByDescending { it.updatedAt }

        override fun newChat(project: Project) {
            startNewChat(project)
            showChatLayer()
        }

        override fun openChat(session: ChatSession) = this@MainActivity.openChat(session)
        override fun chatMenu(session: ChatSession) = this@MainActivity.chatMenu(session)
        override fun closeProjects() = showChatLayer()

        override fun projectsChanged() {
            renderHistory()
            renderChatProject()
        }

        override fun projectDeleted(project: Project) {
            sessions.filter { it.projectId == project.id }.forEach { it.projectId = "" }
            saveSessions()
        }

        override fun pickFiles() {
            try {
                projectFilePicker.launch(filePickerIntent())
            } catch (_: ActivityNotFoundException) {
                toast("No file picker found on this phone")
            }
        }
    }

    private fun addToProject(project: Project, uris: List<Uri>) {
        mainScope.launch {
            val added = withContext(Dispatchers.IO) {
                uris.map { uri ->
                    val meta = resolveFileMeta(uri)
                    meta.name to ProjectStore.add(applicationContext, project, uri, meta.name, meta.mimeType)
                }
            }
            projectScreens.filesAdded(project, added.mapNotNull { it.second })
            val missed = added.filter { it.second == null }.joinToString(", ") { it.first }
            if (missed.isNotEmpty()) toast("Not added: $missed. A file can have up to 20 MB.")
        }
    }

    /** What an AI has to get with the next message, because it does not know the project yet. */
    private class ProjectNews(val note: String = "", val files: List<StagedAttachment> = emptyList())

    private fun seenProjects() = try {
        JSONObject(thisChat.projectSeen.ifEmpty { "{}" })
    } catch (_: org.json.JSONException) {
        JSONObject()
    }

    private suspend fun projectNews(engine: Int): ProjectNews {
        val project = projectScreens.find(thisChat.projectId) ?: return ProjectNews()
        if (!project.hasKnowledge || seenProjects().optString("$engine") == project.version()) return ProjectNews()
        val knowledge = withContext(Dispatchers.IO) { ProjectStore.knowledge(this@MainActivity, project) }
        if (knowledge.skipped.isNotEmpty()) addStatus("Too many files for one message. Left out: ${knowledge.skipped.joinToString(", ")}.")
        return ProjectNews(project.note(), knowledge.files.map { (file, name, mime) -> StagedAttachment(Uri.fromFile(file), name, mime) })
    }

    private fun projectSeenBy(engine: Int) {
        val project = projectScreens.find(thisChat.projectId) ?: return
        thisChat.projectSeen = seenProjects().put("$engine", project.version()).toString()
        projectScreens.touch(project)
    }

    private fun renameSession(session: ChatSession) = askForText("Rename chat", session.title, "Title") {
        if (it.isNotEmpty()) {
            session.title = it
            session.named = true
        }
        chatsChanged()
    }

    private fun deleteSession(session: ChatSession) = askToDelete(session.title, session, session.accountChats.toMap())

    /** [remote] are the chats in the user's accounts that go as well, by number of the AI. */
    private fun askToDelete(title: String, session: ChatSession?, remote: Map<Int, String>) {
        val accounts = remote.keys.sorted().joinToString(" and ") { engines[it].name }
        val answered = session?.messages.orEmpty().map { it.engine }.filter { it >= 0 }.toSet() +
            listOfNotNull(session?.mode?.takeIf { it >= 0 })
        val kept = (answered - remote.keys).sorted().joinToString(" and ") { engines[it].name }
        val message = listOf(
            title,
            if (accounts.isEmpty()) "" else "This also deletes it from your $accounts account. It cannot be brought back.",
            if (kept.isEmpty()) "" else "Your $kept account keeps its copy."
        ).filter { it.isNotEmpty() }.joinToString("\n\n")
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete this chat?")
            .setMessage(message)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                if (session != null) runsOf(session).forEach(::stop)
                if (session != null && session === currentSession) startNewChat()
                if (remote.isEmpty()) forget(session) else deleteEverywhere(title, session, remote)
            }
            .show()
    }

    private fun forget(session: ChatSession?) {
        sessions.remove(session)
        session?.let { unseen -= it.id }
        chatsChanged()
    }

    private fun deleteEverywhere(title: String, session: ChatSession?, remote: Map<Int, String>) {
        deleting += remote.values
        renderHistory()
        mainScope.launch {
            val failed = mutableMapOf<Int, String>()
            var why = ""
            for ((engine, id) in remote) {
                val script = if (engine == EngineConfigStore.IDX_GEMINI) JsOrchestratorEngine.buildDeleteGeminiChatJs(id) else AccountJs.delete(engine, id)
                val o = pageJob(engine, script)
                if (o?.optString("state") == "OK") {
                    session?.accountChats?.remove(engine)
                    settings.saveRecentChats(engine, settings.recentChats(engine).filter { it.id != id })
                } else {
                    failed[engine] = id
                    why += if (o?.optString("state") == "SIGNED_OUT") "Sign in to ${engines[engine].name} under AI accounts first. "
                    else "${engines[engine].name} did not delete it (${o?.optString("code").orEmpty().ifEmpty { "no answer" }}). "
                }
            }
            deleting -= remote.values.toSet()
            if (failed.isEmpty()) {
                forget(session)
                toast("Chat deleted")
                return@launch
            }
            saveSessions()
            renderHistory()
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("Not deleted")
                .setMessage("$title\n\n${why.trim()}")
                .setNegativeButton("Cancel", null)
                .apply { if (session != null) setNeutralButton("Remove from LimeAI only") { _, _ -> forget(session) } }
                .setPositiveButton("Try again") { _, _ -> deleteEverywhere(title, session, failed) }
                .show()
        }
    }

    private fun deleteAllChats() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete all chats?")
            .setMessage("This removes every chat saved in LimeAI. Chats in your ChatGPT, Gemini, Claude and Muse accounts stay there.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete all") { _, _ ->
                runs.toList().forEach(::stop)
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

    private fun savePicture(id: String) = withBest(id) { best ->
        mainScope.launch {
            val done = withContext(Dispatchers.IO) { Pictures.saveToGallery(applicationContext, best) }
            if (done != null) Toast.makeText(this@MainActivity, done, Toast.LENGTH_LONG).show() else shareBest(best)
        }
    }

    /** What was found for the small pictures of this run of the app. The same number when there is no bigger one. */
    private val bestPictures = mutableMapOf<String, String>()

    /** Gives [action] the picture, and first looks for the original when the app only has a small copy. */
    private fun withBest(id: String, action: (String) -> Unit) {
        val (w, h) = Pictures.shape(this, id) ?: (0 to 0)
        val found = bestPictures[id]?.takeIf { Pictures.file(this, it) != null }
        val message = currentSession.messages.lastOrNull { !it.isUser && "(pic:$id" in it.text }
        if (found != null || maxOf(w, h) !in 1..SMALL_PICTURE || message == null || runOf(currentSession)?.quiet == false) return action(found ?: id)
        var job: Job? = null
        var over = false
        fun finish(best: String) {
            if (over) return
            over = true
            job?.cancel()
            action(best)
        }
        val wait = MaterialAlertDialogBuilder(this).setTitle("Getting the full quality").setMessage("One moment")
            .setPositiveButton("Use this size") { _, _ -> finish(id) }.setNegativeButton("Cancel", null)
            .setOnDismissListener { if (!over) { over = true; job?.cancel() } }.show()
        job = mainScope.launch {
            var best: String? = null
            withTimeoutOrNull(60_000) { again { findPicture(id)?.also { best = it.name } } }
            if (over) return@launch
            bestPictures[id] = best ?: id
            job = null
            finish(best ?: id)
            wait.dismiss()
            if (best != null) chatAdapter.notifyItemRangeChanged(0, chatAdapter.itemCount)
        }
    }

    /** Looks for picture [id] on the page of its AI again, and puts a bigger copy into the chat. */
    private suspend fun findPicture(id: String): File? {
        val session = thisChat
        val at = session.messages.indexOfLast { !it.isUser && "(pic:$id" in it.text }
        val message = session.messages.getOrNull(at) ?: return null
        val engine = message.engine
        if (!knownAt(session, engine)) return null
        // Only Muse shows which answer belongs to which message.
        if (engine != EngineConfigStore.IDX_EXTRA && session.messages.drop(at + 1).any { it.engine == engine }) return null
        val (w, h) = Pictures.shape(this, id) ?: return null
        val all = IN_PICTURE.findAll(message.text).map { it.groupValues[1] }.toList()
        val asked = session.messages.take(at).lastOrNull { it.isUser }?.text.orEmpty().substringBefore(ChatAdapter.ATTACHED)
        val wv = readyPage(engine) ?: return null
        repeat(15) {
            delay(800)
            val there = PAGE_PICTURE.findAll(readSnapshot(wv, engine, anchorOf(asked)).text).toList()
            // The places only say something when the page shows as many as the chat has.
            if (there.size != all.size) return@repeat
            val bytes = pictureFrom(wv, there[all.indexOf(id)].groupValues[2]) ?: return null
            val (nw, nh) = Pictures.size(bytes) ?: return null
            if (nw.toLong() * nh <= w.toLong() * h || kotlin.math.abs(nw.toDouble() / nh / (w.toDouble() / h) - 1) > 0.03) return null
            val name = withContext(Dispatchers.IO) { Pictures.save(this@MainActivity, bytes) } ?: return null
            val now = session.messages.indexOfFirst { it.id == message.id }
            if (now < 0) return null
            session.messages[now] = session.messages[now].let { it.copy(text = it.text.replace("(pic:$id", "(pic:$name")) }
            if (session === currentSession) chatMessages.indexOfFirst { it.id == message.id }.takeIf { it >= 0 }?.let { chatMessages[it] = session.messages[now] }
            saveSessions()
            return Pictures.file(this, name)
        }
        return null
    }

    private fun showPicture(id: String, name: String) {
        if (Pictures.file(this, id) == null) return
        val dialog = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar)
        val v = DialogPictureBinding.inflate(layoutInflater)
        // As many points as the picture has, for looking closer.
        Pictures.show(v.ivPicture, id, 4096, 4096, fill = false)
        v.ivPicture.contentDescription = name.ifEmpty { "Picture" }
        v.btnClosePicture.setOnClickListener { dialog.dismiss() }
        v.ivPicture.setOnClickListener { v.pictureButtons.isVisible = !v.pictureButtons.isVisible }
        v.btnSavePicture.setOnClickListener { savePicture(id) }
        v.btnSharePicture.setOnClickListener { sharePicture(id) }
        dialog.setContentView(v.root)
        dialog.show()
    }

    private fun sharePicture(id: String) = withBest(id, ::shareBest)

    private fun shareBest(id: String) {
        val file = Pictures.file(this, id) ?: return
        mainScope.launch {
            val copy = withContext(Dispatchers.IO) {
                try {
                    val type = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        .also { android.graphics.BitmapFactory.decodeFile(file.path, it) }.outMimeType ?: "image/png"
                    File(cacheDir, "LimeAI-picture.${type.substringAfter('/').replace("jpeg", "jpg")}").also { file.copyTo(it, overwrite = true) } to type
                } catch (_: java.io.IOException) {
                    null
                }
            } ?: return@launch
            share(copy.first, copy.second)
        }
    }

    /** Gives [action] the video, and loads it first if the phone does not have it any more. */
    private fun withVideo(id: String, action: (File) -> Unit) {
        Videos.file(this, id)?.let {
            // The ones that were used last stay the longest.
            it.setLastModified(System.currentTimeMillis())
            action(it)
            return
        }
        if (currentSession.messages.any { id in it.media }) return videoIsGone(id, "", action)
        val name = engines.getOrNull(currentSession.messages.firstOrNull { id in it.text }?.engine ?: -1)?.name ?: "its AI"
        var job: Job? = null
        val wait = MaterialAlertDialogBuilder(this).setTitle("Loading the video").setMessage("One moment")
            .setNegativeButton("Cancel", null).setOnDismissListener { job?.cancel() }.show()
        job = mainScope.launch {
            val part = { it: Int -> if (it > 0) wait.setMessage("$it%") }
            Videos.why.remove(id)
            val file = (if (Videos.hasLinks(this@MainActivity, id)) loadVideo(id, part) else null) ?: run {
                wait.setMessage("Getting it again from $name")
                videoAgain(id, part)
            }
            job = null
            wait.dismiss()
            chatAdapter.notifyItemRangeChanged(0, chatAdapter.itemCount)
            if (file != null) {
                tidyStorage(keep = file)
                action(file)
            } else videoIsGone(id, Videos.why[id].orEmpty(), action)
        }
    }

    private fun videoIsGone(id: String, why: String, action: (File) -> Unit) {
        if (currentSession.messages.any { id in it.media }) {
            MaterialAlertDialogBuilder(this)
                .setTitle("The copy in the app is gone")
                .setMessage("The app makes room now and then. The video that you sent is still where you picked it on your phone.")
                .setPositiveButton("Close", null).show()
            return
        }
        val engine = currentSession.messages.firstOrNull { id in it.text }?.engine ?: -1
        val name = engines.getOrNull(engine)?.name ?: "The AI"
        MaterialAlertDialogBuilder(this)
            .setTitle("The video could not be loaded")
            .setMessage(
                if (why.startsWith(Pictures.OFFLINE)) "Your phone has no internet connection right now."
                else "$name did not give the video file to the app. The video is still safe in this chat on $name's own page, and you can play it there." +
                    if (why.isEmpty()) "" else "\n\nReason: $why"
            )
            .setNegativeButton("Close", null)
            .setNeutralButton("Try again") { _, _ -> withVideo(id, action) }
            .apply {
                if (engine >= 0) setPositiveButton("Open $name") { _, _ ->
                    showChatOn(frontPage(engine))
                    showEngineLayer(engine)
                }
            }
            .show()
    }

    private val videoHost = object : VideoCard.Host {
        override fun withVideo(id: String, action: (File) -> Unit) = this@MainActivity.withVideo(id, action)
        override fun saveVideo(id: String) = this@MainActivity.saveVideo(id)
        override fun cannotPlay() = toast("This phone cannot play the video. Download it and try another player.")
        override fun started(card: VideoCard) = chatAdapter.videoStarted(card)
        override fun fullScreen(id: String, name: String, at: Int, muted: Boolean, back: (Int, Boolean) -> Unit) = withVideo(id) { file ->
            VideoPlayer(
                this@MainActivity, file, name, at, muted,
                onSave = { saveVideo(id) }, onShare = { shareVideo(file) }, onProblem = ::cannotPlay, onClose = back
            ).show()
        }
    }

    private fun saveVideo(id: String) = withVideo(id) { file ->
        mainScope.launch {
            val done = withContext(Dispatchers.IO) { Videos.saveToGallery(applicationContext, file) }
            if (done != null) Toast.makeText(this@MainActivity, done, Toast.LENGTH_LONG).show() else shareVideo(file)
        }
    }

    private fun shareVideo(file: File) = share(file, Videos.typeOf(file))

    private fun share(file: File, type: String, name: String = file.name) {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file, name)
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri("", uri)
        startActivity(Intent.createChooser(send, "Save or share"))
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
        binding.drawerNewChat.setOnClickListener { startNewChat() }
        binding.drawerAccounts.setOnClickListener { showEngineLayer(activeEngine) }
        binding.btnDrawerSettings.setOnClickListener { showSettingsLayer() }
        binding.btnDrawerNewChat.setOnClickListener { startNewChat() }
        binding.drawerProjects.setOnClickListener { showProjects() }
        binding.drawerGallery.setOnClickListener { showGallery() }
        binding.pinnedHeader.setOnClickListener {
            pinnedClosed = !pinnedClosed
            renderHistory()
        }
        binding.btnRefreshChats.setOnClickListener {
            if (front.getOrNull(settings.mode)?.run != null) toast("The list can be refreshed when this answer is done")
            else refreshAccountChats(force = true)
        }
        binding.drawerLayout.setScrimColor(color(R.color.scrim))
        binding.etSearch.doAfterTextChanged { renderHistory() }
        binding.drawerLayout.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerOpened(drawerView: View) {
                if (searchOnOpen) {
                    binding.etSearch.requestFocus()
                    (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(binding.etSearch, InputMethodManager.SHOW_IMPLICIT)
                } else hideKeyboard()
                searchOnOpen = false
                refreshAccountChats(force = false)
            }

            override fun onDrawerClosed(drawerView: View) {
                binding.etSearch.text?.clear()
                binding.etSearch.clearFocus()
                chatsShown = CHATS_SHOWN
                renderHistory()
                hideKeyboard()
            }
        })
    }

    /**
     * Each mode lists only its own chats. A single AI shows the newest chats of the user's account
     * there, and then the ones that only LimeAI has. Muse has one lasting chat, so it has no such list.
     */
    private fun renderHistory() {
        val query = binding.etSearch.text?.toString()?.trim().orEmpty()
        val engine = settings.mode
        val account = engine in ACCOUNT_ENGINES
        binding.accountSection.isVisible = account
        binding.historyList.removeAllViews()
        binding.accountList.removeAllViews()
        renderPinned(query)

        var shown = sessions
            .filter { (it.mode == engine || engine == MODE_TEAM && it.mode == MODE_COMPARE) && it.messages.isNotEmpty() && !it.pinned }
            .filter { s -> query.isEmpty() || s.title.contains(query, true) || s.messages.any { it.text.contains(query, true) } }
            .sortedByDescending { it.updatedAt }
        if (account) {
            binding.tvAccountHeader.text = getString(R.string.account_header, engines[engine].name)
            val chats = settings.recentChats(engine)
            val ids = chats.map { it.id }.toSet()
            val listed = shown.filter { accountIdOf(it, engine) in ids }
            // Written after the list was read, or just before it, when the account did not have them yet.
            val newer = (shown - listed.toSet()).filter { runOf(it) != null || it.id in unseen || accountListAt[engine] > 0 && it.updatedAt > accountListAt[engine] - 600_000 }
            newer.forEach { binding.accountList.addView(chatRow(it)) }
            val rows = chats.map { it to sessionFor(engine, it.id) }.filter { (chat, known) ->
                known?.pinned != true && (query.isEmpty() || chat.title.contains(query, true) || known in listed)
            }
            rows.forEach { (chat, known) -> binding.accountList.addView(accountRow(engine, chat, known)) }
            val note = accountListNote.ifEmpty { if (newer.isEmpty() && rows.isEmpty() && query.isNotEmpty()) "No chats found" else "" }
            if (note.isNotEmpty()) binding.accountList.addView(drawerNote(note))
            shown = shown - listed.toSet() - newer.toSet()
            // The Gemini list is meant to be the one of the account. The rest is found by searching.
            if (engine == EngineConfigStore.IDX_GEMINI && query.isEmpty() && chats.isNotEmpty()) shown = shown.filter { accountIdOf(it, engine) == null }
        }
        binding.tvHistoryHeader.isVisible = !account || shown.isNotEmpty()
        binding.historyList.isVisible = binding.tvHistoryHeader.isVisible
        binding.tvHistoryHeader.text = if (account) "Older in LimeAI" else getString(R.string.chats_header, modeName(engine))
        if (account && shown.isEmpty()) return
        val part = if (shown.size <= chatsShown + 2) shown else shown.take(chatsShown)
        part.forEach { binding.historyList.addView(chatRow(it)) }
        if (part.size < shown.size) binding.historyList.addView(drawerRow("Show more", false) {
            chatsShown += 50
            renderHistory()
        }.apply { setTextColor(color(R.color.muted)) })
        if (shown.isEmpty()) {
            binding.historyList.addView(drawerNote(if (query.isEmpty()) "Your chats will appear here" else "No chats found"))
        }
    }

    private fun chatRow(s: ChatSession) = drawerRow(s.title, s === currentSession, inProject = projectScreens.find(s.projectId) != null) { openChat(s) }.apply {
        showState(s)
        setOnLongClickListener { chatMenu(s); true }
        if (s.accountChats.values.any { it in deleting }) fadeOut()
    }

    /** A chat of the user's account. [known] is the same chat in LimeAI, if it was opened here before. */
    private fun accountRow(engine: Int, chat: AccountChat, known: ChatSession?): TextView {
        val title = if (known?.named == true) known.title else chat.title
        val inProject = known != null && projectScreens.find(known.projectId) != null
        return drawerRow(title, known != null && known === currentSession, inProject) { openAccountChat(engine, chat) }.apply {
            known?.let { showState(it) }
            setOnLongClickListener {
                if (known != null) {
                    // Opened from the list, so this is surely the right chat to delete.
                    known.accountChats[engine] = chat.id
                    chatMenu(known)
                } else MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(title)
                    .setItems(arrayOf("Open", "Delete")) { _, which ->
                        if (which == 0) openAccountChat(engine, chat) else askToDelete(title, null, mapOf(engine to chat.id))
                    }
                    .show()
                true
            }
            if (chat.id in deleting) fadeOut()
        }
    }

    /** Moving dots on a chat that is working, and a still one on a chat with an answer to look at. */
    private fun TextView.showState(chat: ChatSession) {
        val working = runOf(chat) != null
        if (!working && chat.id !in unseen) return
        val sign = if (working) OrbitDrawable(color(R.color.ink), resources.displayMetrics.density)
        else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color(R.color.accent)); setSize(dp(8), dp(8)) }
        compoundDrawableTintList = null
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, sign, null)
        compoundDrawablePadding = dp(12)
        contentDescription = "${chat.title}, ${if (working) "working" else "new answer"}"
    }

    private fun TextView.fadeOut() {
        alpha = 0.4f
        isEnabled = false
    }

    /** Starred projects and pinned chats, of every mode. */
    private fun renderPinned(query: String) {
        val projects = projectScreens.projects.filter { it.starred && !it.archived && it.name.contains(query, true) }
        val chats = sessions.filter { it.pinned && it.messages.isNotEmpty() && it.title.contains(query, true) }.sortedByDescending { it.updatedAt }
        binding.pinnedHeader.isVisible = projects.isNotEmpty() || chats.isNotEmpty()
        binding.pinnedList.isVisible = binding.pinnedHeader.isVisible && !pinnedClosed
        binding.ivPinned.rotation = if (pinnedClosed) -90f else 0f
        binding.pinnedList.removeAllViews()
        projects.forEach { p ->
            binding.pinnedList.addView(drawerRow(p.name, false) { showProjects(p) }.apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_project, 0, 0, 0)
                compoundDrawablePadding = dp(18)
            })
        }
        chats.forEach { binding.pinnedList.addView(chatRow(it)) }
    }

    private fun drawerRow(title: String, selected: Boolean, inProject: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        if (inProject) {
            // The sign of a project, so that its chats stand out.
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_project, 0)
            compoundDrawableTintList = ContextCompat.getColorStateList(context, R.color.muted)
            compoundDrawablePadding = dp(12)
            contentDescription = "$title, in a project"
        }
        text = title
        textSize = 16f
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(50)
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

    // ---------------------------------------------------------------- chats from the user's accounts

    private fun accountIdOf(session: ChatSession, engine: Int): String? =
        session.accountChats[engine] ?: chatIdIn(engine, session.engineUrls.getOrNull(engine).orEmpty())

    private fun sessionFor(engine: Int, id: String) = sessions.firstOrNull { it.mode == engine && accountIdOf(it, engine) == id }

    /** Runs a script that works on the page for a while, and returns its result. */
    private suspend fun pageJob(engine: Int, script: String): JSONObject? {
        var o: JSONObject? = null
        for (tick in 0 until 110) {
            o = web(engine)?.let { evalJson(it, script) }
            val state = o?.optString("state").orEmpty()
            if (state.isNotEmpty() && state != "LOADING" && state != "RUNNING") return o
            if (state != "RUNNING" && tick > 12 && engineStates[engine] == EngineState.SIGN_IN) return JSONObject().put("state", "SIGNED_OUT")
            delay(400)
        }
        return o
    }

    private fun refreshAccountChats(force: Boolean) {
        val engine = settings.mode
        if (engine !in ACCOUNT_ENGINES || front[engine]?.run != null) return
        if (accountListJob?.isActive == true) return
        if (!force && !accountListOld && System.currentTimeMillis() - accountListAt[engine] < 60_000) return
        val name = engines[engine].name
        accountListJob = mainScope.launch {
            accountListNote = "Loading"
            renderHistory()
            var found: List<AccountChat>? = null
            var signIn = false
            // Shown with the error, so that a screenshot tells which way failed.
            var requestCode = "LOADING"
            var menuCode = ""
            for (attempt in 0 until 30) {
                // Never open the page's menu while a message is being typed into it.
                if (front[engine]?.run != null) break
                val wv = web(engine)
                if (wv == null) {
                    delay(1000)
                    continue
                }
                if (requestCode in listOf("LOADING", "RUNNING")) {
                    val o = evalJson(wv, if (engine == EngineConfigStore.IDX_GEMINI) JsOrchestratorEngine.buildRequestGeminiChatsJs(ACCOUNT_CHATS) else AccountJs.list(engine, ACCOUNT_CHATS))
                    requestCode = o?.optString("state").orEmpty().ifEmpty { "LOADING" }
                    if (requestCode == "FAILED") requestCode = o?.optString("code").orEmpty()
                    if (requestCode == "OK" || requestCode == "NONE") {
                        found = parseChats(o)
                        break
                    }
                    signIn = requestCode == "SIGNED_OUT"
                    if (signIn) break
                } else if (engine != EngineConfigStore.IDX_GEMINI) break
                else {
                    val o = evalJson(wv, JsOrchestratorEngine.buildListGeminiChatsJs(ACCOUNT_CHATS))
                    menuCode = o?.optString("state").orEmpty()
                    if (menuCode == "OK") {
                        found = parseChats(o)
                        break
                    }
                }
                if (attempt > 3 && engineStates[engine] == EngineState.SIGN_IN) {
                    signIn = true
                    break
                }
                delay(700)
            }
            if (found != null) {
                settings.saveRecentChats(engine, found)
                accountListAt[engine] = System.currentTimeMillis()
                accountListOld = false
            }
            accountListNote = when {
                found != null -> if (found.isEmpty()) "No chats in your $name account yet" else ""
                signIn -> "Sign in to $name under AI accounts to see your chats"
                front[engine]?.run != null -> ""
                else -> "Could not read your $name chats. Tap Refresh to try again. (${"$requestCode $menuCode".trim()})"
            }
            if (signIn) settings.saveRecentChats(engine, emptyList())
            renderHistory()
        }
    }

    private fun parseChats(o: JSONObject?): List<AccountChat> {
        val arr = o?.optJSONArray("chats") ?: return emptyList()
        return (0 until arr.length()).map {
            val c = arr.getJSONObject(it)
            AccountChat(c.getString("id"), c.getString("title"), c.getString("url"))
        }
    }

    /** Opens the chat on the AI's page, then copies its messages here. */
    private fun openAccountChat(engine: Int, chat: AccountChat) {
        accountListJob?.cancel()
        accountListNote = ""
        binding.drawerLayout.closeDrawers()
        val session = sessionFor(engine, chat.id) ?: freshSession().also {
            it.title = chat.title
            sessions.add(0, it)
        }
        if (session.engineUrls.getOrNull(engine)?.let { chatIdIn(engine, it) } != chat.id) session.engineUrls[engine] = chat.url
        session.accountChats[engine] = chat.id
        openSession(session)
        showChatLayer()
        val name = engines[engine].name
        val mine = ownOf(session, engine)
        if (runOf(session) != null) return
        // Already here, so it can be read and answered while the page is asked for news.
        if (mine.isNotEmpty()) readNews(engine, chat.id, session)
        else launchTask(quiet = true) {
            claim(engine)
            setSteps(listOf(ProgressStep("Loading chat from $name", chat.title, StepState.BUSY)), canSkip = false)
            val loaded = readHistory(engine, chat.id)
            if (loaded.isEmpty()) addStatusOnce("$name did not show this chat. Check AI accounts, then open it again.")
            else {
                takeOver(session, mine, loaded)
                mainScope.launch { showOpenQuestion(engine, session) }
            }
        }
    }

    /** The part of a chat that this AI knows. The rest are answers of others to the same question. */
    private fun ownOf(session: ChatSession, engine: Int) = session.messages.filter { !it.isStatus && (it.group == 0L || it.engine == engine) }

    /** What was written here has its pictures and files, so only the rest is taken from the account. */
    private fun takeOver(session: ChatSession, mine: List<ChatMessage>, loaded: List<ChatMessage>) {
        // The account does not have the names of the files in the text.
        fun start(m: ChatMessage) = m.text.substringBefore(ChatAdapter.ATTACHED).trim().take(40)
        val known = mine.isNotEmpty() && (start(mine.first()) == start(loaded.first()) || start(mine.first()).isEmpty())
        val others = session.messages.filter { m -> m.group != 0L && !m.isStatus && mine.none { it.id == m.id } }.groupBy { it.group }
        val merged = loaded.mapIndexed { i, m -> mine.getOrNull(i)?.takeIf { known && it.isUser == m.isUser } ?: m }
        session.messages.clear()
        session.messages.addAll(merged.flatMap { listOf(it) + if (it.isUser) others[it.id].orEmpty() else emptyList() })
        saveSessions()
        if (currentSession === session) renderSession()
    }

    /** The page may still wait for an answer to its question, which is not part of the saved chat. */
    private suspend fun showOpenQuestion(engine: Int, session: ChatSession) {
        if (session.messages.lastOrNull()?.let { it.isUser || ASK in it.text } != false) return
        for (tick in 0 until 8) {
            val wv = web(engine) ?: return
            if (currentSession !== session || isRunning) return
            if (diagnoseEngine(engine).hasInput || tick > 5) {
                val ask = readSnapshot(wv, engine, "").ask
                if (ask.isNotEmpty() && currentSession === session && !isRunning) {
                    addMessage(ChatMessage(isUser = false, senderLabel = "Answer", text = ask, summary = engines[engine].name, engine = engine))
                    return
                }
            }
            delay(500)
        }
    }

    /** Not saved, so a chat that failed to load stays empty and can simply be opened again. */
    private fun addStatusOnce(text: String) {
        if (!onScreen) return
        chatMessages.add(ChatMessage(isUser = false, senderLabel = ChatMessage.STATUS, text = text))
        chatAdapter.notifyItemInserted(chatMessages.size - 1)
    }

    private suspend fun readHistory(engine: Int, id: String): List<ChatMessage> {
        if (engine != EngineConfigStore.IDX_GEMINI) {
            val o = pageJob(engine, AccountJs.history(engine, id))
            return if (o?.optString("state") == "OK") parseMessages(engine, o) else emptyList()
        }
        var requestFailed = false
        var last = -1
        var stable = 0
        repeat(40) {
            delay(700)
            val wv = web(EngineConfigStore.IDX_GEMINI) ?: return@repeat
            if (!requestFailed) {
                val o = evalJson(wv, JsOrchestratorEngine.buildRequestGeminiHistoryJs(id))
                when (o?.optString("state")) {
                    "OK" -> return parseMessages(EngineConfigStore.IDX_GEMINI, o)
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
            if (stable >= 2) return parseMessages(EngineConfigStore.IDX_GEMINI, o)
        }
        return emptyList()
    }

    private fun parseMessages(engine: Int, o: JSONObject): List<ChatMessage> {
        val arr = o.getJSONArray("messages")
        return (0 until arr.length()).map {
            val m = arr.getJSONObject(it)
            val user = m.getBoolean("user")
            ChatMessage(
                isUser = user,
                senderLabel = if (user) "You" else "Answer",
                text = m.getString("text").let { if (user) ProjectFiles.withoutNote(it) else Crew.tagged(Crew.withoutEnd(it)) },
                summary = if (user) "" else engines[engine].name,
                engine = if (user) -1 else engine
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
                if (runs.isNotEmpty()) toast("The new look appears when the chats are done with their work")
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
        binding.rowBackup.setOnClickListener { showBackup() }
        binding.rowUpdate.setOnClickListener { AppUpdater.checkForUpdate(this, mainScope, showNoUpdateToast = true) }
        binding.rowDeleteAll.setOnClickListener { deleteAllChats() }
        binding.rowModel.setOnClickListener {
            askForText("Gemini model", settings.geminiModel, "Leave empty to use Gemini's own choice") {
                settings.geminiModel = it
                renderSettings()
            }
        }
        binding.rowVoice.setOnClickListener { chooseVoiceLanguage() }
        binding.rowPc.setOnClickListener { showPc() }
        binding.rowFacebook.setOnClickListener { openFacebook() }
        binding.rowStorage.setOnClickListener { showStorage() }
        binding.rowTextSize.setOnClickListener { chooseTextSize() }
        binding.rowUrls.setOnClickListener { editUrls() }
    }

    private fun renderSettings() {
        styleSegments(themeTabs(), NIGHT_MODES.indexOf(settings.nightMode).coerceAtLeast(0))
        binding.tvTextSize.text = TEXT_SIZES.minByOrNull { kotlin.math.abs(it.second - settings.textSize) }?.first
        val team = settings.mode == MODE_TEAM
        binding.radioTeam.setBackgroundResource(if (team) R.drawable.bg_radio_on else R.drawable.bg_radio_off)
        binding.radioSingle.setBackgroundResource(if (settings.mode < 0) R.drawable.bg_radio_off else R.drawable.bg_radio_on)
        binding.tvSingleAi.text = if (settings.mode < 0) "Talk to one AI directly" else modeName(settings.mode)
        binding.swAutoSave.isChecked = settings.autoSaveZip
        val connected = GitHubSyncManager.isConnected(this)
        binding.tvGitHub.text = if (connected) "Connected as ${GitHubSyncManager.getUsername(this)}" else "Not connected"
        binding.tvRepo.text = repoLabel()
        binding.tvFacebook.text = if (!facebookSignedIn()) "Not signed in" else settings.facebookPage.ifEmpty { "Signed in" }
        binding.tvPc.text = PcLink(this).let { if (it.isPaired) "Paired with ${it.name.ifEmpty { "your PC" }}" else "Not connected" }
        val always = GitHubSyncManager.alwaysAllowed(this)
        binding.rowAlways.isVisible = always.isNotEmpty()
        binding.tvAlways.text = always.sorted().joinToString("\n")
        binding.tvName.text = settings.userName.ifEmpty { "Not set" }
        binding.tvVersion.text = getString(R.string.version, BuildConfig.VERSION_NAME)
        val language = VOICE_LANGUAGES.firstOrNull { it.second == settings.voiceLanguage }?.first ?: settings.voiceLanguage
        binding.tvVoice.text = if (settings.voiceByChatGpt) getString(R.string.by_chatgpt, language) else language
        renderStorage()
        binding.tvModel.text = settings.geminiModel.ifEmpty { "Gemini's own choice" }
    }

    private fun chooseSingleAi() {
        val names = engines.map { it.name }.toTypedArray()
        val checked = if (settings.mode < 0) settings.lastSingle else settings.mode
        MaterialAlertDialogBuilder(this)
            .setTitle("Which AI should answer?")
            .setSingleChoiceItems(names, checked) { dialog, which ->
                dialog.dismiss()
                setMode(which)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseTextSize() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Text size in chats")
            .setSingleChoiceItems(TEXT_SIZES.map { it.first }.toTypedArray(), TEXT_SIZES.indexOfFirst { it.second == settings.textSize }) { dialog, which ->
                dialog.dismiss()
                settings.textSize = TEXT_SIZES[which].second
                chatAdapter.textSize = settings.textSize
                // New rows for everything, because the old ones have the old size.
                binding.rvChat.adapter = null
                binding.rvChat.recycledViewPool.clear()
                binding.rvChat.adapter = chatAdapter
                scrollToEnd()
                renderSettings()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseVoiceLanguage() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Voice language")
            .setSingleChoiceItems(VOICE_LANGUAGES.map { it.first }.toTypedArray(), VOICE_LANGUAGES.indexOfFirst { it.second == settings.voiceLanguage }) { dialog, which ->
                dialog.dismiss()
                settings.voiceLanguage = VOICE_LANGUAGES[which].second
                renderSettings()
            }
            .setNegativeButton("Cancel", null)
            .setNeutralButton(if (settings.voiceByChatGpt) "Use the phone's service" else "Use ChatGPT") { _, _ ->
                if (settings.voiceByChatGpt) {
                    settings.voiceByChatGpt = false
                    renderSettings()
                } else offerChatGptVoice()
            }
            .show()
    }

    private fun offerChatGptVoice() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Let ChatGPT write it down?")
            .setMessage("LimeAI then records your voice while you speak and sends the recording to your own ChatGPT account.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Use ChatGPT") { _, _ ->
                settings.voiceByChatGpt = true
                renderSettings()
            }
            .show()
    }

    private fun renderStorage() {
        mainScope.launch {
            val use = withContext(Dispatchers.IO) { Storage.measure(applicationContext) }
            binding.tvStorage.text = getString(R.string.storage_use, Storage.text(use.media), Storage.text(Storage.LIMIT))
        }
    }

    /** ZIP files that are in Downloads as well, or that no chat has any more. */
    private fun spareZips(): Set<String> {
        val zips = sessions.flatMap { it.messages }.filter { it.zipFile != null }
        val only = zips.filter { !it.zipSaved }.mapNotNull { it.zipFile?.path }.toSet()
        return zips.mapNotNull { it.zipFile?.path }.toSet() - only
    }

    private suspend fun tidyStorage(limit: Long = Storage.LIMIT, keep: File? = null) {
        val spare = spareZips()
        withContext(Dispatchers.IO) { Storage.tidy(applicationContext, spare, limit, keep) }
    }

    private fun showBackup() {
        mainScope.launch {
            val (small, big) = withContext(Dispatchers.IO) { Backup.sizes(applicationContext) }
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("Backup")
                .setItems(arrayOf("Save chats and projects (${Storage.text(small)})", "Save pictures and videos too (${Storage.text(big)})", "Bring back a backup")) { _, which ->
                    if (which < 2) saveWhere(media = which == 1)
                    else if (runs.isNotEmpty()) toast("Wait until your chats are done with their work")
                    else open(backupPicker, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    private fun saveWhere(media: Boolean) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Choose where to save it")
            .setMessage("Pick Google Drive on the next screen and it takes no space on this phone. Whoever has the file can read your chats. Your sign-ins are not in it.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Continue") { _, _ ->
                backupWithMedia = media
                open(backupSaver, "LimeAI-backup-${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.zip")
            }
            .show()
    }

    private fun <T> open(launcher: androidx.activity.result.ActivityResultLauncher<T>, input: T) = try {
        launcher.launch(input)
    } catch (_: ActivityNotFoundException) {
        toast("This phone has no app for that")
    }

    /** Shows how far [work] is. Returns null, and says why, when it did not work. */
    private suspend fun <T : Any> withProgress(title: String, work: (progress: (Int) -> Unit) -> T): T? {
        val v = com.lemonai.hub.databinding.DialogUpdateProgressBinding.inflate(layoutInflater)
        v.tvUpdateProgressLabel.text = getString(R.string.percent, 0)
        val dialog = MaterialAlertDialogBuilder(this).setTitle(title).setView(v.root).setCancelable(false).show()
        val result = withContext(Dispatchers.IO) {
            runCatching {
                work { n ->
                    runOnUiThread {
                        v.pbUpdateDownload.progress = n
                        v.tvUpdateProgressLabel.text = getString(R.string.percent, n)
                    }
                }
            }
        }
        dialog.dismiss()
        result.exceptionOrNull()?.let {
            val why = when {
                it is Backup.NotABackup -> it.message.orEmpty()
                Storage.isFull(it) -> "There is not enough space on the phone."
                else -> "The file could not be used. It may not be complete."
            }
            MaterialAlertDialogBuilder(this).setTitle("That did not work").setMessage(why).setPositiveButton("OK", null).show()
        }
        return result.getOrNull()
    }

    private fun saveBackup(uri: Uri) {
        saveSessions()
        mainScope.launch {
            val info = withProgress("Saving the backup") { progress ->
                (contentResolver.openOutputStream(uri, "w") ?: throw java.io.IOException()).use { Backup.write(applicationContext, it, backupWithMedia, progress) }
            }
            if (info != null) toast(if (info.chats == 1) "1 chat saved" else "${info.chats} chats saved")
            else withContext(Dispatchers.IO) {
                // Half a backup would only look like one.
                runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, uri) }
            }
        }
    }

    private fun askToRestore(uri: Uri) {
        fun input() = contentResolver.openInputStream(uri) ?: throw java.io.IOException()
        mainScope.launch {
            val info = withProgress("Reading the backup") { Backup.look(input()) } ?: return@launch
            val day = java.text.DateFormat.getDateInstance().format(Date(info.created))
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("Restore this backup?")
                .setMessage("It is from $day and has ${info.chats} chats and ${info.projects} projects. They are added to what is on this phone, and nothing here is deleted.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Restore") { _, _ ->
                    mainScope.launch {
                        val size = contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
                        saveSessions()
                        val got = withProgress("Restoring") { progress -> input().use { Backup.restore(applicationContext, it, size, progress) } } ?: return@launch
                        toast("${got.chats} chats and ${got.projects} projects added")
                        // Everything is read again from the files.
                        recreate()
                    }
                }
                .show()
        }
    }

    private fun showStorage() {
        mainScope.launch {
            val use = withContext(Dispatchers.IO) { Storage.measure(applicationContext) }
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("Storage")
                .setMessage(
                    "Pictures: ${Storage.text(use.pictures)}\nVideos: ${Storage.text(use.videos)}\nZIP files: ${Storage.text(use.zips)}\nFiles from answers: ${Storage.text(use.files)}\n" +
                        "Chats: ${Storage.text(use.chats)}\nThe pages of the AIs: ${Storage.text(use.sites)}\n\n" +
                        "Pictures, videos, ZIP files and other files together stay below ${Storage.text(Storage.LIMIT)}. After that the oldest pictures get smaller, " +
                        "and the oldest videos and ZIP copies in the app are deleted. The text of your chats, your gallery and Downloads are never touched."
                )
                .setNegativeButton("Close", null)
                .setPositiveButton("Free up space") { _, _ -> freeSpace(use) }
                .show()
        }
    }

    private fun freeSpace(before: Storage.Use) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Free up space now?")
            .setMessage("All pictures in the app get smaller, and videos, ZIP copies and files from answers in the app are deleted. Download what you want to keep in full size first. Your chats and sign-ins stay.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Free up") { _, _ ->
                pages.firstNotNullOfOrNull { it.web }?.clearCache(true)
                mainScope.launch {
                    tidyStorage(limit = 0)
                    delay(500)
                    val now = withContext(Dispatchers.IO) { Storage.measure(applicationContext) }
                    chatAdapter.notifyItemRangeChanged(0, chatAdapter.itemCount)
                    renderStorage()
                    toast("${Storage.text(maxOf(0L, before.media + before.sites - now.media - now.sites))} freed")
                }
            }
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
        if (runs.isNotEmpty()) {
            toast("Wait until the chats are done with their work")
            return
        }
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
            load(i, url)
        }
        EngineConfigStore.saveEngines(this, engines)
        toast("Saved")
    }

    // ---------------------------------------------------------------- GitHub

    private fun repoLabel() =
        "${GitHubSyncManager.getSelectedRepo(this)}, branch ${GitHubSyncManager.getSelectedBranch(this)}"

    private enum class Permission { DECLINE, ONCE, ALWAYS }

    /** Where files made in this chat go, or null when they stay on the phone. */
    private fun chatTarget(): GitHubPublisher.Target? = thisChat
        .takeIf { it.pushRepo.isNotEmpty() && GitHubSyncManager.isConnected(this) }
        ?.let { GitHubPublisher.Target(it.pushRepo, it.pushBranch) }

    /** The message asks for an upload: finds the repository and gets permission before any work starts. */
    private fun sendWithGitHub(prompt: String, files: List<StagedAttachment>, wish: PushIntent.Result) {
        if (busy()) return
        val attachedZip = files.singleOrNull()?.takeIf { it.name.endsWith(".zip", ignoreCase = true) }
        val lastZip = thisChat.messages.lastOrNull { it.zipFile?.exists() == true }?.zipFile
        showUserMessage(prompt, files)
        launchTask {
            setSteps(listOf(ProgressStep("Checking your GitHub repository", "", StepState.BUSY)), canSkip = false)
            var named: String? = null
            val target = try {
                named = wish.repo ?: ownRepoNamedIn(prompt)
                val repo = named ?: thisChat.pushRepo.ifEmpty { GitHubSyncManager.getSelectedRepo(this) }
                val branch = wish.branch ?: when {
                    repo.equals(thisChat.pushRepo, true) -> thisChat.pushBranch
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
            if (thisChat.pushRepo != target.repo || thisChat.pushBranch != target.branch) thisChat.pushSha = ""
            thisChat.pushRepo = target.repo
            thisChat.pushBranch = target.branch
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
                val again = if (thisChat.id !in allowedOnce) "" else " You allowed one upload. LimeAI asks again before the one after it."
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
                else publish(target, changes, thisChat.title)
            } catch (e: GitHubPublisher.Problem) {
                addStatus(e.message.orEmpty())
            } catch (_: java.io.IOException) {
                addStatus("Could not open ${zip.name}.")
            }
        }
    }

    /** An upload changes a real repository, so it needs a yes: for this time, or for this repository from now on. */
    private suspend fun mayUpload(target: GitHubPublisher.Target, what: String?): Boolean {
        if (target.repo in GitHubSyncManager.alwaysAllowed(this) || allowedOnce[thisChat.id] == target.repo) return true
        tell("LimeAI needs your permission", "Upload to ${target.repo}?")
        val answer = askInChat(target, what)
        when (answer) {
            Permission.DECLINE -> {
                thisChat.pushRepo = ""
                addStatus("Nothing is uploaded. Ask again in the chat whenever you want it on GitHub.")
                return false
            }
            Permission.ONCE -> allowedOnce[thisChat.id] = target.repo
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

    /** Asks in the chat, and waits for the answer or until the work is stopped. */
    private suspend fun askInChat(target: GitHubPublisher.Target, what: String?): Permission {
        val run = work ?: return Permission.DECLINE
        try {
            return suspendCancellableCoroutine { cont ->
                run.question = Question(target, what) { if (cont.isActive) cont.resume(it) }
                showQuestion()
                if (onScreen) binding.rvChat.post { binding.rvChat.scrollToPosition(chatAdapter.itemCount - 1) }
            }
        } finally {
            run.question = null
            if (!isDestroyed) showQuestion()
        }
    }

    /** The question of the open chat stands as a card over the message box until it is answered. */
    private fun showQuestion() {
        val card = binding.permissionCard
        val question = runOf(currentSession)?.question
        card.root.isVisible = question != null
        binding.inputBox.isVisible = question == null
        if (question == null) return
        val target = question.target
        card.tvTarget.text = getString(R.string.repo_and_branch, target.repo, target.branch)
        card.tvWhat.text = buildString {
            append(if (question.what != null) "${question.what} goes there as one commit." else "Files made in this chat go there.")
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
        card.btnAllow.setOnClickListener { question.answer(Permission.ONCE) }
        card.btnAlways.setOnClickListener { question.answer(Permission.ALWAYS) }
        card.btnDecline.setOnClickListener { question.answer(Permission.DECLINE) }
    }

    /** Lets the AI work on the project in the repository and uploads what it makes. */
    private suspend fun runWithGitHub(prompt: String, files: List<StagedAttachment>, target: GitHubPublisher.Target, asked: Boolean) {
        val context = try {
            setSteps(listOf(ProgressStep("Reading ${target.repo}", "", StepState.BUSY)), canSkip = false)
            val github = GitHubPublisher(this)
            val head = github.head(target)
            val isNew = head != null && head.sha != thisChat.pushSha
            val project = if (head != null && isNew) github.readProject(target, head) else null
            val file = project?.let { text ->
                withContext(Dispatchers.IO) { workFile(ProjectFiles.REPO_FILE).apply { writeText(text) } }
            }
            GitHubContext(ProjectFiles.note(target.repo, attached = file != null, exists = head != null && !isNew), file) to head?.sha.orEmpty()
        } catch (e: GitHubPublisher.Problem) {
            addStatus(e.message.orEmpty())
            return
        }
        val draft = runAi(prompt, files, context.first)
        if (draft == null) {
            allowedOnce -= thisChat.id
            tell("LimeAI stopped", "There was no answer. Open the app to see why.")
            return
        }
        thisChat.pushSha = context.second
        if (planWaits()) return tell("The plan is ready", "")
        val code = ProjectFiles.changesIn(draft)
        val pictures = teamFiles(thisChat)
        val changes = code + withContext(Dispatchers.IO) {
            ZipPackager.picturesFor(code.associate { it.path to it.text }, pictures).map { (path, file) -> ProjectFiles.Change(path, file.readBytes()) }
        }
        if (changes.isEmpty()) {
            allowedOnce -= thisChat.id
            if (asked && draft.none { ASK in it }) addStatus("This answer has no project files, so nothing was uploaded.")
            tell("Your answer is ready", "")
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
        if (onScreen) binding.rvChat.scrollToPosition(chatAdapter.itemCount - 1)
    }

    /**
     * Uploads, waits for the build and reports the release. When the build fails, the AI gets the
     * error, fixes its code, and it starts over.
     */
    private suspend fun publish(target: GitHubPublisher.Target, first: List<ProjectFiles.Change>, prompt: String) {
        allowedOnce -= thisChat.id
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
                    thisChat.pushSha = upload.sha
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
            tell("GitHub upload stopped", e.message.orEmpty())
        }
    }

    /** The AI that wrote the code fixes it. When the user let another AI check the work, that one looks for the cause first. */
    private suspend fun askForFix(
        github: GitHubPublisher, target: GitHubPublisher.Target, report: String, paths: Set<String>, attempt: Int
    ): List<ProjectFiles.Change>? {
        val team = thisChat.mode == MODE_TEAM
        val writer = if (thisChat.mode >= 0) thisChat.mode
        else thisChat.messages.lastOrNull { it.zipFile != null && it.engine >= 0 }?.engine ?: EngineConfigStore.IDX_GEMINI
        val checker = if (team) TeamOrder.decode(thisChat.team).firstOrNull { it.checks && it.engine != writer }?.engine else null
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
        if (checker != null) {
            beginLive(checker, "Looking for the cause. $name fixes it afterwards.", canSkip = true)
            val code = current.entries.joinToString("\n\n") { "${it.key}:\n````\n${it.value.trimEnd()}\n````" }
            advice = sendAndWaitForReply(
                checker,
                "The build of ${target.repo} on GitHub failed. Find the exact cause and list the exact changes that fix it, file by file. " +
                    "Also list any other mistake in this code that would fail the next build. Do not rewrite whole files.\n\n$report\n\n$code\n[GitHub-Review-$attempt]"
            ).orEmpty()
        }
        beginLive(writer, "Fixing the build, try $attempt of $MAX_FIXES")
        if (!attachFiles(writer, emptyList())) return null
        val reply = sendAndWaitForReply(writer, ProjectFiles.fixRequest(target.repo, report, advice, current, attempt)) ?: return null
        val zip = withContext(Dispatchers.IO) { ZipPackager.packageResponseToZip(this@MainActivity, reply, thisChat.title) }
        addAnswer(reply, zip, "$name, fix $attempt", advice, writer)
        return ProjectFiles.changesIn(reply).ifEmpty { null }
    }

    /** The last message of an upload, also as a notification when the user is in another app. */
    private suspend fun finish(text: String, summary: String, log: List<String>) {
        addAnswer(text, null, summary, log.joinToString("\n\n"))
        tell(summary, MarkdownText.style(text, 0, android.graphics.Typeface.DEFAULT).toString().lineSequence().first())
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
        const val NEEDS_FIX = "NEEDS_FIX:"
        val NEEDS_FIX_AT_START = Regex("^[*#\\s]*NEEDS_FIX[*\\s]*:?[*\\s]*", RegexOption.IGNORE_CASE)

        /** Longer talk between the AIs goes along as a file. */
        const val MAX_INLINE = 40_000
        const val MAX_CLAUDE = 8_000
        const val MAX_PICTURES = 20

        /** A picture as the page script writes it, with the size at the end. */
        val PAGE_PICTURE = Regex("!\\[([^\\]\\n]*)]\\(lime:(\\d+)( \"\\d+x\\d+\")?\\)")
        val IN_PICTURE = Regex("\\(pic:([0-9a-f]{40})")
        /** The longer side of the copies that the sites show inside their chats. */
        const val SMALL_PICTURE = 1100
        val IN_VIDEO = Regex("\\(vid:([0-9a-f]{40})")
        /** A file that is still at the AI, and any file. The name is written like in a page. */
        val PAGE_FILE = Regex("<LimeFile name=\"([^\"\\n]*)\"/>")
        val ANY_FILE = Regex("<LimeFile name=\"([^\"\\n]*)\"")
        /** Files that the app shows itself. */
        val READABLE = setOf("html", "htm", "svg", "md", "markdown", "csv", "tsv", "txt", "json", "xml", "js", "jsx", "ts", "tsx", "css", "py", "sql", "yaml", "yml", "mmd", "srt", "vtt", "kt", "java")
        val PAGE_VIDEO = Regex("!\\[([^\\]\\n]*)]\\(film:(\\d+)( \"\\d+x\\d+\")?\\)")
        /** Shown when a video cannot be brought here. */
        const val ELSEWHERE = "\n\n<LimeFrame/>\n\n"
        val VIDEO_WORDS = Regex("\\b(?:video|reel|clip|movie|animation|mp4)s?\\b|ভিডিও|রিল|ক্লিপ", RegexOption.IGNORE_CASE)
        const val CHATS_SHOWN = 15
        /** What a new chat with one AI offers: the title and how the message starts. */
        val IDEAS = listOf(
            "Build an app" to "Build an Android app that ",
            "Create a website" to "Create a website for ",
            "Write a video script" to "Write a video script about ",
            "Fix my code" to "Find and fix the bugs in this code:\n"
        )
        const val NO_INTERNET = "There is no internet. Your message was not sent."
        const val MAX_KEPT = 30L * 1024 * 1024
        val TEXT_SIZES = listOf("Small" to 0.88f, "Normal" to 1f, "Large" to 1.15f, "Very large" to 1.32f)
        const val MAX_ROUNDS = 3
        /** At the end of the names of those who worked on something that is not complete. */
        const val UNFINISHED = ", not finished"
        /** So often an AI goes on with an answer that was too long for one message, and may ask the others for help. */
        const val MAX_AGAIN = 3
        const val MAX_ASKS = 2
        const val MAX_PASSED = 10
        /** Who takes over, and who makes pictures and clips. Gemini comes first, and Claude cannot make pictures. */
        val STAND_INS = listOf(EngineConfigStore.IDX_GEMINI, EngineConfigStore.IDX_CLAUDE, EngineConfigStore.IDX_CHATGPT, EngineConfigStore.IDX_EXTRA)
        val PICTURE_MAKERS = listOf(EngineConfigStore.IDX_GEMINI, EngineConfigStore.IDX_EXTRA, EngineConfigStore.IDX_CHATGPT)
        val CLIP_MAKERS = listOf(EngineConfigStore.IDX_GEMINI, EngineConfigStore.IDX_EXTRA)
        const val ACCOUNT_CHATS = 12
        /** The AIs whose chats can be listed and deleted from here. */
        val ACCOUNT_ENGINES = 0..2
        val CHAT_IN_URL = listOf(
            Regex("chatgpt\\.com/(?:g/[^/]+/)?c/([0-9a-f]{8}-[0-9a-f-]{20,})"),
            Regex("gemini\\.google\\.com/.*?(?:app|spark/chat)/([0-9a-f]{8,})"),
            Regex("claude\\.ai/chat/([0-9a-f]{8}-[0-9a-f-]{20,})")
        )
        val CONNECTOR_PAGES = listOf(
            "https://chatgpt.com/#settings/Connectors", "https://gemini.google.com/apps",
            "https://claude.ai/customize/connectors", "https://muse.ai/"
        )
        val VOICE_LANGUAGES = listOf(
            "Bangla" to "bn-BD", "English" to "en-US", "Hindi" to "hi-IN", "Arabic" to "ar-SA", "Language of the phone" to ""
        )
        const val GOOGLE_APP = "com.google.android.googlequicksearchbox"
        /** The beginning of a question card in an answer. */
        const val ASK = "<LimeAsk"
        /** Asks for the last place of a message on the page, however often it is there. */
        const val LAST_PLACE = 1_000_000
        const val MAX_FIXES = 5
        val FILE_NAME_IN_REPORT = Regex("[\\w.@()/-]+\\.\\w{1,10}")
        const val TICK_MS = 450L
        const val ANCHOR = 120
        /** After these the page is woken up, and later loaded again, when it does not get a message sent. */
        const val NUDGE_TICKS = 25
        const val STUCK_TICKS = 90
        /** The address of a chat that has no number yet. */
        val UNSAVED_CHAT = Regex("/(?:new|compose)$")
        /** Marks a side chat of Muse that has no address of its own. */
        const val MUSE_ASIDE = "#side"
        /** About half an hour. */
        const val MAX_TICKS = 4000
        val FACEBOOK_SITES = setOf("https://facebook.com", "https://*.facebook.com")
        const val FACEBOOK_HOME = "https://www.facebook.com/"
        const val FACEBOOK_PAGE = "https://business.facebook.com/latest/home"
        const val DESKTOP_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36"
        val NIGHT_MODES = listOf(
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            AppCompatDelegate.MODE_NIGHT_NO,
            AppCompatDelegate.MODE_NIGHT_YES
        )
    }
}
