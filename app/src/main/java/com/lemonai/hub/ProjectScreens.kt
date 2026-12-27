package com.lemonai.hub

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.drawable.Drawable
import android.text.InputType
import android.text.TextUtils
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.lemonai.hub.databinding.DialogProjectBinding
import com.lemonai.hub.databinding.LayerProjectsBinding

/** The list of projects and the page of one project. */
class ProjectScreens(private val activity: AppCompatActivity, private val b: LayerProjectsBinding, private val host: Host) {

    interface Host {
        fun chatsOf(project: Project): List<ChatSession>
        fun newChat(project: Project)
        fun openChat(session: ChatSession)
        fun chatMenu(session: ChatSession)
        fun pickFiles()
        fun closeProjects()
        fun projectsChanged()
        /** The chats of a deleted project stay as normal chats. */
        fun projectDeleted(project: Project)
    }

    val projects: MutableList<Project> = ProjectStore.load(activity)
    var open: Project? = null
        private set
    private var showArchived = false
    private var byName = false

    init {
        b.btnCloseProjects.setOnClickListener { back() }
        b.btnNewProject.setOnClickListener { create { show(it) } }
        b.etSearchProjects.doAfterTextChanged { renderList() }
        b.btnSortProjects.setOnClickListener {
            byName = !byName
            renderList()
        }
        b.btnArchived.setOnClickListener {
            showArchived = !showArchived
            renderList()
        }
        b.btnStarProject.setOnClickListener { change { it.starred = !it.starred } }
        b.btnProjectMenu.setOnClickListener { menu() }
        b.btnProjectChat.setOnClickListener { open?.let(host::newChat) }
        b.cardInstructions.setOnClickListener { editInstructions() }
        b.btnAddFiles.setOnClickListener { addFiles() }
        b.tvProjectAbout.setOnClickListener { editDetails() }
    }

    fun find(id: String): Project? = if (id.isEmpty()) null else projects.firstOrNull { it.id == id }

    fun touch(project: Project) {
        project.updatedAt = System.currentTimeMillis()
        ProjectStore.save(activity, projects)
    }

    fun showList() {
        open = null
        render()
    }

    fun show(project: Project) {
        open = project
        render()
        b.projectScroll.scrollTo(0, 0)
    }

    /** Goes from a project to the list, and from the list to the chat. */
    fun back() = if (open != null) showList() else host.closeProjects()

    fun render() {
        val p = open
        b.pageProjects.isVisible = p == null
        b.projectScroll.isVisible = p != null
        b.btnProjectChat.isVisible = p != null
        b.btnNewProject.isVisible = p == null
        b.btnStarProject.isVisible = p != null
        b.btnProjectMenu.isVisible = p != null
        b.tvProjectsTitle.text = if (p == null) "Projects" else ""
        if (p == null) renderList() else renderProject(p)
    }

    // ---------------------------------------------------------------- the list

    private fun renderList() {
        val query = b.etSearchProjects.text?.toString()?.trim().orEmpty()
        val shown = projects.filter { it.archived == showArchived }
            .filter { it.name.contains(query, true) || it.description.contains(query, true) }
            .sortedWith(if (byName) compareBy(String.CASE_INSENSITIVE_ORDER) { it.name } else compareByDescending { it.updatedAt })
        b.btnSortProjects.text = if (byName) "Sorted by name" else "Newest first"
        b.btnArchived.text = if (showArchived) "Show active" else "Show archived"
        b.projectList.removeAllViews()
        shown.forEach { p ->
            val count = host.chatsOf(p).size
            val sub = p.description.ifEmpty { if (count == 1) "1 chat" else "$count chats" }
            b.projectList.addView(row(p.name, "$sub\n${ago(p.updatedAt)}", if (p.starred) R.drawable.ic_star_on else R.drawable.ic_project) { show(p) })
        }
        b.tvNoProjects.isVisible = shown.isEmpty()
        b.tvNoProjects.text = when {
            query.isNotEmpty() -> "No projects found"
            showArchived -> "No archived projects"
            else -> "Keep chats, files and instructions for one job together. Every AI in a project knows them."
        }
    }

    private fun ago(time: Long) = if (System.currentTimeMillis() - time < DateUtils.MINUTE_IN_MILLIS) "Just now" else
        DateUtils.getRelativeTimeSpanString(time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

    fun create(onDone: (Project) -> Unit) = details("New project", "", "") { name, about ->
        val p = Project(name = name, description = about)
        projects.add(0, p)
        saved()
        onDone(p)
    }

    private fun details(title: String, name: String, about: String, onSave: (String, String) -> Unit) {
        val v = DialogProjectBinding.inflate(activity.layoutInflater)
        v.etProjectName.setText(name)
        v.etProjectAbout.setText(about)
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(title).setView(v.root)
            .setNegativeButton("Cancel", null).setPositiveButton(if (name.isEmpty()) "Create" else "Save", null).show()
        dialog.getButton(-1).setOnClickListener {
            val typed = v.etProjectName.text.toString().trim()
            if (typed.isEmpty()) {
                v.etProjectName.error = "Give it a name"
                return@setOnClickListener
            }
            dialog.dismiss()
            onSave(typed, v.etProjectAbout.text.toString().trim())
        }
    }

    // ---------------------------------------------------------------- one project

    private fun renderProject(p: Project) {
        b.tvProjectName.text = p.name
        b.tvProjectAbout.text = p.description.ifEmpty { "Add a description" }
        b.btnStarProject.setImageResource(if (p.starred) R.drawable.ic_star_on else R.drawable.ic_star)
        b.btnStarProject.contentDescription = if (p.starred) "Unstar project" else "Star project"
        b.tvInstructions.text = p.instructions.ifEmpty { "Tell the AIs how to work in this project" }
        b.fileList.removeAllViews()
        p.files.forEach { f ->
            b.fileList.addView(row(f.name, Formatter.formatShortFileSize(activity, f.size), R.drawable.ic_file) { fileMenu(p, f) })
        }
        b.tvNoFiles.isVisible = p.files.isEmpty()
        val chats = host.chatsOf(p)
        b.projectChats.removeAllViews()
        chats.forEach { s ->
            val view = row(s.title, ago(s.updatedAt), 0) { host.openChat(s) }
            view.setOnLongClickListener { host.chatMenu(s); true }
            b.projectChats.addView(view)
        }
        b.tvNoChats.isVisible = chats.isEmpty()
    }

    private fun change(edit: (Project) -> Unit) {
        val p = open ?: return
        edit(p)
        p.updatedAt = System.currentTimeMillis()
        saved()
    }

    private fun saved() {
        ProjectStore.save(activity, projects)
        render()
        host.projectsChanged()
    }

    private fun editDetails() {
        val p = open ?: return
        details("Edit details", p.name, p.description) { name, about -> change { it.name = name; it.description = about } }
    }

    private fun editInstructions() {
        val p = open ?: return
        longText("Project instructions", "For example: answer in Bangla, keep the code simple, my brand color is green", p.instructions) { text ->
            change { it.instructions = text }
        }
    }

    private fun longText(title: String, hint: String, value: String, onSave: (String) -> Unit) {
        val v = DialogProjectBinding.inflate(activity.layoutInflater)
        v.etProjectName.isVisible = false
        v.etProjectAbout.apply {
            this.hint = hint
            minLines = 6
            maxLines = 14
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(value)
        }
        MaterialAlertDialogBuilder(activity).setTitle(title).setView(v.root).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ -> onSave(v.etProjectAbout.text.toString().trim()) }.show()
    }

    private fun menu() {
        val p = open ?: return
        val items = arrayOf("Edit details", if (p.archived) "Bring back from the archive" else "Archive", "Delete")
        MaterialAlertDialogBuilder(activity).setTitle(p.name).setItems(items) { _, which ->
            when (which) {
                0 -> editDetails()
                1 -> {
                    change { it.archived = !it.archived }
                    showList()
                }
                else -> MaterialAlertDialogBuilder(activity).setTitle("Delete ${p.name}?")
                    .setMessage("Its instructions and files are deleted. Its chats stay in your list of chats.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete") { _, _ ->
                        projects.remove(p)
                        ProjectStore.delete(activity, p)
                        host.projectDeleted(p)
                        open = null
                        saved()
                    }.show()
            }
        }.show()
    }

    private fun addFiles() {
        MaterialAlertDialogBuilder(activity).setTitle("Add to project").setItems(arrayOf("Upload from this phone", "Write text")) { _, which ->
            if (which == 0) host.pickFiles() else writeText()
        }.show()
    }

    private fun writeText() {
        val p = open ?: return
        val v = DialogProjectBinding.inflate(activity.layoutInflater)
        v.etProjectName.hint = "Title"
        v.etProjectAbout.hint = "Text"
        v.etProjectAbout.minLines = 6
        MaterialAlertDialogBuilder(activity).setTitle("Add text").setView(v.root).setNegativeButton("Cancel", null)
            .setPositiveButton("Add") { _, _ ->
                val text = v.etProjectAbout.text.toString()
                if (text.isNotBlank()) ProjectStore.addText(activity, p, v.etProjectName.text.toString().ifBlank { "Note" }, text)
                    ?.let { added -> change { it.files.add(added) } }
            }.show()
    }

    fun filesAdded(project: Project, files: List<ProjectFile>) {
        project.files.addAll(files)
        project.updatedAt = System.currentTimeMillis()
        saved()
    }

    private fun fileMenu(p: Project, f: ProjectFile) {
        MaterialAlertDialogBuilder(activity).setTitle(f.name).setItems(arrayOf("Open", "Remove from project")) { _, which ->
            if (which == 1) {
                ProjectStore.remove(activity, p, f)
                change { it.files.remove(f) }
                return@setItems
            }
            try {
                val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", ProjectStore.file(activity, p, f))
                activity.startActivity(
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, f.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                )
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(activity, "No app on this phone opens ${f.name}", Toast.LENGTH_SHORT).show()
            }
        }.show()
    }

    // ---------------------------------------------------------------- rows

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    private fun row(title: String, sub: String, icon: Int, onClick: () -> Unit) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(60)
        setPadding(0, dp(10), 0, dp(10))
        val image: Drawable? = if (icon == 0) null else ContextCompat.getDrawable(activity, icon)
        if (image != null) addView(android.widget.ImageView(activity).apply { setImageDrawable(image) }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) })
        val texts = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(title, 16f, R.color.ink, 1))
        sub.split("\n").filter { it.isNotBlank() }.forEach { texts.addView(text(it, 13f, R.color.muted, 2)) }
        addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        isFocusable = true
        setOnClickListener { onClick() }
    } as View

    private fun text(value: String, size: Float, color: Int, lines: Int) = TextView(activity).apply {
        text = value
        textSize = size
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(ContextCompat.getColor(activity, color))
        typeface = ResourcesCompat.getFont(activity, R.font.geist)
    }
}
