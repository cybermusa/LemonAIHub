package com.lemonai.hub

import android.text.InputType
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.lemonai.hub.databinding.DialogInputBinding
import com.lemonai.hub.databinding.ItemPromptBinding
import com.lemonai.hub.databinding.SheetPromptsBinding

/** The texts that the user sends often. */
class PromptSheet(private val activity: AppCompatActivity, private val settings: Settings, private val onUse: (String) -> Unit) {
    private val sheet = BottomSheetDialog(activity)
    private val v = SheetPromptsBinding.inflate(activity.layoutInflater)

    /** [typed] stands in the prompt box and is the likely text for a new prompt. */
    fun show(typed: String) {
        v.btnNewPrompt.setOnClickListener { edit(activity, "New prompt", typed) { text -> if (text.isNotEmpty()) save(settings.prompts - text + text) } }
        render()
        sheet.setContentView(v.root)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.show()
    }

    private fun save(prompts: List<String>) {
        settings.prompts = prompts
        render()
    }

    private fun render() {
        v.promptList.removeAllViews()
        v.tvNoPrompts.isVisible = settings.prompts.isEmpty()
        settings.prompts.forEachIndexed { i, text ->
            val row = ItemPromptBinding.inflate(activity.layoutInflater, v.promptList, true)
            row.tvPrompt.text = text
            row.tvPrompt.setOnClickListener {
                sheet.dismiss()
                onUse(text)
            }
            row.btnEditPrompt.setOnClickListener {
                edit(activity, "Edit prompt", text, onDelete = { save(settings.prompts - text) }) { now ->
                    save(settings.prompts.toMutableList().apply { if (now.isEmpty()) removeAt(i) else set(i, now) }.distinct())
                }
            }
        }
    }

    companion object {
        fun edit(activity: AppCompatActivity, title: String, text: String, onDelete: (() -> Unit)? = null, onSave: (String) -> Unit) {
            val v = DialogInputBinding.inflate(activity.layoutInflater)
            v.etValue.isSingleLine = false
            v.etValue.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            v.etValue.maxLines = 9
            v.etValue.hint = "What you want to ask"
            v.etValue.setText(text)
            v.etValue.setSelection(text.length)
            MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setView(v.root)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save") { _, _ -> onSave(v.etValue.text.toString().trim()) }
                .apply { if (onDelete != null) setNeutralButton("Delete") { _, _ -> onDelete() } }
                .show()
        }
    }
}
