package com.deck.pad

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.deck.pad.ui.Theme
import com.deck.pad.model.SettingsStore
import com.deck.pad.transport.BtHelper
import com.deck.pad.transport.PairingClient
import com.deck.pad.transport.TransportListener
import com.deck.pad.transport.TransportState
import com.deck.pad.ui.DeckPadView
import com.deck.pad.ui.HapticsEngine
import com.deck.pad.ui.LinkDialog
import com.deck.pad.ui.ProfileEditorDialog
import com.deck.pad.ui.QrScanDialog
import com.deck.pad.ui.TuneDialog

class MainActivity : Activity(), TransportListener {

    private lateinit var app: DeckPadApp
    private lateinit var padView: DeckPadView
    private lateinit var haptics: HapticsEngine
    private var openLinkAfterBtPerm = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as DeckPadApp

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }

        haptics = HapticsEngine(this, app.settings)
        padView = DeckPadView(
            context = this,
            settings = app.settings,
            haptics = haptics,
            transportProvider = { app.connectionManager.activeTransport },
            onProfileTap = {
                ProfileEditorDialog.show(this, app.profileStore) { prof ->
                    padView.setShortcuts(prof.shortcuts, prof.name)
                }
            },
            onUiModeTap = { mode ->
                app.settings.selectUiMode(mode)
                padView.onSettingsUpdated()
            },
            onModeVariantTap = { showModePickerDialog() },
            onReconnectTap = {
                LinkDialog.show(
                    activity = this,
                    app = app,
                    requestQrScan = { startQrScanFlow() },
                    requestBtPermission = {
                        openLinkAfterBtPerm = true
                        requestBluetoothPermissions()
                    }
                )
            },
            onTuneTap = {
                TuneDialog.show(
                    activity = this,
                    settings = app.settings,
                    profileStore = app.profileStore,
                    haptics = haptics,
                    onSettingsChanged = { padView.onSettingsUpdated() },
                    onProfileChanged = { prof -> padView.setShortcuts(prof.shortcuts, prof.name) },
                    onUsbModeChanged = {
                        if (app.settings.preferredTransport == "usb") app.switchToUsb()
                    }
                )
            }
        )
        val initProf = app.profileStore.getActiveProfile()
        padView.setShortcuts(initProf.shortcuts, initProf.name)

        setupInsetsAndImmersive(padView)
        setContentView(padView)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            padView.requestApplyInsets()
        }
        app.connectionManager.attachListener(this)
        maybeRequestBluetoothPermissionOnce()
    }

    override fun onResume() {
        super.onResume()
        app.refreshAutoIfActive()
    }

    private fun maybeRequestBluetoothPermissionOnce() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !BtHelper.hasConnectPermission(this)) {
            val prefs = getSharedPreferences("deckpad_runtime", MODE_PRIVATE)
            if (!prefs.getBoolean("bt_perm_asked", false)) {
                prefs.edit().putBoolean("bt_perm_asked", true).apply()
                openLinkAfterBtPerm = false
                requestBluetoothPermissions()
            }
        }
    }

    private fun showModePickerDialog() {
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        var dialog: AlertDialog? = null

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(Theme.HUD_POD_BG)
        }

        val quickTitle = TextView(this).apply {
            text = "PRIMARY MODES (PAD · KEYS · BOTH)"
            setTextColor(Theme.ACCENT_CYAN)
            textSize = 11.5f
            setPadding(0, 0, 0, (8 * density).toInt())
        }
        root.addView(quickTitle)

        val currentUi = app.settings.uiMode
        val currentOverride = app.settings.layoutMode
        for (um in SettingsStore.UiMode.entries) {
            val active = (currentOverride == SettingsStore.LayoutMode.AUTO && um == currentUi)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * density).toInt(), (9 * density).toInt(), (14 * density).toInt(), (9 * density).toInt())
                background = GradientDrawable().apply {
                    setColor(if (active) Theme.SURFACE_ACTIVE else Theme.SURFACE)
                    setStroke((1 * density).toInt(), if (active) Theme.ACCENT_CYAN else Theme.BORDER_SHORTCUT)
                    cornerRadius = 10f * density
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (6 * density).toInt() }
                setOnClickListener {
                    app.settings.selectUiMode(um)
                    padView.onSettingsUpdated()
                    dialog?.dismiss()
                }
            }
            val name = TextView(this).apply {
                text = if (active) "${um.tag} — ${um.label}  •  ACTIVE" else "${um.tag} — ${um.label}"
                setTextColor(if (active) Theme.ACCENT_CYAN else Color.WHITE)
                textSize = 13.5f
            }
            card.addView(name)
            root.addView(card)
        }

        val varTitle = TextView(this).apply {
            text = "EXACT LAYOUT OVERRIDE"
            setTextColor(Theme.TEXT_MUTED)
            textSize = 11f
            setPadding(0, (8 * density).toInt(), 0, (6 * density).toInt())
        }
        root.addView(varTitle)

        for (mode in SettingsStore.LayoutMode.entries) {
            val active = mode == currentOverride && currentOverride != SettingsStore.LayoutMode.AUTO
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * density).toInt(), (9 * density).toInt(), (14 * density).toInt(), (9 * density).toInt())
                background = GradientDrawable().apply {
                    setColor(if (active) Theme.SURFACE_ACTIVE else Theme.SURFACE)
                    setStroke((1 * density).toInt(), if (active) Theme.ACCENT_CYAN else Theme.BORDER)
                    cornerRadius = 10f * density
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (6 * density).toInt()
                }
                setOnClickListener {
                    app.settings.layoutMode = mode
                    padView.onSettingsUpdated()
                    dialog?.dismiss()
                }
            }
            val name = TextView(this).apply {
                text = if (active) "${mode.label}  •  ACTIVE" else mode.label
                setTextColor(if (active) Theme.ACCENT_CYAN else Color.WHITE)
                textSize = 13.5f
            }
            val desc = TextView(this).apply {
                text = layoutSubtitle(mode)
                setTextColor(Theme.TEXT_MUTED)
                textSize = 11f
            }
            card.addView(name)
            card.addView(desc)
            root.addView(card)
        }

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Theme.HUD_POD_BG)
            addView(root)
        }
        dialog = AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setView(scroll)
            .setNegativeButton("Close", null)
            .create()
        dialog.show()
    }

    private fun layoutSubtitle(mode: SettingsStore.LayoutMode): String = when (mode) {
        SettingsStore.LayoutMode.AUTO -> "Adapts automatically to PAD / KEYS / BOTH & rotation"
        SettingsStore.LayoutMode.TABLET_PAD_STUDIO -> "Giant AMOLED pad + left modifier & right nav rails"
        SettingsStore.LayoutMode.TABLET_COCKPIT -> "Full 5-row keyboard top + spacious trackpad bottom"
        SettingsStore.LayoutMode.TABLET_SPLIT_THUMB -> "Handheld ergonomic split thumbs around wide center pad"
        SettingsStore.LayoutMode.TABLET_PORTRAIT -> "Top full-width trackpad + shortcut strip + full keyboard"
        SettingsStore.LayoutMode.TABLET_PAD -> "Maximum trackpad area + shortcut deck"
        SettingsStore.LayoutMode.TABLET_KEYS -> "Edge-to-edge full QWERTY keyboard + top shortcut strip"
        SettingsStore.LayoutMode.PHONE_PORTRAIT -> "60% top trackpad + compact phone keyboard"
        SettingsStore.LayoutMode.PHONE_LANDSCAPE_KEYS -> "Edge-to-edge full hardware QWERTY keyboard"
        SettingsStore.LayoutMode.PAD_ONLY -> "Uninterrupted full-screen precision trackpad + clickbar"
    }

    private fun startQrScanFlow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            return
        }
        openQrScanner()
    }

    private fun openQrScanner() {
        QrScanDialog.show(this) { uri ->
            Toast.makeText(this, "Pairing via QR...", Toast.LENGTH_SHORT).show()
            Thread {
                val res = PairingClient.pairWithQrUri(
                    uri,
                    app.pcStore,
                    app.connectionManager.deviceDisplayName()
                )
                runOnUiThread {
                    if (res.ok && res.pc != null) {
                        Toast.makeText(this, "Paired ${res.pc.hostName}!", Toast.LENGTH_SHORT).show()
                        app.switchToWifi(res.pc)
                    } else {
                        Toast.makeText(this, "QR Pair failed: ${res.error}", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }

    private fun requestBluetoothPermissions() {
        val perms = BtHelper.requiredPermissions()
        if (perms.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            requestPermissions(perms, REQ_BT)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                openQrScanner()
            } else {
                Toast.makeText(this, "Camera permission required for QR scan", Toast.LENGTH_SHORT).show()
            }
        } else if (requestCode == REQ_BT) {
            if (BtHelper.hasConnectPermission(this)) {
                app.refreshAutoIfActive()
                if (openLinkAfterBtPerm) {
                    openLinkAfterBtPerm = false
                    LinkDialog.show(
                        activity = this,
                        app = app,
                        requestQrScan = { startQrScanFlow() },
                        requestBtPermission = {
                            openLinkAfterBtPerm = true
                            requestBluetoothPermissions()
                        }
                    )
                }
            } else {
                openLinkAfterBtPerm = false
                Toast.makeText(this, "Bluetooth permission denied (USB/Wi-Fi still active)", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyImmersiveFlags()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            padView.requestApplyInsets()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveFlags()
        } else {
            padView.releaseAllActiveInputs()
        }
    }

    override fun onPause() {
        padView.releaseAllActiveInputs()
        super.onPause()
    }

    override fun onDestroy() {
        app.connectionManager.attachListener(null)
        haptics.release()
        super.onDestroy()
    }

    override fun onStateChanged(state: TransportState, detail: String) {
        runOnUiThread {
            padView.onTransportStatusChanged(state, detail)
        }
    }

    override fun onActiveAppChanged(exeName: String) {
        if (!app.settings.autoSwitchProfile) return
        val matched = app.profileStore.findProfileForExe(exeName)
        runOnUiThread {
            if (matched.id != app.profileStore.activeProfileId) {
                app.profileStore.activeProfileId = matched.id
                padView.setShortcuts(matched.shortcuts, matched.name)
            }
        }
    }

    private fun setupInsetsAndImmersive(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            view.setOnApplyWindowInsetsListener { _, insets ->
                applySafeInsets(insets)
                insets
            }
        }
        applyImmersiveFlags()
    }

    private fun applySafeInsets(insets: WindowInsets) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val cutout = insets.displayCutout
            val sys = insets.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout())
            val l = maxOf(sys.left, cutout?.safeInsetLeft ?: 0)
            val t = maxOf(sys.top, cutout?.safeInsetTop ?: 0)
            val r = maxOf(sys.right, cutout?.safeInsetRight ?: 0)
            val b = maxOf(sys.bottom, cutout?.safeInsetBottom ?: 0)
            padView.setSafeInsets(l, t, r, b)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val cutout = insets.displayCutout
            if (cutout != null) {
                padView.setSafeInsets(
                    cutout.safeInsetLeft,
                    cutout.safeInsetTop,
                    cutout.safeInsetRight,
                    cutout.safeInsetBottom
                )
            }
        }
    }

    private fun applyImmersiveFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let { ctrl ->
                ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
    }

    companion object {
        private const val REQ_CAMERA = 1001
        private const val REQ_BT = 1002
    }
}
