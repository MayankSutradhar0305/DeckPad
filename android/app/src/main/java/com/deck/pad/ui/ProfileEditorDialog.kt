package com.deck.pad.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import com.deck.pad.model.ProfileStore
import com.deck.pad.model.ShortcutProfile

/**
 * Modal editor for Shortcut Deck buttons and Per-App Profiles.
 */
object ProfileEditorDialog {
    fun show(
        activity: Activity,
        profileStore: ProfileStore,
        onApplied: (ShortcutProfile) -> Unit
    ) {
        val density = activity.resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val profiles = profileStore.listProfiles()
        var current = profileStore.getActiveProfile()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(0xFF060609.toInt())
        }

        fun lbl(txt: String): TextView = TextView(activity).apply {
            text = txt
            setTextColor(Theme.ACCENT_CYAN)
            textSize = 12f
            setPadding(0, (8 * density).toInt(), 0, (4 * density).toInt())
        }

        fun fieldBg() = GradientDrawable().apply {
            setColor(0xFF0E131D.toInt())
            setStroke((1 * density).toInt(), 0xFF232D42.toInt())
            cornerRadius = 8f * density
        }
        fun fieldPad(v: EditText, weight: Float? = null, endGapPx: Int = 0) {
            v.background = fieldBg()
            v.setPadding((10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
            val lp = if (weight != null) {
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight)
            } else {
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            lp.bottomMargin = (6 * density).toInt()
            lp.rightMargin = endGapPx
            v.layoutParams = lp
        }

        root.addView(lbl("SELECT PROFILE"))
        val profileSpinner = Spinner(activity)
        val nameEdit = EditText(activity).apply {
            setTextColor(Color.WHITE)
            setHintTextColor(Theme.TEXT_MUTED)
            hint = "Profile name"
            fieldPad(this)
        }
        val exeEdit = EditText(activity).apply {
            setTextColor(Color.WHITE)
            setHintTextColor(Theme.TEXT_MUTED)
            hint = "Apps (e.g. code.exe,chrome.exe)"
            fieldPad(this)
        }

        val labelEdits = Array(8) {
            EditText(activity).apply {
                setTextColor(Color.WHITE)
                setHintTextColor(Theme.TEXT_MUTED)
                hint = "Label"
                fieldPad(this, weight = 0.42f, endGapPx = (6 * density).toInt())
            }
        }
        val comboEdits = Array(8) {
            EditText(activity).apply {
                setTextColor(Color.WHITE)
                setHintTextColor(Theme.TEXT_MUTED)
                hint = "ctrl+c"
                fieldPad(this, weight = 0.58f)
            }
        }

        fun loadProfileIntoFields(p: ShortcutProfile) {
            current = p
            nameEdit.setText(p.name)
            exeEdit.setText(p.exeMatchCsv)
            for (i in 0 until 8) {
                val item = p.shortcuts.getOrNull(i)
                labelEdits[i].setText(item?.label ?: "")
                comboEdits[i].setText(item?.combo ?: "")
            }
        }

        fun refreshSpinner(selectId: String) {
            val all = profileStore.listProfiles()
            profiles.clear()
            profiles.addAll(all)
            val names = all.map { "${it.name} (${it.exeMatchCsv.ifEmpty { "manual" }})" }
            profileSpinner.setBackgroundColor(0xFF12141B.toInt())
            profileSpinner.adapter = object : ArrayAdapter<String>(
                activity,
                android.R.layout.simple_spinner_item,
                names
            ) {
                override fun getView(pos: Int, convertView: View?, parent: android.view.ViewGroup): View {
                    val v = super.getView(pos, convertView, parent) as TextView
                    v.setTextColor(Color.WHITE)
                    v.setPadding((10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
                    return v
                }

                override fun getDropDownView(pos: Int, convertView: View?, parent: android.view.ViewGroup): View {
                    val v = super.getDropDownView(pos, convertView, parent) as TextView
                    v.setTextColor(Color.WHITE)
                    v.setBackgroundColor(0xFF12141B.toInt())
                    v.setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
                    return v
                }
            }
            val idx = all.indexOfFirst { it.id == selectId }.coerceAtLeast(0)
            profileSpinner.setSelection(idx)
            loadProfileIntoFields(all[idx])
        }

        profileSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (pos in profiles.indices) loadProfileIntoFields(profiles[pos])
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        root.addView(profileSpinner)

        // New / Delete buttons
        val btnRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(Button(activity).apply {
            text = "+ New Profile"
            setTextColor(Color.WHITE)
            setBackgroundColor(0xFF12141B.toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val newId = "custom_${System.currentTimeMillis()}"
                val fresh = ShortcutProfile(
                    id = newId,
                    name = "Custom ${profiles.size + 1}",
                    exeMatchCsv = "",
                    shortcuts = current.shortcuts
                )
                profileStore.saveProfile(fresh)
                refreshSpinner(newId)
            }
        })
        btnRow.addView(Button(activity).apply {
            text = "Delete"
            setTextColor(Theme.STATUS_ERR)
            setBackgroundColor(0xFF1E0B0E.toInt())
            setOnClickListener {
                if (current.id != "default") {
                    profileStore.deleteProfile(current.id)
                    refreshSpinner("default")
                }
            }
        })
        root.addView(btnRow)

        root.addView(lbl("PROFILE NAME & AUTO-MATCH (.EXE)"))
        root.addView(nameEdit)
        root.addView(exeEdit)

        root.addView(lbl("SHORTCUT SLOTS (e.g. ctrl+shift+p, alt+tab, win+d)"))
        for (i in 0 until 8) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(labelEdits[i])
            row.addView(comboEdits[i])
            root.addView(row)
        }

        refreshSpinner(profileStore.activeProfileId)
        val scroll = ScrollView(activity).apply { addView(root) }

        AlertDialog.Builder(activity, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Shortcut Deck & Profiles")
            .setView(scroll)
            .setPositiveButton("Save & Activate") { _, _ ->
                val list = ArrayList<ShortcutItem>(8)
                for (i in 0 until 8) {
                    val l = labelEdits[i].text.toString().trim()
                    val c = comboEdits[i].text.toString().trim().lowercase()
                    if (l.isNotEmpty() && c.isNotEmpty()) {
                        list.add(ShortcutItem(l, c))
                    }
                }
                val updated = ShortcutProfile(
                    id = current.id,
                    name = nameEdit.text.toString().trim().ifEmpty { current.name },
                    exeMatchCsv = exeEdit.text.toString().trim(),
                    shortcuts = list
                )
                profileStore.saveProfile(updated)
                profileStore.activeProfileId = updated.id
                onApplied(updated)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
