package com.lemonai.hub

import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.lemonai.hub.databinding.ItemTeamStepBinding
import com.lemonai.hub.databinding.SheetTeamBinding
import org.json.JSONArray
import org.json.JSONObject

/** A team that is ready to use: which AI does what, one after the other. */
data class Team(val name: String, val steps: List<TeamOrder.Step>) {
    fun order(names: List<String>) = steps.joinToString(", then ") { names[it.engine] }

    companion object {
        val READY = listOf(
            Team("Video team", listOf(
                TeamOrder.Step(EngineConfigStore.IDX_CLAUDE, "Plan the whole motion graphics video, scene by scene", shows = true),
                step(EngineConfigStore.IDX_GEMINI, "Write the code of the motion graphics video from the plan"),
                TeamOrder.Step(EngineConfigStore.IDX_CLAUDE, "Check the code of the video against the plan", checks = true)
            )),
            Team("App team", listOf(
                step(EngineConfigStore.IDX_CHATGPT, "Plan the app: what it does, its screens and its files"),
                step(EngineConfigStore.IDX_GEMINI, "Write the complete code of every file"),
                TeamOrder.Step(EngineConfigStore.IDX_CLAUDE, "Check the code for mistakes", checks = true)
            )),
            Team("Banner team", listOf(
                step(EngineConfigStore.IDX_CHATGPT, "Write the text of the banner and an exact description of the picture"),
                step(EngineConfigStore.IDX_GEMINI, "Make the picture of the banner")
            ))
        )

        private fun step(engine: Int, part: String) = TeamOrder.Step(engine, part)

        /** The first Video team. It could not help each other, and gives way to the one of today unless the user changed it. */
        private val OLD_VIDEO = Team("Video team", listOf(
            step(EngineConfigStore.IDX_CHATGPT, "Write the full script with a strong start, and say for every scene what is seen"),
            step(EngineConfigStore.IDX_CLAUDE, "Make the script clearer and more natural, and send all of it in its final form"),
            step(EngineConfigStore.IDX_EXTRA, "Make the picture or the video for the script")
        ))

        fun current(teams: List<Team>) = teams.map { if (it == OLD_VIDEO) READY[0] else it }

        fun encode(teams: List<Team>): JSONArray = JSONArray().apply {
            teams.forEach { put(JSONObject().put("name", it.name).put("steps", TeamOrder.encode(it.steps))) }
        }

        fun decode(a: JSONArray): List<Team> = (0 until a.length()).map { a.getJSONObject(it) }
            .map { Team(it.optString("name"), TeamOrder.decode(it.optString("steps"))) }.filter { it.name.isNotEmpty() && it.steps.isNotEmpty() }
    }
}

/** Makes a new team or changes one. */
class TeamSheet(private val activity: AppCompatActivity, private val names: List<String>) {
    private val sheet = BottomSheetDialog(activity)
    private val v = SheetTeamBinding.inflate(activity.layoutInflater)
    private val rows = mutableListOf<Pair<ItemTeamStepBinding, IntArray>>()
    /** Steps whose result the user wants to see before the next one starts. */
    private val shown = mutableSetOf<ItemTeamStepBinding>()

    fun show(team: Team?, onDelete: () -> Unit, onSave: (Team) -> Unit) {
        v.tvTeamTitle.text = if (team == null) "New team" else "Change team"
        v.etTeamName.setText(team?.name.orEmpty())
        val steps = team?.steps ?: listOf(TeamOrder.Step(EngineConfigStore.IDX_CHATGPT), TeamOrder.Step(EngineConfigStore.IDX_GEMINI))
        steps.forEach(::add)
        v.btnAddStep.setOnClickListener { add(TeamOrder.Step((0 until names.size).firstOrNull { i -> rows.none { it.second[0] == i } } ?: 0)) }
        v.btnDeleteTeam.isVisible = team != null
        v.btnDeleteTeam.setOnClickListener {
            sheet.dismiss()
            onDelete()
        }
        v.btnSaveTeam.setOnClickListener {
            val name = v.etTeamName.text.toString().trim()
            if (name.isEmpty()) {
                v.etTeamName.error = "Give the team a name"
                return@setOnClickListener
            }
            sheet.dismiss()
            onSave(Team(name, rows.mapIndexed { i, (row, engine) ->
                val part = row.etPart.text.toString().trim()
                TeamOrder.Step(engine[0], part, i > 0 && TeamOrder.isCheck(part), row in shown && i < rows.size - 1)
            }))
        }
        sheet.setContentView(v.root)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.show()
    }

    private fun add(step: TeamOrder.Step) {
        val row = ItemTeamStepBinding.inflate(activity.layoutInflater, v.stepList, true)
        val engine = intArrayOf(step.engine)
        rows += row to engine
        if (step.shows) shown += row
        row.tvStepAi.text = names[step.engine]
        row.etPart.setText(step.part)
        row.tvStepAi.setOnClickListener { anchor ->
            PopupMenu(activity, anchor).apply {
                names.forEachIndexed { i, name -> menu.add(0, i, i, name) }
                setOnMenuItemClickListener {
                    engine[0] = it.itemId
                    row.tvStepAi.text = names[it.itemId]
                    true
                }
            }.show()
        }
        row.btnRemoveStep.setOnClickListener {
            rows.removeAll { it.first === row }
            (row.root.parent as? ViewGroup)?.removeView(row.root)
            number()
        }
        number()
    }

    private fun number() {
        rows.forEachIndexed { i, (row, _) ->
            row.tvStepNumber.text = String.format(java.util.Locale.US, "%d", i + 1)
            // One AI alone is no team.
            row.btnRemoveStep.visibility = if (rows.size > 2) View.VISIBLE else View.INVISIBLE
        }
        v.btnAddStep.isVisible = rows.size < TeamOrder.MAX_STEPS
    }
}
