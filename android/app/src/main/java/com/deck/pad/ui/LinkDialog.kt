package com.deck.pad.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.deck.pad.DeckPadApp
import com.deck.pad.model.PairedPc
import com.deck.pad.model.SettingsStore
import com.deck.pad.transport.BtHelper
import com.deck.pad.transport.DiscoveredHost
import com.deck.pad.transport.MdnsDiscovery
import com.deck.pad.transport.PairingClient

/**
 * AMOLED-dark Transport & Pairing Modal:
 * - Switch between USB (ADB) and Encrypted Wi-Fi / USB Tethering
 * - mDNS live host discovery
 * - QR pairing (128-bit secret + ECDH), SPAKE2 short-code pairing, and USB direct provisioning
 */
object LinkDialog {
    fun show(
        activity: Activity,
        app: DeckPadApp,
        requestQrScan: () -> Unit,
        requestBtPermission: () -> Unit = {}
    ) {
        val density = activity.resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val mdns = MdnsDiscovery(activity)
        var dialog: AlertDialog? = null

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(0xFF060609.toInt())
        }

        fun sectionTitle(txt: String): TextView = TextView(activity).apply {
            text = txt
            setTextColor(Theme.ACCENT_CYAN)
            textSize = 12f
            setPadding(0, (10 * density).toInt(), 0, (4 * density).toInt())
        }

        fun darkBtn(label: String, onClick: () -> Unit): Button = Button(activity).apply {
            text = label
            setTextColor(Color.WHITE)
            isAllCaps = false
            background = GradientDrawable().apply {
                setColor(0xFF0E121A.toInt())
                setStroke((1 * density).toInt(), 0xFF1F2736.toInt())
                cornerRadius = 8f * density
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6 * density).toInt()
            }
            setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
            setOnClickListener { onClick() }
        }

        // Seamless Auto Mode + Quick Transports
        root.addView(sectionTitle("INSTANT WIRELESS & USB CONNECTION"))
        val autoActive = app.settings.preferredTransport == "auto"
        root.addView(Button(activity).apply {
            text = if (autoActive) "Auto: BT HID Wireless + USB Cable  •  ACTIVE" else "Auto: BT HID Wireless + USB Cable (Recommended)"
            setTextColor(if (autoActive) Theme.ACCENT_CYAN else Color.WHITE)
            isAllCaps = false
            background = GradientDrawable().apply {
                setColor(if (autoActive) Theme.SURFACE_ACTIVE else 0xFF0E121A.toInt())
                setStroke((1 * density).toInt(), if (autoActive) Theme.ACCENT_CYAN else 0xFF1F2736.toInt())
                cornerRadius = 9f * density
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (7 * density).toInt() }
            setPadding((12 * density).toInt(), (11 * density).toInt(), (12 * density).toInt(), (11 * density).toInt())
            setOnClickListener {
                app.switchToAuto()
                dialog?.dismiss()
            }
        })

        // Bluetooth quick pair & connect right near top (works like a standard BT keyboard)
        val btQuickTitle = if (BtHelper.supportsHid()) {
            "BLUETOOTH WIRELESS KEYBOARD & MOUSE (HID)"
        } else {
            "BLUETOOTH SPP (COMPANION FALLBACK)"
        }
        root.addView(sectionTitle(btQuickTitle))
        if (!BtHelper.hasConnectPermission(activity)) {
            root.addView(darkBtn("Grant Bluetooth Permission") {
                dialog?.dismiss()
                requestBtPermission()
            })
        } else {
            val adapter = BtHelper.getAdapter(activity)
            if (adapter == null) {
                root.addView(TextView(activity).apply {
                    text = "Bluetooth hardware unavailable on this device"
                    setTextColor(Theme.TEXT_MUTED)
                    textSize = 11f
                })
            } else if (!adapter.isEnabled) {
                root.addView(darkBtn("Turn On Bluetooth (Connect as Wireless KB + Mouse)") {
                    BtHelper.promptEnableBluetooth(activity)
                    dialog?.dismiss()
                })
            } else {
                if (BtHelper.supportsHid()) {
                    root.addView(darkBtn("Pair New PC (Make Tablet Discoverable · No PC App)") {
                        BtHelper.requestDiscoverable(activity, 180)
                        app.switchToBtHid(null)
                        dialog?.dismiss()
                    })
                }
                root.addView(darkBtn("Open System Bluetooth Settings") {
                    BtHelper.openBluetoothSettings(activity)
                    dialog?.dismiss()
                })

                val bondedComputers = BtHelper.bondedComputerDevices(activity)
                for (dev in bondedComputers) {
                    val dName = BtHelper.deviceName(activity, dev)
                    if (BtHelper.supportsHid()) {
                        root.addView(darkBtn("BT HID -> $dName (No PC Software)") {
                            app.switchToBtHid(dev)
                            dialog?.dismiss()
                        })
                        root.addView(darkBtn("BT SPP -> $dName (With Companion)") {
                            app.switchToBtSpp(dev)
                            dialog?.dismiss()
                        })
                    } else {
                        root.addView(darkBtn("BT SPP -> $dName (Companion)") {
                            app.switchToBtSpp(dev)
                            dialog?.dismiss()
                        })
                    }
                }
                if (bondedComputers.isEmpty()) {
                    root.addView(TextView(activity).apply {
                        text = "Tip: Pair this tablet once in Windows Bluetooth Settings -> Add device, then DeckPad auto-connects on launch."
                        setTextColor(Theme.TEXT_MUTED)
                        textSize = 11f
                        setPadding(0, (2 * density).toInt(), 0, (4 * density).toInt())
                    })
                }
            }
        }

        // USB & Encrypted Wi-Fi
        root.addView(sectionTitle("USB CABLE & ENCRYPTED WI-FI"))
        val btnUsb = darkBtn("Force USB Only (ADB Reverse / Forward)") {
            app.switchToUsb()
            dialog?.dismiss()
        }
        root.addView(btnUsb)

        val activePc = app.pcStore.getActivePc()
        if (activePc != null) {
            val btnWifi = darkBtn("Connect Encrypted Wi-Fi (${activePc.hostName})") {
                app.switchToWifi(activePc)
                dialog?.dismiss()
            }
            root.addView(btnWifi)
        }

        // USB Tether hint if RNDIS interface present
        val tetherIps = MdnsDiscovery.detectUsbTetherInterfaceIps()
        if (tetherIps.isNotEmpty()) {
            val tetherHint = TextView(activity).apply {
                text = "USB Tether active: ${tetherIps.joinToString(", ")}"
                setTextColor(Theme.STATUS_OK)
                textSize = 11f
                setPadding(0, (4 * density).toInt(), 0, (4 * density).toInt())
            }
            root.addView(tetherHint)
        }

        // Pairing Actions
        root.addView(sectionTitle("PAIR NEW LAPTOP"))
        root.addView(darkBtn("Scan QR Code (128-bit secret + ECDH)") {
            dialog?.dismiss()
            requestQrScan()
        })

        root.addView(darkBtn("Pair via USB Cable (No QR needed)") {
            val forwardMode = when (app.settings.usbMode) {
                SettingsStore.UsbMode.AUTO -> android.os.Build.VERSION.SDK_INT < 21
                SettingsStore.UsbMode.ADB_FORWARD -> true
                SettingsStore.UsbMode.ADB_REVERSE -> false
            }
            app.connectionManager.stopAll()
            Thread {
                val res = PairingClient.pairOverUsb(
                    app.pcStore,
                    app.connectionManager.deviceDisplayName(),
                    forwardListenMode = forwardMode
                )
                activity.runOnUiThread {
                    if (res.ok && res.pc != null) {
                        Toast.makeText(activity, "Paired ${res.pc.hostName}!", Toast.LENGTH_SHORT).show()
                        app.switchToUsb()
                        dialog?.dismiss()
                    } else {
                        Toast.makeText(activity, "USB Pair failed: ${res.error}", Toast.LENGTH_LONG).show()
                        app.switchToUsb()
                    }
                }
            }.start()
        })

        root.addView(darkBtn("Enter IP + Pairing Code (SPAKE2)") {
            showSpakeManualDialog(activity, app, prefillIp = "")
            dialog?.dismiss()
        })

        // mDNS Discovered hosts
        root.addView(sectionTitle("DISCOVERED ON WI-FI (mDNS)"))
        val mdnsContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scanningLbl = TextView(activity).apply {
            text = "Scanning _deckpad._tcp.local. ..."
            setTextColor(Theme.TEXT_MUTED)
            textSize = 11f
        }
        mdnsContainer.addView(scanningLbl)
        root.addView(mdnsContainer)

        // Saved Paired PCs
        root.addView(sectionTitle("PAIRED LAPTOPS"))
        val pairedContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        fun renderPairedList() {
            pairedContainer.removeAllViews()
            val pcs = app.pcStore.listPairedPcs()
            if (pcs.isEmpty()) {
                pairedContainer.addView(TextView(activity).apply {
                    text = "None paired yet"
                    setTextColor(Theme.TEXT_MUTED)
                    textSize = 11f
                })
                return
            }
            for (pc in pcs) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, (4 * density).toInt(), 0, (4 * density).toInt())
                }
                val connectBtn = darkBtn("${pc.hostName} (${pc.ipsCsv.substringBefore(',')})") {
                    app.switchToWifi(pc)
                    dialog?.dismiss()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val forgetBtn = Button(activity).apply {
                    text = "Forget"
                    setTextColor(Theme.STATUS_ERR)
                    setBackgroundColor(0xFF1E0B0E.toInt())
                    setOnClickListener {
                        app.pcStore.removePairedPc(pc.serverId)
                        renderPairedList()
                    }
                }
                row.addView(connectBtn)
                row.addView(forgetBtn)
                pairedContainer.addView(row)
            }
        }
        renderPairedList()
        root.addView(pairedContainer)

        mdns.start { list ->
            activity.runOnUiThread {
                mdnsContainer.removeAllViews()
                if (list.isEmpty()) {
                    mdnsContainer.addView(scanningLbl)
                    return@runOnUiThread
                }
                val pairedById = app.pcStore.listPairedPcs().associateBy { it.serverId }
                for (h: DiscoveredHost in list) {
                    val paired = pairedById[h.serverId]
                    val label = if (paired != null) {
                        "${h.hostName} (${h.ip}) · Paired — Connect"
                    } else {
                        "${h.hostName} (${h.ip}) · Tap to Pair (SPAKE2)"
                    }
                    mdnsContainer.addView(darkBtn(label) {
                        if (paired != null) {
                            app.pcStore.updatePcIps(paired.serverId, h.ip)
                            val updated = app.pcStore.listPairedPcs().first { it.serverId == paired.serverId }
                            app.switchToWifi(updated)
                            dialog?.dismiss()
                        } else {
                            dialog?.dismiss()
                            showSpakeManualDialog(activity, app, prefillIp = h.ip, port = h.tcpPort)
                        }
                    })
                }
            }
        }

        val scroll = ScrollView(activity).apply { addView(root) }
        dialog = AlertDialog.Builder(activity, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("DeckPad Link & Pairing")
            .setView(scroll)
            .setNegativeButton("Close", null)
            .setOnDismissListener { mdns.stop() }
            .create()
        dialog.show()
    }

    fun showSpakeManualDialog(
        activity: Activity,
        app: DeckPadApp,
        prefillIp: String,
        port: Int = 5005
    ) {
        val density = activity.resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(0xFF060609.toInt())
        }
        fun styledFieldBg() = GradientDrawable().apply {
            setColor(0xFF0E131D.toInt())
            setStroke((1 * density).toInt(), 0xFF232D42.toInt())
            cornerRadius = 8f * density
        }
        val ipInput = EditText(activity).apply {
            hint = "Laptop IP (e.g. 192.168.1.50)"
            setText(prefillIp)
            setTextColor(Color.WHITE)
            setHintTextColor(Theme.TEXT_MUTED)
            background = styledFieldBg()
            setPadding((10 * density).toInt(), (9 * density).toInt(), (10 * density).toInt(), (9 * density).toInt())
        }
        val codeInput = EditText(activity).apply {
            hint = "8-character pairing code from Tray"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setTextColor(Color.WHITE)
            setHintTextColor(Theme.TEXT_MUTED)
            background = styledFieldBg()
            setPadding((10 * density).toInt(), (9 * density).toInt(), (10 * density).toInt(), (9 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * density).toInt() }
        }
        box.addView(ipInput)
        box.addView(codeInput)

        AlertDialog.Builder(activity, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Pair via SPAKE2 Code")
            .setView(box)
            .setPositiveButton("Pair") { _, _ ->
                val ip = ipInput.text.toString().trim()
                val code = codeInput.text.toString().trim()
                if (ip.isEmpty() || code.isEmpty()) {
                    Toast.makeText(activity, "Enter IP and code", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(activity, "Running SPAKE2 handshake...", Toast.LENGTH_SHORT).show()
                Thread {
                    val res = PairingClient.pairWithSpake2(
                        ip, port, code, app.pcStore, app.connectionManager.deviceDisplayName()
                    )
                    activity.runOnUiThread {
                        if (res.ok && res.pc != null) {
                            Toast.makeText(activity, "Paired ${res.pc.hostName}!", Toast.LENGTH_SHORT).show()
                            app.switchToWifi(res.pc)
                        } else {
                            Toast.makeText(activity, "Pair failed: ${res.error}", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
