package com.deck.pad.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import com.deck.pad.model.ProfileStore
import com.deck.pad.model.SettingsStore
import com.deck.pad.model.ShortcutProfile

/**
 * Full Phase 4 Settings & Tuning Modal:
 * Touchpad curves/palm rejection, 4-tier Haptics intensity + audio click fallback + testers,
 * AMOLED dimness, Per-App Shortcut Profiles, and USB transport options.
 */
object TuneDialog {
    fun show(
        activity: Activity,
        settings: SettingsStore,
        profileStore: ProfileStore,
        haptics: HapticsEngine,
        onSettingsChanged: () -> Unit,
        onProfileChanged: (ShortcutProfile) -> Unit,
        onUsbModeChanged: () -> Unit
    ) {
        val density = activity.resources.displayMetrics.density
        val pad = (16 * density).toInt()
        var dialog: AlertDialog? = null

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(0xFF060609.toInt())
        }

        fun section(txt: String): TextView = TextView(activity).apply {
            text = txt
            setTextColor(Theme.ACCENT_CYAN)
            textSize = 12f
            setPadding(0, (12 * density).toInt(), 0, (4 * density).toInt())
        }

        fun header(txt: String): TextView = TextView(activity).apply {
            text = txt
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(0, (8 * density).toInt(), 0, (4 * density).toInt())
        }

        fun check(label: String, checked: Boolean, onChange: (Boolean) -> Unit): CheckBox =
            CheckBox(activity).apply {
                text = label
                setTextColor(Color.WHITE)
                isChecked = checked
                gravity = Gravity.CENTER_VERTICAL
                setOnCheckedChangeListener { _, isChecked ->
                    onChange(isChecked)
                    onSettingsChanged()
                }
            }

        fun darkSpinner(items: List<String>, selected: Int): Spinner = Spinner(activity).apply {
            setBackgroundColor(0xFF12141B.toInt())
            val ad = object : ArrayAdapter<String>(activity, android.R.layout.simple_spinner_item, items) {
                override fun getView(pos: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                    val v = super.getView(pos, convertView, parent) as TextView
                    v.setTextColor(Color.WHITE)
                    v.setPadding((10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
                    return v
                }

                override fun getDropDownView(pos: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                    val v = super.getDropDownView(pos, convertView, parent) as TextView
                    v.setTextColor(Color.WHITE)
                    v.setBackgroundColor(0xFF12141B.toInt())
                    v.setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
                    return v
                }
            }
            adapter = ad
            setSelection(selected.coerceIn(0, (items.size - 1).coerceAtLeast(0)))
        }

        // --- TOUCHPAD ---
        root.addView(section("TOUCHPAD"))
        val sensLabel = header("Sensitivity: ${"%.2f".format(settings.sensitivity)}x")
        val sensSeek = SeekBar(activity).apply {
            max = 37
            progress = ((settings.sensitivity - 0.3f) * 10f).toInt().coerceIn(0, 37)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = 0.3f + p * 0.1f
                    settings.sensitivity = v
                    sensLabel.text = "Sensitivity: ${"%.2f".format(v)}x"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        root.addView(sensLabel); root.addView(sensSeek)

        root.addView(header("Acceleration Curve"))
        val curveSpinner = darkSpinner(
            SettingsStore.AccelCurve.entries.map { it.label },
            settings.accelCurve.ordinal
        )
        root.addView(curveSpinner)

        val scrollLabel = header("Scroll Speed: ${"%.2f".format(settings.scrollSpeed)}x")
        val scrollSeek = SeekBar(activity).apply {
            max = 27
            progress = ((settings.scrollSpeed - 0.3f) * 10f).toInt().coerceIn(0, 27)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = 0.3f + p * 0.1f
                    settings.scrollSpeed = v
                    scrollLabel.text = "Scroll Speed: ${"%.2f".format(v)}x"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        root.addView(scrollLabel); root.addView(scrollSeek)

        val palmLabel = header("Edge Palm Rejection: ${settings.palmEdgeDp.toInt()} dp")
        val palmSeek = SeekBar(activity).apply {
            max = 32
            progress = settings.palmEdgeDp.toInt().coerceIn(0, 32)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    settings.palmEdgeDp = p.toFloat()
                    palmLabel.text = "Edge Palm Rejection: $p dp"
                    onSettingsChanged()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        root.addView(palmLabel); root.addView(palmSeek)

        root.addView(check("Natural Scroll", settings.naturalScroll) { settings.naturalScroll = it })
        root.addView(check("Scroll Momentum", settings.scrollMomentum) { settings.scrollMomentum = it })
        root.addView(check("Tap to Click", settings.tapToClick) { settings.tapToClick = it })
        root.addView(check("Tap-and-Drag", settings.tapAndDrag) { settings.tapAndDrag = it })
        root.addView(check("Touch Halo", settings.showTouchHalo) { settings.showTouchHalo = it })

        root.addView(header("3-Finger Horizontal Swipe"))
        val swipeSpinner = darkSpinner(
            SettingsStore.SwipeAction.entries.map { it.label },
            settings.swipeAction.ordinal
        )
        root.addView(swipeSpinner)

        root.addView(header("3-Finger Tap (Lenovo LOQ 1:1)"))
        val threeTapSpinner = darkSpinner(
            SettingsStore.ThreeFingerTapAction.entries.map { it.label },
            settings.threeFingerTapAction.ordinal
        )
        root.addView(threeTapSpinner)

        root.addView(header("4-Finger Tap (Lenovo LOQ 1:1)"))
        val fourTapSpinner = darkSpinner(
            SettingsStore.FourFingerTapAction.entries.map { it.label },
            settings.fourFingerTapAction.ordinal
        )
        root.addView(fourTapSpinner)
        root.addView(header("4F Swipe L/R: Switch Virtual Desktops (Ctrl+Win+L/R) · U/D: Task View / Desktop"))

        // --- HAPTICS ---
        root.addView(section("HAPTICS (${if (haptics.hasVibrator) "MacBook Taptic Motor + Audio" else "Acoustic Click Engine"})"))

        val masterHapticsBtn = Button(activity).apply {
            isAllCaps = false
            textSize = 13.5f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
                bottomMargin = (8 * density).toInt()
            }
            setPadding((14 * density).toInt(), (11 * density).toInt(), (14 * density).toInt(), (11 * density).toInt())
        }
        root.addView(masterHapticsBtn)

        val hapticSubControls = ArrayList<android.view.View>()
        val releaseCheck = check("MacBook Press + Release Click (Dual Snap)", settings.hapticReleaseTick) {
            settings.hapticReleaseTick = it
        }
        val acousticCheck = check("Hybrid Acoustic Micro-Thock Sound", settings.acousticClickLayer) {
            settings.acousticClickLayer = it
        }
        val fallbackCheck = check("Audio Click Fallback (Auto if no vibrator)", settings.audioClickFallback) {
            settings.audioClickFallback = it
        }
        val forceAudioCheck = check("Force Audio Only (Mute motor)", settings.forceAudioClick) {
            settings.forceAudioClick = it
        }
        root.addView(releaseCheck)
        root.addView(acousticCheck)
        root.addView(fallbackCheck)
        root.addView(forceAudioCheck)
        hapticSubControls.add(releaseCheck)
        hapticSubControls.add(acousticCheck)
        hapticSubControls.add(fallbackCheck)
        hapticSubControls.add(forceAudioCheck)

        val intLabel = header("Haptic / Click Intensity: ${(settings.hapticIntensity * 100).toInt()}%")
        val intSeek = SeekBar(activity).apply {
            max = 100
            progress = (settings.hapticIntensity * 100).toInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    settings.hapticIntensity = p / 100f
                    haptics.onIntensityChanged()
                    intLabel.text = "Haptic / Click Intensity: $p%"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        root.addView(intLabel); root.addView(intSeek)
        hapticSubControls.add(intLabel)
        hapticSubControls.add(intSeek)

        val testRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        fun testBtn(label: String, act: () -> Unit): Button = Button(activity).apply {
            text = label
            setTextColor(Color.WHITE)
            setBackgroundColor(0xFF12141B.toInt())
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { act() }
        }
        testRow.addView(testBtn("Key") { haptics.tick() })
        testRow.addView(testBtn("Click") { haptics.click() })
        testRow.addView(testBtn("Rel") { haptics.clickUp() })
        testRow.addView(testBtn("R-Clk") { haptics.doubleTick() })
        testRow.addView(testBtn("Heavy") { haptics.heavy() })
        root.addView(testRow)
        hapticSubControls.add(testRow)

        fun refreshHapticButtonUi() {
            val enabled = settings.hapticsEnabled
            masterHapticsBtn.text = if (enabled) {
                "Haptics: ON   —   Tap to Turn OFF"
            } else {
                "Haptics: OFF   —   Tap to Turn ON"
            }
            masterHapticsBtn.setTextColor(if (enabled) Theme.ACCENT_CYAN else 0xFFF87171.toInt())
            masterHapticsBtn.background = GradientDrawable().apply {
                setColor(if (enabled) Theme.SURFACE_ACTIVE else 0xFF260C11.toInt())
                setStroke((1 * density).toInt(), if (enabled) Theme.ACCENT_CYAN else 0xFFEF4444.toInt())
                cornerRadius = 10f * density
            }
            for (v in hapticSubControls) {
                v.isEnabled = enabled
                v.alpha = if (enabled) 1.0f else 0.42f
            }
        }
        refreshHapticButtonUi()
        masterHapticsBtn.setOnClickListener {
            settings.hapticsEnabled = !settings.hapticsEnabled
            refreshHapticButtonUi()
            if (settings.hapticsEnabled) haptics.click()
            onSettingsChanged()
        }

        // --- DISPLAY & AMOLED ---
        root.addView(section("AMOLED DISPLAY & LAYOUT"))
        val dimLabel = header("AMOLED Key Contrast: ${(settings.amoledDimness * 100).toInt()}%")
        val dimSeek = SeekBar(activity).apply {
            max = 65 // 35%..100%
            progress = ((settings.amoledDimness - 0.35f) * 100f).toInt().coerceIn(0, 65)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = 0.35f + p / 100f
                    settings.amoledDimness = v
                    dimLabel.text = "AMOLED Key Contrast: ${(v * 100).toInt()}%"
                    onSettingsChanged()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        root.addView(dimLabel); root.addView(dimSeek)

        root.addView(header("Layout Override (or tap PAD / KEYS / BOTH in top bar)"))
        val layoutSpinner = darkSpinner(
            SettingsStore.LayoutMode.entries.map { it.label },
            settings.layoutMode.ordinal
        )
        root.addView(layoutSpinner)
        root.addView(check("BOTH Mode: Use Handheld Split-Thumb on Tablet", settings.preferSplitThumbWhenBoth) {
            settings.preferSplitThumbWhenBoth = it
        })
        root.addView(check("PAD Mode: Pure Edge-to-Edge Pad (Hide Side Rails)", settings.preferPurePadWhenPadOnly) {
            settings.preferPurePadWhenPadOnly = it
        })

        // --- SHORTCUT PROFILES ---
        root.addView(section("SHORTCUT DECK & PROFILES"))
        root.addView(check("Auto-switch by Active Windows App", settings.autoSwitchProfile) {
            settings.autoSwitchProfile = it
        })
        val profiles = profileStore.listProfiles()
        val profIdx = profiles.indexOfFirst { it.id == profileStore.activeProfileId }.coerceAtLeast(0)
        val profSpinner = darkSpinner(profiles.map { it.name }, profIdx)
        root.addView(profSpinner)
        root.addView(Button(activity).apply {
            text = "Edit Shortcuts & Per-App Profiles"
            setTextColor(Theme.ACCENT_CYAN)
            setBackgroundColor(0xFF0C1820.toInt())
            isAllCaps = false
            setOnClickListener {
                dialog?.dismiss()
                ProfileEditorDialog.show(activity, profileStore, onProfileChanged)
            }
        })

        // --- USB MODE ---
        root.addView(section("USB CONNECTION"))
        val initialUsbMode = settings.usbMode
        val usbSpinner = darkSpinner(
            SettingsStore.UsbMode.entries.map { it.label },
            settings.usbMode.ordinal
        )
        root.addView(usbSpinner)

        val scrollView = ScrollView(activity).apply { addView(root) }

        dialog = AlertDialog.Builder(activity, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("DeckPad Settings")
            .setView(scrollView)
            .setPositiveButton("Done") { _, _ ->
                settings.accelCurve = SettingsStore.AccelCurve.entries[curveSpinner.selectedItemPosition]
                settings.swipeAction = SettingsStore.SwipeAction.entries[swipeSpinner.selectedItemPosition]
                settings.threeFingerTapAction = SettingsStore.ThreeFingerTapAction.entries[threeTapSpinner.selectedItemPosition]
                settings.fourFingerTapAction = SettingsStore.FourFingerTapAction.entries[fourTapSpinner.selectedItemPosition]
                settings.layoutMode = SettingsStore.LayoutMode.entries[layoutSpinner.selectedItemPosition]
                val chosenProf = profiles[profSpinner.selectedItemPosition]
                if (chosenProf.id != profileStore.activeProfileId) {
                    profileStore.activeProfileId = chosenProf.id
                    onProfileChanged(chosenProf)
                }
                val chosenUsb = SettingsStore.UsbMode.entries[usbSpinner.selectedItemPosition]
                settings.usbMode = chosenUsb
                onSettingsChanged()
                if (chosenUsb != initialUsbMode) {
                    onUsbModeChanged()
                }
            }
            .create()
        dialog.show()
    }
}
