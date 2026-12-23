package com.deck.pad.transport

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import com.deck.pad.model.PairedPcStore
import com.deck.pad.model.SettingsStore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Seamless plug-and-play Auto Transport:
 * - No USB/boot auto-launch needed: activates as soon as the app opens.
 * - Immediately registers Bluetooth HID (Android 9+) or BT SPP (API 19-27) so the tablet behaves
 *   like a wireless Bluetooth keyboard & mouse right away.
 * - Simultaneously probes USB (ADB Reverse on 5.0+ / ADB Forward on 4.4); whenever a USB companion
 *   connects, USB takes exclusive priority and pauses wireless TX so input is never duplicated.
 * - If Bluetooth is unavailable/unpaired and a Wi-Fi PC is saved, falls back to Encrypted Wi-Fi.
 */
class AutoTransport(
    private val context: Context,
    private val settings: SettingsStore,
    private val pcStore: PairedPcStore,
    private val deviceName: String
) : Transport {

    override val name: String = "Auto"

    @Volatile
    override var state: TransportState = TransportState.DISCONNECTED
        private set

    @Volatile
    override var statusDetail: String = "Auto starting..."
        private set

    private val fallbackLatency = LatencyTracker()
    override val latency: LatencyTracker
        get() = activeInput?.latency ?: fallbackLatency

    private val running = AtomicBoolean(false)
    private val lock = Object()

    @Volatile
    private var listener: TransportListener? = null

    @Volatile
    private var usbTransport: UsbTransport? = null

    @Volatile
    private var wirelessTransport: Transport? = null

    @Volatile
    private var activeInput: Transport? = null

    @Volatile
    private var receiverRegistered = false

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (!running.get()) return
            val act = intent?.action ?: return
            if (act == BluetoothAdapter.ACTION_STATE_CHANGED || act == BluetoothDevice.ACTION_BOND_STATE_CHANGED) {
                ensureWirelessStandby()
            }
        }
    }

    override fun start(listener: TransportListener) {
        this.listener = listener
        if (!running.compareAndSet(false, true)) {
            listener.onStateChanged(state, statusDetail)
            return
        }

        registerBtReceiver()
        startUsbProbe()
        ensureWirelessStandby()
        publishCombinedState()
    }

    override fun stop() {
        if (!running.compareAndSet(true, false)) return
        unregisterBtReceiver()

        val u: UsbTransport?
        val w: Transport?
        synchronized(lock) {
            activeInput?.sendReleaseAll()
            activeInput = null
            u = usbTransport
            w = wirelessTransport
            usbTransport = null
            wirelessTransport = null
        }
        u?.stop()
        w?.stop()
        notifyState(TransportState.DISCONNECTED, "Disconnected")
    }

    override fun reconnect() {
        if (!running.get()) return
        ensureWirelessStandby()
        usbTransport?.reconnect()
        wirelessTransport?.reconnect()
    }

    fun refreshWirelessIfNeeded() {
        if (!running.get()) return
        val usbConnected = usbTransport?.state == TransportState.CONNECTED
        if (!usbConnected) {
            ensureWirelessStandby()
        }
    }

    private fun startUsbProbe() {
        val usb = UsbTransport(settings, deviceName)
        usbTransport = usb
        usb.start(object : TransportListener {
            override fun onStateChanged(state: TransportState, detail: String) {
                if (!running.get() || usbTransport !== usb) return
                var toStopWireless: Transport? = null
                var needRestartWireless = false
                synchronized(lock) {
                    if (state == TransportState.CONNECTED) {
                        if (activeInput !== usb) {
                            activeInput?.sendReleaseAll()
                            activeInput = usb
                            toStopWireless = wirelessTransport
                            wirelessTransport = null
                        }
                    } else if (activeInput === usb) {
                        activeInput = null
                        needRestartWireless = true
                    }
                }
                toStopWireless?.stop()
                if (needRestartWireless) {
                    ensureWirelessStandby()
                }
                publishCombinedState()
            }

            override fun onActiveAppChanged(exeName: String) {
                if (activeInput === usb) {
                    listener?.onActiveAppChanged(exeName)
                }
            }
        })
    }

    private fun ensureWirelessStandby() {
        if (!running.get()) return
        if (usbTransport?.state == TransportState.CONNECTED) return

        val desired = createBestWirelessTransport() ?: run {
            publishCombinedState()
            return
        }

        val current = wirelessTransport
        // Keep existing instance if same mode & still enabled
        if (current != null && current::class == desired::class) {
            val adapter = BtHelper.getAdapter(context)
            if (current is BtHidTransport && (adapter == null || !adapter.isEnabled || !BtHelper.hasConnectPermission(context))) {
                stopWireless(current)
            } else {
                if (current.state != TransportState.CONNECTED) {
                    current.reconnect()
                }
                return
            }
        } else if (current != null) {
            stopWireless(current)
        }

        wirelessTransport = desired
        desired.start(object : TransportListener {
            override fun onStateChanged(state: TransportState, detail: String) {
                if (!running.get() || wirelessTransport !== desired) return
                if (usbTransport?.state == TransportState.CONNECTED) return
                synchronized(lock) {
                    if (state == TransportState.CONNECTED) {
                        if (activeInput !== desired) {
                            activeInput?.sendReleaseAll()
                            activeInput = desired
                        }
                    } else if (activeInput === desired) {
                        activeInput = null
                    }
                }
                publishCombinedState()
            }

            override fun onActiveAppChanged(exeName: String) {
                if (activeInput === desired) {
                    listener?.onActiveAppChanged(exeName)
                }
            }
        })
    }

    private fun createBestWirelessTransport(): Transport? {
        val adapter = BtHelper.getAdapter(context)
        val btReady = adapter != null && adapter.isEnabled && BtHelper.hasConnectPermission(context)

        if (BtHelper.supportsHid() && btReady) {
            val target = findPreferredBtComputer()
            return BtHidTransport(
                context = context,
                targetDevice = target,
                autoPickBondedComputer = true,
                preferredAddress = settings.preferredBtAddress,
                onHostConnected = { dev ->
                    settings.preferredBtAddress = dev.address
                }
            )
        }

        if (!BtHelper.supportsHid() && btReady) {
            val target = findPreferredBtComputer()
            if (target != null) {
                return BtSppTransport(context, target, deviceName)
            }
        }

        val pc = pcStore.getActivePc()
        if (pc != null) {
            return WifiTransport(context, pcStore, pc, deviceName)
        }
        return null
    }

    private fun findPreferredBtComputer(): BluetoothDevice? {
        val addr = settings.preferredBtAddress
        if (addr.isNotEmpty()) {
            BtHelper.bondedDevices(context).firstOrNull { it.address == addr }?.let { return it }
        }
        return BtHelper.bondedComputerDevices(context).firstOrNull()
    }

    private fun stopWireless(t: Transport) {
        synchronized(lock) {
            if (activeInput === t) {
                activeInput?.sendReleaseAll()
                activeInput = null
            }
            if (wirelessTransport === t) wirelessTransport = null
        }
        t.stop()
    }

    private fun publishCombinedState() {
        val act = activeInput
        if (act != null && act.state == TransportState.CONNECTED) {
            notifyState(TransportState.CONNECTED, act.statusDetail)
            return
        }
        val w = wirelessTransport
        if (w != null) {
            val st = if (w.state == TransportState.DISCONNECTED) TransportState.LISTENING else w.state
            notifyState(st, w.statusDetail)
            return
        }
        val u = usbTransport
        if (u != null) {
            val adapter = BtHelper.getAdapter(context)
            val msg = when {
                !BtHelper.hasConnectPermission(context) -> "Grant BT perm or plug USB"
                adapter == null || !adapter.isEnabled -> "Enable BT or plug USB"
                else -> "Pair Bluetooth PC or plug USB"
            }
            notifyState(if (u.state == TransportState.DISCONNECTED) TransportState.LISTENING else u.state, msg)
        }
    }

    private fun registerBtReceiver() {
        if (receiverRegistered) return
        try {
            val f = IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            }
            context.registerReceiver(btReceiver, f)
            receiverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterBtReceiver() {
        if (!receiverRegistered) return
        receiverRegistered = false
        try {
            context.unregisterReceiver(btReceiver)
        } catch (_: Exception) {
        }
    }

    override fun sendMove(dx: Int, dy: Int, touchEntryNs: Long, eventTimeMs: Long) {
        activeInput?.sendMove(dx, dy, touchEntryNs, eventTimeMs)
    }

    override fun sendScroll(sx: Int, sy: Int, touchEntryNs: Long, eventTimeMs: Long) {
        activeInput?.sendScroll(sx, sy, touchEntryNs, eventTimeMs)
    }

    override fun sendZoom(phase: Int, delta: Int) {
        activeInput?.sendZoom(phase, delta)
    }

    override fun sendButton(btn: Int, down: Boolean, touchEntryNs: Long, eventTimeMs: Long) {
        activeInput?.sendButton(btn, down, touchEntryNs, eventTimeMs)
    }

    override fun sendKey(
        vk: Int,
        scan: Int,
        down: Boolean,
        extended: Boolean,
        touchEntryNs: Long,
        eventTimeMs: Long
    ) {
        activeInput?.sendKey(vk, scan, down, extended, touchEntryNs, eventTimeMs)
    }

    override fun sendCombo(vks: IntArray, scans: IntArray, extendeds: BooleanArray, count: Int) {
        activeInput?.sendCombo(vks, scans, extendeds, count)
    }

    override fun sendReleaseAll() {
        activeInput?.sendReleaseAll()
    }

    private fun notifyState(newState: TransportState, detail: String) {
        state = newState
        statusDetail = detail
        listener?.onStateChanged(newState, detail)
    }
}
